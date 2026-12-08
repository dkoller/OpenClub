package org.openclub.api.members

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredString
import java.util.UUID
import org.openclub.api.refuse
import org.openclub.api.unavailableOnFailure
import org.openclub.api.readSession
import org.openclub.api.isSameOriginWrite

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
                call.respondText(buildJsonObject { put("items", JsonArray(holders)) }.toString(), ContentType.Application.Json)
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
                    is MemberRoles.Read.Found -> call.respondText(buildJsonObject { put("role", read.role) }.toString(),
                        ContentType.Application.Json)
                }
            }
        }
        patch("/api/v1/members/{memberId}/role") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.unavailableOnFailure {
                val actor = sessions.read(call.request.cookies[cookies.sessionName])
                if (actor == null) {
                    call.refuse(HttpStatusCode.Unauthorized, "unauthenticated")
                    return@patch
                }
                if (!call.isSameOriginWrite(actor, origin)) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@patch
                }
                // Advisory pre-check so unauthorized callers get 403 for malformed input too; the
                // service below repeats the check atomically under its lock and stays authoritative.
                val permitted = database.onDatabaseThread { MemberRoles(it).mayChange(actor.accountId) }
                if (!permitted) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                    return@patch
                }
                val (id, role) = try {
                    UUID.fromString(call.parameters["memberId"]) to MemberRoles.Role.valueOf(
                        call.receiveJsonObject(required = setOf("role")).requiredString("role"))
                } catch (_: IllegalArgumentException) {
                    call.refuse(HttpStatusCode.BadRequest, "invalid")
                    return@patch
                }
                val outcome = database.onDatabaseThread { MemberRoles(it).change(actor.accountId, id, role) }
                if (outcome == MemberRoles.Change.DENIED) {
                    call.refuse(HttpStatusCode.Forbidden, "forbidden")
                } else call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}
