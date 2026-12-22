package org.openclub.api.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.flywaydb.core.Flyway
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import java.util.concurrent.Executors

/**
 * Process-owned PostgreSQL pool and bounded dispatcher. HTTP routes MUST use [onDatabaseThread] for all JDBC work, including
 * the database readiness probe; never block the Ktor event loop.
 */
internal class DatabaseRuntime private constructor(
    private val source: HikariDataSource,
    private val zone: java.time.ZoneId,
) : AutoCloseable {
    private val worker: ExecutorCoroutineDispatcher = Executors.newFixedThreadPool(4) { task ->
        Thread(task, "openclub-db-io").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val sql: DSLContext = DSL.using(source, SQLDialect.POSTGRES)

    /** Today in the club's time zone, the same day as SQL's `CURRENT_DATE` on this runtime's connections. */
    fun today(): java.time.LocalDate = java.time.LocalDate.now(zone)

    suspend fun <T> onDatabaseThread(block: (DSLContext) -> T): T =
        withContext(worker) { block(sql) }

    /** True when a trivial query succeeds; a failure is logged (no data) and counts as not ready. */
    suspend fun isReady(): Boolean = try {
        onDatabaseThread { it.fetchValue("SELECT 1") == 1 }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        org.openclub.api.logFailure("Readiness check", failure)
        false
    }

    override fun close() {
        worker.close()
        source.close()
    }

    companion object {
        /** `OPENCLUB_TIME_ZONE` (default Europe/Zurich): a valid region ID, also used for times in emails. */
        fun clubTimeZone(env: Map<String, String>): String {
            val zone = env["OPENCLUB_TIME_ZONE"]?.trim()?.ifEmpty { null } ?: "Europe/Zurich"
            require(Regex("^[A-Za-z]+(/[A-Za-z0-9_+-]+)+$").matches(zone)) { "OPENCLUB_TIME_ZONE must be a region such as Europe/Zurich" }
            java.time.ZoneId.of(zone)
            return zone
        }

        fun openIfConfigured(env: Map<String, String>): DatabaseRuntime? {
            val url = env["DB_URL"] ?: return null
            require(url.startsWith("jdbc:postgresql://")) { "PostgreSQL DB_URL is required" }
            val user = requireNotNull(env["DB_USER"]?.takeIf(String::isNotBlank)) { "DB_USER is required" }
            val password = requireNotNull(env["DB_PASSWORD"]?.takeIf(String::isNotBlank)) {
                "DB_PASSWORD is required"
            }
            val zone = clubTimeZone(env)
            val config = HikariConfig().apply {
                // Every calendar day is the club's: `TimeZone` sets CURRENT_DATE (ages, end dates, retention, also in
                // triggers) and `openclub.time_zone` is what club_time_zone() (V32) reads. The ID was validated above.
                // No statement runs longer than 30 s and no transaction idles for more than 60 s, so one slow query
                // or a forgotten transaction cannot hold one of the four connections for good (backend review 2026-11-29).
                connectionInitSql = "SELECT set_config('TimeZone', '$zone', false), set_config('openclub.time_zone', '$zone', false), " +
                    "set_config('statement_timeout', '30s', false), set_config('idle_in_transaction_session_timeout', '60s', false)"
                jdbcUrl = url
                username = user
                this.password = password
                maximumPoolSize = 4
                minimumIdle = 0
                connectionTimeout = 5_000
                poolName = "openclub-api"
            }
            val source = HikariDataSource(config)
            try {
                // Migrations may take longer than a request; they run without the statement limit, on Flyway's own
                // connection, so no pooled connection keeps "no limit" afterwards (security review 2026-12-03).
                Flyway.configure().dataSource(url, user, password).initSql("SET statement_timeout = 0").load().migrate()
                check(DSL.using(source, SQLDialect.POSTGRES).fetchValue("SELECT 1") == 1) {
                    "PostgreSQL connectivity check failed"
                }
                return DatabaseRuntime(source, java.time.ZoneId.of(zone))
            } catch (failure: Exception) {
                source.close()
                throw failure
            }
        }
    }
}

/**
 * The club's time zone, from the connection's `openclub.time_zone` setting (OPENCLUB_TIME_ZONE, see `club_time_zone()`
 * in V32): the one source for dates computed in Kotlin and in SQL, so tests can change it per transaction.
 */
internal fun org.jooq.DSLContext.clubZone(): java.time.ZoneId = java.time.ZoneId.of(fetchValue("SELECT club_time_zone()") as String)

/** Today in the club's time zone, for services that hold only a [org.jooq.DSLContext]. */
internal fun org.jooq.DSLContext.clubToday(): java.time.LocalDate = java.time.LocalDate.now(clubZone())
