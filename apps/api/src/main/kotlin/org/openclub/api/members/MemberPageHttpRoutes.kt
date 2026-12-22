package org.openclub.api.members

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.validInput
import java.util.UUID

/**
 * One page of member names: active members for VIEW_MEMBER_DIRECTORY, or archived members (with their
 * archive time) for EDIT_MEMBERS. Authorization comes before validation, so a caller without the grant
 * always gets 403. Cursors are scoped to the actor, the query and the list, so a token from one list is
 * rejected by the other.
 */
internal suspend fun ApplicationCall.memberPage(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    database: DatabaseRuntime,
    archived: Boolean,
) = readSession(sessions, cookies) { actor ->
    val capability = if (archived) Capability.EDIT_MEMBERS else Capability.VIEW_MEMBER_DIRECTORY
    if (!database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, capability) }) {
        return@readSession refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    val query = validInput { memberQuery(actor, archived) } ?: return@readSession
    val page = database.onDatabaseThread { MemberDirectory(it).pageFor(actor.accountId, archived, query.q, query.limit, query.after) }
        ?: return@readSession refuse(HttpStatusCode.Forbidden, "forbidden")
    respondJson(buildJsonObject {
        put("items", JsonArray(page.members.map { it.toJson(archived) }))
        page.next?.let { put("nextCursor", MemberPageCursor.encode(actor.accountId, cursorScope(query.q, archived), it)) }
    })
}

private data class MemberQuery(val q: String, val limit: Int, val after: MemberDirectory.After?)

private fun ApplicationCall.memberQuery(actor: ActiveSession, archived: Boolean): MemberQuery {
    val q = request.queryParameters["q"] ?: ""
    require(q.trim().length <= 100 && (q.isEmpty() || q.isNotBlank()) && q.none(Character::isISOControl))
    return MemberQuery(q, pageLimit(), pageCursor(actor.accountId, cursorScope(q, archived)))
}

/** `limit`, 1 to 50, 20 when absent. */
internal fun ApplicationCall.pageLimit(): Int {
    val limit = request.queryParameters["limit"]?.let { requireNotNull(it.toIntOrNull()) } ?: 20
    require(limit in 1..50)
    return limit
}

/** The decoded `cursor`, or null when absent; one made for another account or [scope] is refused. */
internal fun ApplicationCall.pageCursor(accountId: UUID, scope: String): MemberDirectory.After? =
    request.queryParameters["cursor"]?.let { MemberPageCursor.decode(accountId, scope, it) }

private fun cursorScope(q: String, archived: Boolean) = if (archived) "archived\u0000" + q.trim() else q.trim()

private fun MemberDirectory.Summary.toJson(archived: Boolean) = JsonObject(memberNameJson(id, firstName, lastName) +
    if (archived) "archivedAt" to JsonPrimitive(requireNotNull(archivedAt).toInstant().toString())
    else "teams" to JsonArray(teams.map(::JsonPrimitive)))
