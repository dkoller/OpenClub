package org.openclub.api.members

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.util.UUID

/** Minimal synthetic-M1 role boundary: privileged inspection and serialized changes only. */
internal fun Application.installMemberRoleHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        // Everyone with a role above member (OpenAPI 1.38.0, ADR-0008 addendum 43): names and role only, for
        // MANAGE_PERMISSIONS holders, so Club roles opens with the current administrators.
        get("/api/v1/roles/holders") {
            call.readSession(sessions, cookies) { actor ->
                val holders = database.onDatabaseThread { MemberRoles(it).holders(actor.accountId) }?.map { holder ->
                    buildJsonObject {
                        put("memberId", holder.memberId.toString())
                        put("firstName", holder.firstName)
                        put("lastName", holder.lastName)
                        put("role", holder.role)
                    }
                }
                if (holders == null) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@readSession
                }
                call.respondJson(buildJsonObject { put("items", JsonArray(holders)) })
            }
        }
        get("/api/v1/members/{memberId}/role") {
            call.readSession(sessions, cookies) { actor ->
                // Authorization is decided before the path is validated, so callers without
                // MANAGE_PERMISSIONS learn nothing about expected input.
                val id = runCatching { UUID.fromString(call.parameters["memberId"]) }.getOrNull()
                val read = database.onDatabaseThread { MemberRoles(it).read(actor.accountId, id) }
                when (read) {
                    MemberRoles.Read.Denied -> call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    MemberRoles.Read.Invalid -> call.refuse(HttpStatusCode.BadRequest, "invalid")
                    is MemberRoles.Read.Found -> call.respondJson(buildJsonObject { put("role", read.role) })
                }
            }
        }
        patch("/api/v1/members/{memberId}/role") {
            call.guarded(sessions, cookies, origin, database, null) { call.changeRole(it, database) }
        }
    }
}

private suspend fun ApplicationCall.changeRole(actor: ActiveSession, database: DatabaseRuntime) {
    // Advisory pre-check so unauthorized callers get 403 for malformed input too; the
    // service below repeats the check atomically under its lock and stays authoritative.
    if (!database.onDatabaseThread { MemberRoles(it).mayChange(actor.accountId) }) return refuse(HttpStatusCode.Forbidden, "forbidden")
    val (id, role) = validInput {
        uuidParameter("memberId") to MemberRoles.Role.valueOf(receiveJsonObject(required = setOf("role")).requiredString("role"))
    } ?: return
    val outcome = database.onDatabaseThread { MemberRoles(it).change(actor.accountId, id, role) }
    if (outcome == MemberRoles.Change.DENIED) refuse(HttpStatusCode.Forbidden, "forbidden")
    else respond(HttpStatusCode.NoContent)
}
