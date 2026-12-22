package org.openclub.api.auth

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.openclub.api.database.*
import org.openclub.api.members.*

/*
 * Existing authenticated components are composed only after fail-closed runtime setup.
 * Database operations use the process-owned bounded JDBC dispatcher; remote token
 * exchange uses a bounded I/O dispatcher, never a Ktor event loop.
 */

/** A single shared scheduling limit across all callbacks served by this login service. */
internal class BoundedOidcExchange(
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(4),
) {
    suspend fun <T> run(block: () -> T): T = withContext(dispatcher) { block() }
}

internal class PostgresBrowserLogin(
    private val database: DatabaseRuntime,
    config: OidcRuntimeConfig,
    private val provider: OidcProvider,
) : BrowserLoginOperations {
    private val requests = OidcAuthorizationRequests(config.settings)
    private val settings = config.settings
    private val tokenExchange = BoundedOidcExchange()

    /** Until the identity provider was reached once this fails (503), instead of sending the browser to a dead page. */
    override suspend fun begin(): PendingOidcLogin {
        // Only then on the shared workers: a slow provider must not delay the logins of a provider that is known.
        if (!provider.ready) tokenExchange.run { provider.get() }
        return database.onDatabaseThread { db -> OidcLoginTransactions(db, requests).start() }
    }

    override suspend fun finish(
        state: String, browserBinding: String?, code: String, previousSession: String?, device: String?,
    ): IssuedSession? {
        val consumed = database.onDatabaseThread { db ->
            OidcLoginTransactions(db, requests).consume(state, browserBinding)
        } ?: return null
        val verified = tokenExchange.run {
            provider.get().redeem(code, consumed)
        }
        return database.onDatabaseThread { db ->
            val person = VerifiedAccounts(db, settings).resolveOrCreate(verified)
            // The old session must survive any failure to insert its replacement.
            AuthSessions(db).replace(previousSession, person, device)
        }
    }
}
