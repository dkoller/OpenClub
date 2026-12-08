package org.openclub.api.auth

import org.openclub.api.database.DatabaseRuntime

internal interface BrowserSessionOperations {
    suspend fun read(handle: String?): ActiveSession?
    suspend fun logout(handle: String?, csrfToken: String?): LogoutResult
}

internal class PostgresBrowserSessions(private val database: DatabaseRuntime) : BrowserSessionOperations {
    override suspend fun read(handle: String?): ActiveSession? =
        database.onDatabaseThread { AuthSessions(it).find(handle) }

    override suspend fun logout(handle: String?, csrfToken: String?): LogoutResult =
        database.onDatabaseThread { AuthSessions(it).logout(handle, csrfToken) }
}
