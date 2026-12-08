package org.openclub.api.support

import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.auth.LogoutResult
import org.openclub.api.checkContract
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.module
import org.openclub.api.notifications.Notifier
import java.util.UUID

/**
 * What every HTTP test class needs and used to copy: the PostgreSQL connection (the class is skipped without one),
 * a fake session store and the application under test with every response checked against the OpenAPI contract.
 */

/** Opens the test database, or skips the test class when no PostgreSQL is configured. */
internal fun openTestDatabase(): DatabaseRuntime {
    val env = System.getenv()
    assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
    return requireNotNull(DatabaseRuntime.openIfConfigured(env))
}

/** Runs [block] on the database thread, as the services do. */
internal fun <T> DatabaseRuntime?.sql(block: (DSLContext) -> T): T = runBlocking { requireNotNull(this@sql).onDatabaseThread(block) }

/** Sessions by cookie value: [accounts] maps the handle a test sends to the signed-in account. */
internal class FakeSessions(private val csrf: String, private val account: (String?) -> UUID?) : BrowserSessionOperations {
    constructor(accounts: Map<String, UUID>, csrf: String) : this(csrf, { accounts[it] })

    override suspend fun read(handle: String?): ActiveSession? = account(handle)?.let { ActiveSession(it, csrf) }
    override suspend fun logout(handle: String?, csrfToken: String?) = LogoutResult.UNAUTHENTICATED
}

/** The application with [database], run as a test; [notifier] replaces the email notifier where a test watches it. */
internal fun testApp(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime?,
    block: suspend ApplicationTestBuilder.() -> Unit,
    notifier: Notifier = Notifier.DISABLED,
) = testApplication {
    application {
        checkContract()
        module(sessions = sessions, cookiePolicy = cookies, publicOrigin = origin, database = requireNotNull(database), notifier = notifier)
    }
    block()
}
