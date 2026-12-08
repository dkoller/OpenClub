package org.openclub.api.club

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.isSameOriginWrite
import org.openclub.api.refuse
import java.util.UUID

/**
 * The start of every club settings write: session (401), exact Origin and CSRF (403) and the club-admin grant (403),
 * all before any body is read, so a caller without the grant never learns what input is expected. Answers the account,
 * or null after refusing. The write repeats the grant atomically ([ClubSettings]).
 */
internal suspend fun ApplicationCall.clubAdmin(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, origin: String, database: DatabaseRuntime,
): UUID? {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    val actor = sessions.read(request.cookies[cookies.sessionName])
    if (actor == null) { refuse(HttpStatusCode.Unauthorized, "unauthenticated"); return null }
    if (!isSameOriginWrite(actor, origin) || !database.onDatabaseThread { ClubSettings(it).holdsAdminGrant(actor.accountId) }) {
        refuse(HttpStatusCode.Forbidden, "forbidden"); return null
    }
    return actor.accountId
}
