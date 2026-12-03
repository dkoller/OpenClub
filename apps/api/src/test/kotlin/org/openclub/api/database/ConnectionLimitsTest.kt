package org.openclub.api.database

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Every pooled connection keeps the 30-second statement limit and the 60-second idle-transaction limit (backend review
 * 2026-11-29), also right after the migrations ran without a limit (security review 2026-12-03).
 */
class ConnectionLimitsTest {
    @Test
    fun pooledConnectionsKeepTheirLimitsAfterMigrating() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        val database = requireNotNull(DatabaseRuntime.openIfConfigured(env))
        try {
            // Several at once, so more than the one connection the start-up check used is looked at.
            val limits = runBlocking {
                List(4) {
                    async {
                        database.onDatabaseThread { db ->
                            db.transactionResult { c ->
                                val tx = org.jooq.impl.DSL.using(c)
                                tx.fetchValue("SELECT pg_sleep(0.2)")
                                tx.fetchValue("SHOW statement_timeout").toString() to
                                    tx.fetchValue("SHOW idle_in_transaction_session_timeout").toString()
                            }
                        }
                    }
                }.awaitAll()
            }
            assertEquals(List(4) { "30s" to "1min" }, limits)
        } finally {
            database.close()
        }
    }
}
