package org.openclub.api.members

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.put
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
import org.openclub.api.requiredBoolean
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput

/**
 * `GET /api/v1/me/profile` and `PUT /api/v1/me/profile/contacts` (OpenAPI 1.9.0). Order of answers: session (401);
 * for the change, exact Origin and CSRF (403); then the caller must be an active member with a verified identity
 * (403, the same answer as for every other refusal); then the body (400), `If-Match` (428, 412) and the club's
 * rules for adults' contacts (400). Responses are `no-store`.
 *
 * Also the public-list switch (OpenAPI 1.15.0, controller decision C5): `PUT /api/v1/me/profile/public-listing` for
 * the member's own name and `PUT /api/v1/members/{memberId}/public-listing` for an editor (`EDIT_MEMBERS`, for example
 * a minor's objection made through a guardian), both with `If-Match` on the member's version.
 */
internal fun Application.installMyProfileHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/me/profile") {
            call.readSession(sessions, cookies) { actor ->
                val profile = database.onDatabaseThread { MyProfile(it).read(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.response.headers.append(HttpHeaders.ETag, memberETag(profile.version))
                call.respondJson(profile.toJson())
            }
        }
        put("/api/v1/me/profile/contacts") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.ifMember(actor, database) { call.replaceContacts(actor, database) }
            }
        }
        put("/api/v1/me/profile/public-listing") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                call.ifMember(actor, database) { call.listMyself(actor, database) }
            }
        }
        put("/api/v1/members/{memberId}/js-person-number") {
            call.guarded(sessions, cookies, origin, database, ClubCapabilityAccess.Capability.EDIT_MEMBERS) { call.setJsNumber(it, database) }
        }
        put("/api/v1/members/{memberId}/public-listing") {
            call.guarded(sessions, cookies, origin, database, ClubCapabilityAccess.Capability.EDIT_MEMBERS) { call.listMember(it, database) }
        }
    }
}

/** An active member with a verified identity only (403), before any input is read. */
private suspend fun ApplicationCall.ifMember(actor: ActiveSession, database: DatabaseRuntime, change: suspend () -> Unit) =
    if (database.onDatabaseThread { MyProfile(it).read(actor.accountId) } != null) change()
    else refuse(HttpStatusCode.Forbidden, "forbidden")

private suspend fun ApplicationCall.replaceContacts(actor: ActiveSession, database: DatabaseRuntime) {
    val (email, phone) = validInput { contactsInput() } ?: return
    val expected = expectedVersion() ?: return
    val result = try {
        database.onDatabaseThreadRefusingBadData { MyProfile(it).replaceContacts(actor.accountId, email, phone, expected) }
    } catch (_: DataRefusedException) {
        null
    }
    if (result == null) refuse(HttpStatusCode.BadRequest, "invalid") else answer(result)
}

private suspend fun ApplicationCall.listMyself(actor: ActiveSession, database: DatabaseRuntime) {
    val listed = validInput { listingInput() } ?: return
    val expected = expectedVersion() ?: return
    answer(database.onDatabaseThread { MyProfile(it).setListing(actor.accountId, listed, expected) })
}

private suspend fun ApplicationCall.setJsNumber(actor: ActiveSession, database: DatabaseRuntime) {
    val (id, number) = validInput {
        uuidParameter("memberId") to receiveJsonObject(required = setOf("jsPersonNumber")).optionalText("jsPersonNumber")?.trim()
            ?.also { require(Regex("[0-9]{1,12}").matches(it)) { "number" } }
    } ?: return
    val expected = expectedVersion() ?: return
    answer(database.onDatabaseThread { MemberDetailsUpdate(it).setJsNumber(actor.accountId, id, number, expected) })
}

private suspend fun ApplicationCall.listMember(actor: ActiveSession, database: DatabaseRuntime) {
    val (id, listed) = validInput { uuidParameter("memberId") to listingInput() } ?: return
    val expected = expectedVersion() ?: return
    answer(database.onDatabaseThread { MemberDetailsUpdate(it).setListing(actor.accountId, id, listed, expected) })
}

private suspend fun ApplicationCall.answer(result: MyProfile.Replaced) = when (result) {
    is MyProfile.Replaced.Updated -> {
        response.headers.append(HttpHeaders.ETag, memberETag(result.version))
        respondText("", status = HttpStatusCode.NoContent)
    }
    MyProfile.Replaced.Changed -> refuse(HttpStatusCode.PreconditionFailed, "changed")
    MyProfile.Replaced.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
}

private suspend fun ApplicationCall.answer(result: MemberDetailsUpdate.Replaced) = when (result) {
    is MemberDetailsUpdate.Replaced.Updated -> {
        response.headers.append(HttpHeaders.ETag, memberETag(result.version))
        respondText("", status = HttpStatusCode.NoContent)
    }
    MemberDetailsUpdate.Replaced.Changed -> refuse(HttpStatusCode.PreconditionFailed, "changed")
    MemberDetailsUpdate.Replaced.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
    MemberDetailsUpdate.Replaced.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
}

private suspend fun ApplicationCall.listingInput(): Boolean =
    receiveJsonObject(required = setOf("listedPublicly")).requiredBoolean("listedPublicly")

private fun MyProfile.Profile.toJson() = buildJsonObject {
    put("id", id.toString())
    put("firstName", firstName)
    put("lastName", lastName)
    put("dateOfBirth", dateOfBirth.toString())
    put("email", email)
    put("phone", phone)
    put("gender", gender)
    put("isPlayer", isPlayer)
    put("role", role)
    put("listedPublicly", listedPublicly)
    put("jsPersonNumber", jsPersonNumber)
    put("teams", JsonArray(teams.map { buildJsonObject { put("id", it.id.toString()); put("name", it.name) } }))
}
