package org.openclub.api.teams

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.members.MemberDirectory
import org.openclub.api.members.MemberPageCursor
import org.openclub.api.members.memberNameJson
import org.openclub.api.members.optionalText
import org.openclub.api.members.pageCursor
import org.openclub.api.members.pageLimit
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.util.UUID

/** Team roster names need both live directory and team grants. Mutations need MANAGE_TEAMS. */
internal fun Application.installTeamMemberHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    database: DatabaseRuntime,
    origin: String,
) {
    routing {
        get("/api/v1/teams/{teamId}/members") {
            call.readSession(sessions, cookies) { call.roster(it, database) }
        }
        post("/api/v1/teams/{teamId}/members/{memberId}") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.managingSomeTeam(actor, database) { call.changeAssignment(actor, database, assign = true) }
            }
        }
        delete("/api/v1/teams/{teamId}/members/{memberId}") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.managingSomeTeam(actor, database) { call.changeAssignment(actor, database, assign = false) }
            }
        }
        // 1.46.0 (decision 95): the season move, many members into a team at once, optionally out of another.
        post("/api/v1/teams/{teamId}/bulk-assignments") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.managingSomeTeam(actor, database) { call.bulkAssign(actor, database) }
            }
        }
    }
}

/**
 * Holding MANAGE_TEAMS on at least one team (or club-wide) is required for any assignment,
 * so callers without it get 403 before their path parameters and body are validated.
 */
private suspend fun ApplicationCall.managingSomeTeam(actor: ActiveSession, database: DatabaseRuntime, change: suspend () -> Unit) =
    if (database.onDatabaseThread { TeamAssignments(it).mayManageSome(actor.accountId) }) change()
    else refuse(HttpStatusCode.Forbidden, "forbidden")

private suspend fun ApplicationCall.roster(actor: ActiveSession, database: DatabaseRuntime) {
    // The directory grant is required for every roster, so check it before validating input.
    if (!database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, Capability.VIEW_MEMBER_DIRECTORY) }) {
        return refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    val query = validInput { rosterQuery(actor) } ?: return
    val page = database.onDatabaseThread { db ->
        val access = ClubCapabilityAccess(db)
        if (!access.has(actor.accountId, Capability.VIEW_MEMBER_DIRECTORY) ||
            !access.hasForTeam(actor.accountId, query.teamId, Capability.VIEW_TEAMS)
        ) null else TeamMemberDirectory(db).list(actor.accountId, query.teamId, query.limit, query.after)
    }
    if (page == null) refuse(HttpStatusCode.Forbidden, "forbidden")
    else respondJson(buildJsonObject {
        put("items", JsonArray(page.members.map { memberNameJson(it.id, it.firstName, it.lastName) }))
        page.next?.let {
            put("nextCursor", MemberPageCursor.encode(actor.accountId, query.scope,
                MemberDirectory.After(it.lastName, it.firstName, it.id)))
        }
    })
}

private suspend fun ApplicationCall.changeAssignment(actor: ActiveSession, database: DatabaseRuntime, assign: Boolean) {
    val (teamId, memberId) = validInput { uuidParameter("teamId") to uuidParameter("memberId") } ?: return
    when (database.onDatabaseThread { TeamAssignments(it).change(actor.accountId, teamId, memberId, assign) }) {
        null -> refuse(HttpStatusCode.Forbidden, "forbidden")
        false -> if (assign) refuse(HttpStatusCode.Conflict, "conflict") else refuse(HttpStatusCode.NotFound, "not_found")
        true -> respond(HttpStatusCode.NoContent)
    }
}

private suspend fun ApplicationCall.bulkAssign(actor: ActiveSession, database: DatabaseRuntime) {
    val input = validInput { bulkAssignmentInput() } ?: return
    val result = database.onDatabaseThread { TeamAssignments(it).bulk(actor.accountId, input.teamId, input.members, input.from) }
    if (result == null) refuse(HttpStatusCode.Forbidden, "forbidden")
    else respondJson(buildJsonObject {
        put("added", result.added); put("alreadyIn", result.alreadyIn)
        put("removed", result.removed); put("skipped", result.skipped)
    })
}

private class RosterQuery(val teamId: UUID, val limit: Int, val scope: String, val after: TeamMemberDirectory.After?)

private fun ApplicationCall.rosterQuery(actor: ActiveSession): RosterQuery {
    val teamId = uuidParameter("teamId")
    // Reuse the encrypted per-account cursor, scoped to this exact team.
    val scope = "team:$teamId"
    val after = pageCursor(actor.accountId, scope)?.let { TeamMemberDirectory.After(it.lastName, it.firstName, it.id) }
    return RosterQuery(teamId, pageLimit(), scope, after)
}

private class BulkAssignmentInput(val teamId: UUID, val members: List<UUID>, val from: UUID?)

private suspend fun ApplicationCall.bulkAssignmentInput(): BulkAssignmentInput {
    val team = uuidParameter("teamId")
    val body = receiveJsonObject(setOf("memberIds", "fromTeamId"), maxBytes = 16 * 1024)
    val members = body.uuidSet("memberIds", TeamAssignments.MAX_BULK).toList()
    require(members.isNotEmpty()) { "memberIds" }
    val source = body.optionalText("fromTeamId")?.let(UUID::fromString)
    require(source != team) { "fromTeamId" }
    return BulkAssignmentInput(team, members, source)
}
