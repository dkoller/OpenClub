package org.openclub.api.members

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthAdmissionLimiter
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredBoolean
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.util.UUID

/**
 * Invitations and account unlinking. Every route is `no-store`, decides authorization before it validates anything, and
 * ends in one generic outcome per class of refusal. The services repeat their checks atomically and stay authoritative;
 * the up-front check only fixes the order of answers.
 */
internal fun Application.installMemberInvitationHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    admission: AuthAdmissionLimiter,
    mail: InvitationMail? = null,
) {
    routing {
        post("/api/v1/members/{memberId}/invitation") {
            call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.createInvitation(it, database, mail) }
        }
        post("/api/v1/invitations/bulk") {
            call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.inviteAll(it, database, mail) }
        }
        delete("/api/v1/members/{memberId}/invitation") {
            call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.revokeInvitation(it, database) }
        }
        delete("/api/v1/members/{memberId}/account-link") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_PERMISSIONS) { call.unlinkAccount(it, database) }
        }
        // No capability: the proofs are the secret and a verified session. The same admission budget as the
        // authentication routes bounds guessing before any database work.
        post("/api/v1/invitations/accept") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            if (!admission.allowInvitation()) {
                call.response.headers.append(HttpHeaders.RetryAfter, "60")
                return@post call.refuse(HttpStatusCode.TooManyRequests, "rate_limited")
            }
            call.guarded(sessions, cookies, origin, database, capability = null) { call.acceptInvitation(it, database) }
        }
    }
}

/** Invites by email everyone who can be invited and has an address. */
private suspend fun ApplicationCall.inviteAll(actor: ActiveSession, database: DatabaseRuntime, mail: InvitationMail?) {
    if (mail == null) return refuse(HttpStatusCode.Conflict, "email_off")
    val result = database.onDatabaseThread { MemberInvitations(it).inviteAll(actor.accountId, mail) }
        ?: return refuse(HttpStatusCode.Forbidden, "forbidden")
    respondJson(buildJsonObject {
        put("sent", result.sent); put("alreadyInvited", result.alreadyInvited); put("withoutEmail", result.withoutEmail)
    })
}

private suspend fun ApplicationCall.revokeInvitation(actor: ActiveSession, database: DatabaseRuntime) {
    val id = validInput { uuidParameter("memberId") } ?: return
    when (database.onDatabaseThread { MemberInvitations(it).revoke(actor.accountId, id) }) {
        MemberInvitations.RevokeResult.REVOKED, MemberInvitations.RevokeResult.NOTHING_OPEN ->
            respondText("", status = HttpStatusCode.NoContent)
        MemberInvitations.RevokeResult.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
        MemberInvitations.RevokeResult.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
    }
}

private suspend fun ApplicationCall.unlinkAccount(actor: ActiveSession, database: DatabaseRuntime) {
    val id = validInput { uuidParameter("memberId") } ?: return
    when (database.onDatabaseThread { MemberAccountLink(it).unlink(actor.accountId, id) }) {
        MemberAccountLink.Result.UNLINKED -> respondText("", status = HttpStatusCode.NoContent)
        MemberAccountLink.Result.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
        MemberAccountLink.Result.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberAccountLink.Result.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
    }
}

private suspend fun ApplicationCall.acceptInvitation(actor: ActiveSession, database: DatabaseRuntime) {
    val secret = validInput { receiveJsonObject(required = setOf("secret")).requiredString("secret") } ?: return
    when (database.onDatabaseThread { MemberInvitations(it).accept(actor.accountId, secret) }) {
        MemberInvitations.AcceptResult.ACCEPTED -> respondText("", status = HttpStatusCode.NoContent)
        // One answer for every reason, so nothing about members or invitations is revealed.
        MemberInvitations.AcceptResult.REFUSED -> refuse(HttpStatusCode.BadRequest, "invalid")
    }
}

private suspend fun ApplicationCall.createInvitation(actor: ActiveSession, database: DatabaseRuntime, mail: InvitationMail?) {
    val (id, options) = validInput { uuidParameter("memberId") to invitationOptions() } ?: return
    when (val result = database.onDatabaseThread { MemberInvitations(it).create(actor.accountId, id, options, mail) }) {
        is MemberInvitations.CreateResult.Created -> respondJson(buildJsonObject {
            put("secret", result.secret); put("expiresAt", result.expiresAt.toString()); put("emailed", result.emailed)
        }, HttpStatusCode.Created)
        MemberInvitations.CreateResult.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        MemberInvitations.CreateResult.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberInvitations.CreateResult.Conflict -> refuse(HttpStatusCode.Conflict, "conflict")
        MemberInvitations.CreateResult.GuardianConflict -> refuse(HttpStatusCode.Conflict, "guardian")
        MemberInvitations.CreateResult.NoEmail -> refuse(HttpStatusCode.Conflict, "no_email")
        MemberInvitations.CreateResult.EmailOff -> refuse(HttpStatusCode.Conflict, "email_off")
    }
}

/** An optional body asks to send the link by email and names the children; without a body the link is only shown. */
private suspend fun ApplicationCall.invitationOptions(): MemberInvitations.Options {
    if (request.headers[HttpHeaders.ContentType] == null) return MemberInvitations.Options()
    val body = receiveJsonObject(emptySet(), setOf("sendEmail", "guardianOf"))
    val children = body["guardianOf"]?.let { requireNotNull(it as? JsonArray) { "list" } } ?: JsonArray(emptyList())
    require(children.size <= MemberInvitations.MAX_MINORS) { "guardianOf" }
    return MemberInvitations.Options(
        sendEmail = if ("sendEmail" in body) body.requiredBoolean("sendEmail") else false,
        guardianOf = children.map { child ->
            UUID.fromString(requireNotNull((child as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content) { "uuid" })
        },
    )
}
