package org.openclub.api.teams

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.delete
import io.ktor.server.routing.patch
import kotlinx.serialization.json.Json
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.DataRefusedException
import org.openclub.api.database.onDatabaseThreadRefusingBadData
import java.util.UUID
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredString
import org.openclub.api.refuse
import org.openclub.api.unavailableOnFailure
import org.openclub.api.readSession
import org.openclub.api.logFailure
import org.openclub.api.isSameOriginWrite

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
                if (teams == null) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                } else {
                    val payload = buildJsonObject {
                        put("items", buildJsonArray {
                            for (team in teams) {
                                add(buildJsonObject {
                                    put("id", team.id.toString())
                                    put("name", team.name)
                                    put("memberCount", team.memberCount)
                                })
                            }
                        })
                    }
                    call.respondText(payload.toString(), ContentType.Application.Json)
                }
            }
        }
        post("/api/v1/teams") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            try {
                val actor = sessions.read(call.request.cookies[cookies.sessionName])
                if (actor == null) {
                    call.refuse(HttpStatusCode.Unauthorized, "unauthenticated")
                    return@post
                }
                if (!call.isSameOriginWrite(actor, origin)) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@post
                }
                if (!database.onDatabaseThread { TeamAssignments(it).mayManage(actor.accountId) }) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@post
                }
                val name = try {
                    TeamAssignments.validName(call.readTeamName())
                } catch (_: IllegalArgumentException) {
                    call.refuse(HttpStatusCode.BadRequest, "invalid")
                    return@post
                }
                val id = database.onDatabaseThreadRefusingBadData { TeamAssignments(it).create(actor.accountId, name) }
                if (id == null) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                } else {
                    call.response.headers.append(HttpHeaders.Location, "/api/v1/teams/$id")
                    call.respondText(buildJsonObject { put("id", id.toString()) }.toString(),
                        ContentType.Application.Json, HttpStatusCode.Created)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: DataRefusedException) {
                call.refuse(HttpStatusCode.Conflict, "conflict")
            } catch (failure: Exception) {
                call.logFailure(failure)
                call.refuse(HttpStatusCode.ServiceUnavailable, "unavailable")
            }
        }
        patch("/api/v1/teams/{teamId}") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            try {
                val actor = sessions.read(call.request.cookies[cookies.sessionName])
                if (actor == null) {
                    call.refuse(HttpStatusCode.Unauthorized, "unauthenticated")
                    return@patch
                }
                if (!call.isSameOriginWrite(actor, origin)) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@patch
                }
                if (!database.onDatabaseThread { TeamAssignments(it).mayManage(actor.accountId) }) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@patch
                }
                val (teamId, name) = try {
                    UUID.fromString(call.parameters["teamId"]) to TeamAssignments.validName(call.readTeamName())
                } catch (_: IllegalArgumentException) {
                    call.refuse(HttpStatusCode.BadRequest, "invalid")
                    return@patch
                }
                if (database.onDatabaseThreadRefusingBadData { TeamAssignments(it).rename(actor.accountId, teamId, name) }) {
                    call.respond(HttpStatusCode.NoContent)
                } else {
                    call.refuse(HttpStatusCode.NotFound, "not_found")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: DataRefusedException) {
                call.refuse(HttpStatusCode.Conflict, "conflict")
            } catch (failure: Exception) {
                call.logFailure(failure)
                call.refuse(HttpStatusCode.ServiceUnavailable, "unavailable")
            }
        }
        delete("/api/v1/teams/{teamId}") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.unavailableOnFailure {
                val actor = sessions.read(call.request.cookies[cookies.sessionName])
                if (actor == null) {
                    call.refuse(HttpStatusCode.Unauthorized, "unauthenticated")
                    return@delete
                }
                if (!call.isSameOriginWrite(actor, origin)) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@delete
                }
                if (!database.onDatabaseThread { TeamAssignments(it).mayManage(actor.accountId) }) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@delete
                }
                val (teamId, expectedName) = try {
                    UUID.fromString(call.parameters["teamId"]) to call.readTeamName()
                } catch (_: IllegalArgumentException) {
                    call.refuse(HttpStatusCode.BadRequest, "invalid")
                    return@delete
                }
                val outcome = database.onDatabaseThread { TeamAssignments(it).delete(actor.accountId, teamId, expectedName) }
                when (outcome) {
                    TeamAssignments.Deletion.FORBIDDEN -> call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    TeamAssignments.Deletion.NOT_FOUND -> call.refuse(HttpStatusCode.NotFound, "not_found")
                    TeamAssignments.Deletion.NAME_CHANGED -> call.refuse(HttpStatusCode.BadRequest, "invalid")
                    TeamAssignments.Deletion.DELETED -> call.respond(HttpStatusCode.NoContent)
                }
            }
        }
    }
}

/** Single strict name-only body shared by team create, rename and delete confirmation. */
private suspend fun ApplicationCall.readTeamName(): String =
    receiveJsonObject(required = setOf("name")).requiredString("name")
