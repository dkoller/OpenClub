package org.openclub.api.members

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput

/**
 * `GET /api/v1/members/{memberId}/details` (OpenAPI 1.3.0; owner-approved 2026-11-18). Authorization is decided
 * before the path is validated: a caller who may read no member's details gets 403 for every ID, even a
 * malformed one. A malformed ID from a caller who holds EDIT_MEMBERS or MANAGE_TEAMS is 400. A read needs no
 * CSRF token (it changes nothing but the audit trail) and is never cacheable.
 *
 * `GET /api/v1/members/{memberId}/export` (OpenAPI 1.7.0; owner-approved 2026-11-19, ADR-0008 addendum 10): the
 * complete [MemberExport] for an EDIT_MEMBERS holder, as a JSON download for an access or portability request.
 * Same order of answers (403 for any input without the grant, then 400); unknown members are 404; each export is
 * audited as MEMBER_EXPORTED with the editor as actor.
 */
internal fun Application.installMemberDetailsHttpRoute(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/members/{memberId}/details") {
            call.readSession(sessions, cookies) { call.memberDetails(it, database) }
        }
        get("/api/v1/members/{memberId}/export") {
            call.readSession(sessions, cookies) { call.exportMember(it, database) }
        }
    }
}

private suspend fun ApplicationCall.memberDetails(actor: ActiveSession, database: DatabaseRuntime) {
    val mayRead = !isCrossSiteRequest() && database.onDatabaseThread { db ->
        val access = ClubCapabilityAccess(db)
        access.has(actor.accountId, ClubCapabilityAccess.Capability.EDIT_MEMBERS) ||
            access.holdsAnyTeamManagement(actor.accountId)
    }
    if (!mayRead) return refuse(HttpStatusCode.Forbidden, "forbidden")
    val id = validInput { uuidParameter("memberId") } ?: return
    when (val result = database.onDatabaseThread { MemberDetailsRead(it).read(actor.accountId, id) }) {
        is MemberDetailsRead.Result.Found -> {
            result.version?.let { response.headers.append(HttpHeaders.ETag, memberETag(it)) }
            respondJson(result.body)
        }
        MemberDetailsRead.Result.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        MemberDetailsRead.Result.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
    }
}

private suspend fun ApplicationCall.exportMember(actor: ActiveSession, database: DatabaseRuntime) {
    val mayExport = !isCrossSiteRequest() && database.onDatabaseThread {
        ClubCapabilityAccess(it).has(actor.accountId, ClubCapabilityAccess.Capability.EDIT_MEMBERS)
    }
    if (!mayExport) return refuse(HttpStatusCode.Forbidden, "forbidden")
    val id = validInput { uuidParameter("memberId") } ?: return
    when (val result = database.onDatabaseThread { MemberExport(it).exportAsEditor(actor.accountId, id) }) {
        is MemberExport.EditorExport.Exported -> {
            // A download, never rendered inline: the file name carries only the member ID.
            response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"member-$id.json\"")
            response.headers.append("X-Content-Type-Options", "nosniff")
            respondJson(result.json)
        }
        MemberExport.EditorExport.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberExport.EditorExport.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}
