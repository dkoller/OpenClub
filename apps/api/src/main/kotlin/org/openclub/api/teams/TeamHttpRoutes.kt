package org.openclub.api.teams

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DataRefusedException
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.onDatabaseThreadRefusingBadData
import org.openclub.api.guarded
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput

/** Team names/counts are private, and are never returned without a verified team grant. */
internal fun Application.installTeamHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    database: DatabaseRuntime,
    origin: String,
) {
    routing {
        get("/api/v1/teams") {
            call.readSession(sessions, cookies) { actor ->
                val teams = database.onDatabaseThread { TeamAssignments(it).listVisible(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject { put("items", JsonArray(teams.map { it.toJson() })) })
            }
        }
        post("/api/v1/teams") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.managingTeams(actor, database) { call.createTeam(actor, database) }
            }
        }
        patch("/api/v1/teams/{teamId}") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.managingTeams(actor, database) { call.renameTeam(actor, database) }
            }
        }
        delete("/api/v1/teams/{teamId}") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.managingTeams(actor, database) { call.deleteTeam(actor, database) }
            }
        }
    }
}

/** Creating, renaming and deleting teams needs a club-wide right, refused (403) before any input is read. */
private suspend fun ApplicationCall.managingTeams(actor: ActiveSession, database: DatabaseRuntime, change: suspend () -> Unit) =
    if (database.onDatabaseThread { TeamAssignments(it).mayManage(actor.accountId) }) change()
    else refuse(HttpStatusCode.Forbidden, "forbidden")

private suspend fun ApplicationCall.createTeam(actor: ActiveSession, database: DatabaseRuntime) {
    val name = validInput { TeamAssignments.validName(teamName()) } ?: return
    val id = try {
        database.onDatabaseThreadRefusingBadData { TeamAssignments(it).create(actor.accountId, name) }
    } catch (_: DataRefusedException) {
        return refuse(HttpStatusCode.Conflict, "conflict")
    }
    if (id == null) refuse(HttpStatusCode.Forbidden, "forbidden")
    else {
        response.headers.append(HttpHeaders.Location, "/api/v1/teams/$id")
        respondJson(buildJsonObject { put("id", id.toString()) }, HttpStatusCode.Created)
    }
}

private suspend fun ApplicationCall.renameTeam(actor: ActiveSession, database: DatabaseRuntime) {
    val (teamId, name) = validInput { uuidParameter("teamId") to TeamAssignments.validName(teamName()) } ?: return
    val renamed = try {
        database.onDatabaseThreadRefusingBadData { TeamAssignments(it).rename(actor.accountId, teamId, name) }
    } catch (_: DataRefusedException) {
        return refuse(HttpStatusCode.Conflict, "conflict")
    }
    if (renamed) respond(HttpStatusCode.NoContent) else refuse(HttpStatusCode.NotFound, "not_found")
}

private suspend fun ApplicationCall.deleteTeam(actor: ActiveSession, database: DatabaseRuntime) {
    val (teamId, expectedName) = validInput { uuidParameter("teamId") to teamName() } ?: return
    when (database.onDatabaseThread { TeamAssignments(it).delete(actor.accountId, teamId, expectedName) }) {
        TeamAssignments.Deletion.FORBIDDEN -> refuse(HttpStatusCode.Forbidden, "forbidden")
        TeamAssignments.Deletion.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
        TeamAssignments.Deletion.NAME_CHANGED -> refuse(HttpStatusCode.BadRequest, "invalid")
        TeamAssignments.Deletion.DELETED -> respond(HttpStatusCode.NoContent)
    }
}

private fun TeamAssignments.Team.toJson() = buildJsonObject {
    put("id", id.toString())
    put("name", name)
    put("memberCount", memberCount)
}

/** Single strict name-only body shared by team create, rename and delete confirmation. */
private suspend fun ApplicationCall.teamName(): String =
    receiveJsonObject(required = setOf("name")).requiredString("name")
