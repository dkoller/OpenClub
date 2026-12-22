package org.openclub.api.join

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.InvitationMail
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredBoolean
import org.openclub.api.respondJson
import org.openclub.api.unavailableOnFailure
import org.openclub.api.uuidParameter
import org.openclub.api.validInput

/**
 * Join requests (OpenAPI 1.22.0, ADR-0008 addendum 26).
 *
 * Public, without a session: `GET /api/v1/public/join-requests` (is the form open, which teams) and
 * `POST /api/v1/public/join-requests`. The POST needs the exact Origin (403), passes an in-memory limit of 5 per
 * client address and hour (429; the address is the last `X-Forwarded-For` entry set by the bundled Caddy, else the
 * connection, and is never stored), then the body (400). A filled honeypot field is answered 202 and dropped; so is
 * a person who already has an open request. A closed form or a full queue is 409.
 *
 * For `EDIT_MEMBERS` holders, with the usual session, Origin and CSRF checks: the switch
 * (`GET`/`PUT /api/v1/club/join-requests/settings`), the list (`GET /api/v1/join-requests`), accept
 * (`POST /api/v1/join-requests/{id}/accept`, 201 with the new member's ID and, since 1.45.0, the parent and whether an
 * invitation was emailed) and decline (`DELETE`).
 */
internal fun Application.installJoinRequestHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    mail: InvitationMail? = null,
    limiter: JoinRequestLimiter = JoinRequestLimiter(),
) {
    routing {
        get("/api/v1/public/join-requests") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.unavailableOnFailure {
                val (open, teams) = database.onDatabaseThread { JoinRequests(it).publicForm() }
                call.respondJson(buildJsonObject {
                    put("open", open)
                    put("teams", JsonArray(teams.map { (id, name) -> buildJsonObject { put("id", id.toString()); put("name", name) } }))
                })
            }
        }
        post("/api/v1/public/join-requests") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            if (call.request.headers[HttpHeaders.Origin] != origin) return@post call.refuse(HttpStatusCode.Forbidden, "forbidden")
            if (!limiter.allow(call.clientAddress())) return@post call.refuse(HttpStatusCode.TooManyRequests, "too_many_requests")
            call.submitRequest(database)
        }
        get("/api/v1/club/join-requests/settings") {
            call.readSession(sessions, cookies) { actor ->
                val open = database.onDatabaseThread { JoinRequests(it).settings(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject { put("open", open) })
            }
        }
        put("/api/v1/club/join-requests/settings") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.asEditor(actor, database) { call.switchForm(actor, database) }
            }
        }
        get("/api/v1/join-requests") {
            call.readSession(sessions, cookies) { actor ->
                val requests = database.onDatabaseThread { JoinRequests(it).list(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject { put("items", JsonArray(requests.map { it.toJson() })) })
            }
        }
        post("/api/v1/join-requests/{requestId}/accept") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.asEditor(actor, database) { call.acceptRequest(actor, database, mail) }
            }
        }
        delete("/api/v1/join-requests/{requestId}") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.asEditor(actor, database) { call.declineRequest(actor, database) }
            }
        }
    }
}

/** Every change needs EDIT_MEMBERS, refused (403) before any input is read; the settings read answers it. */
private suspend fun ApplicationCall.asEditor(actor: ActiveSession, database: DatabaseRuntime, change: suspend () -> Unit) =
    if (database.onDatabaseThread { JoinRequests(it).settings(actor.accountId) } != null) change()
    else refuse(HttpStatusCode.Forbidden, "forbidden")

private suspend fun ApplicationCall.submitRequest(database: DatabaseRuntime) {
    val input = validInput { joinInput(database.today()) } ?: return
    val application = input.application ?: return respondText("", status = HttpStatusCode.Accepted)
    unavailableOnFailure {
        when (database.onDatabaseThread { JoinRequests(it).submit(application) }) {
            JoinRequests.Submitted.ACCEPTED -> respondText("", status = HttpStatusCode.Accepted)
            JoinRequests.Submitted.CLOSED -> refuse(HttpStatusCode.Conflict, "closed")
            JoinRequests.Submitted.FULL -> refuse(HttpStatusCode.Conflict, "full")
            JoinRequests.Submitted.INVALID -> refuse(HttpStatusCode.BadRequest, "invalid")
        }
    }
}

private suspend fun ApplicationCall.switchForm(actor: ActiveSession, database: DatabaseRuntime) {
    val open = validInput { receiveJsonObject(setOf("open")).requiredBoolean("open") } ?: return
    if (database.onDatabaseThread { JoinRequests(it).setOpen(actor.accountId, open) }) respondText("", status = HttpStatusCode.NoContent)
    else refuse(HttpStatusCode.Forbidden, "forbidden")
}

private suspend fun ApplicationCall.acceptRequest(actor: ActiveSession, database: DatabaseRuntime, mail: InvitationMail?) {
    val id = validInput { uuidParameter("requestId") } ?: return
    when (val result = database.onDatabaseThread { JoinRequests(it).accept(actor.accountId, id, mail) }) {
        is JoinRequests.Accepted.Done -> respondJson(buildJsonObject {
            put("memberId", result.memberId.toString())
            put("parentMemberId", result.parentMemberId?.toString())
            put("invitationEmailed", result.emailed)
        }, HttpStatusCode.Created)
        JoinRequests.Accepted.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        JoinRequests.Accepted.Rejected -> refuse(HttpStatusCode.Conflict, "rejected")
        is JoinRequests.Accepted.NoParent -> refuse(HttpStatusCode.Conflict, if (result.several) "parent_ambiguous" else "parent_missing")
        JoinRequests.Accepted.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.declineRequest(actor: ActiveSession, database: DatabaseRuntime) {
    val id = validInput { uuidParameter("requestId") } ?: return
    when (database.onDatabaseThread { JoinRequests(it).decline(actor.accountId, id) }) {
        true -> respondText("", status = HttpStatusCode.NoContent)
        false -> refuse(HttpStatusCode.NotFound, "not_found")
        null -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

/** The client address for the rate limit: the last X-Forwarded-For entry (set by the bundled Caddy), else the peer. */
internal fun ApplicationCall.clientAddress(): String =
    request.headers[HttpHeaders.XForwardedFor]?.split(',')?.lastOrNull()?.trim()?.takeIf(String::isNotEmpty)
        ?: request.origin.remoteHost
