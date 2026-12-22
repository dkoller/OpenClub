package org.openclub.api.members

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.util.UUID

/**
 * Guardian routes (OpenAPI 1.6.0, ADR-0008 addendum 8). Editors manage a minor's guardians under
 * `/api/v1/members/{memberId}/guardians`; a guardian reaches only their own minors under `/api/v1/me/dependents`.
 * Every response is `no-store`. Editor routes decide the capability before validating input; guardian routes
 * answer one generic 403 for every refusal (including a malformed ID), so they reveal nothing about other members.
 */
internal fun Application.installGuardianHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        // Minors without a guardian (OpenAPI 1.38.0, ADR-0008 addendum 43): names only, for editors, so the
        // Guardians page can start with the work instead of an empty search.
        get("/api/v1/guardians/missing") {
            call.readSession(sessions, cookies) { actor ->
                val minors = database.onDatabaseThread { MemberGuardianships(it).minorsWithoutGuardian(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(names(minors))
            }
        }
        get("/api/v1/members/{memberId}/guardians") {
            call.readSession(sessions, cookies) { call.guardians(it, database) }
        }
        post("/api/v1/members/{memberId}/guardians") {
            call.guarded(sessions, cookies, origin, database, ClubCapabilityAccess.Capability.EDIT_MEMBERS) { actor ->
                val (minor, guardian) = call.validInput {
                    call.uuidParameter("memberId") to
                        UUID.fromString(call.receiveJsonObject(required = setOf("guardianMemberId")).requiredString("guardianMemberId"))
                } ?: return@guarded
                call.answer(database.onDatabaseThread { MemberGuardianships(it).add(actor.accountId, minor, guardian) })
            }
        }
        delete("/api/v1/members/{memberId}/guardians/{guardianMemberId}") {
            call.guarded(sessions, cookies, origin, database, ClubCapabilityAccess.Capability.EDIT_MEMBERS) { actor ->
                val (minor, guardian) = call.validInput { call.uuidParameter("memberId") to call.uuidParameter("guardianMemberId") }
                    ?: return@guarded
                call.answer(database.onDatabaseThread { MemberGuardianships(it).remove(actor.accountId, minor, guardian) })
            }
        }
        get("/api/v1/me/dependents") {
            call.readSession(sessions, cookies) { actor ->
                call.respondJson(names(database.onDatabaseThread { Dependents(it).list(actor.accountId) }))
            }
        }
        get("/api/v1/me/dependents/{memberId}") {
            call.readSession(sessions, cookies) { call.dependent(it, database) }
        }
        put("/api/v1/me/dependents/{memberId}/contacts") {
            call.guarded(sessions, cookies, origin, database, null) { call.replaceDependentContacts(it, database) }
        }
    }
}

private suspend fun ApplicationCall.guardians(actor: ActiveSession, database: DatabaseRuntime) {
    if (!database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, ClubCapabilityAccess.Capability.EDIT_MEMBERS) }) {
        return refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    val minor = validInput { uuidParameter("memberId") } ?: return
    when (val result = database.onDatabaseThread { MemberGuardianships(it).list(actor.accountId, minor) }) {
        is MemberGuardianships.Listing.Found -> respondJson(names(result.guardians))
        MemberGuardianships.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberGuardianships.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.dependent(actor: ActiveSession, database: DatabaseRuntime) {
    val minor = memberId()?.takeUnless { isCrossSiteRequest() }
    val details = minor?.let { id -> database.onDatabaseThread { Dependents(it).read(actor.accountId, id) } }
        ?: return refuse(HttpStatusCode.Forbidden, "forbidden")
    respondJson(buildJsonObject {
        put("id", details.id.toString())
        put("firstName", details.firstName)
        put("lastName", details.lastName)
        put("dateOfBirth", details.dateOfBirth.toString())
        put("email", details.email)
        put("phone", details.phone)
        put("isPlayer", details.isPlayer)
        put("teams", JsonArray(details.teams.map(::JsonPrimitive)))
    })
}

private suspend fun ApplicationCall.replaceDependentContacts(actor: ActiveSession, database: DatabaseRuntime) {
    // The relationship decides first, so only a current guardian ever learns what input is expected.
    val minor = memberId()?.takeIf { id -> database.onDatabaseThread { Dependents(it).isGuardian(actor.accountId, id) } }
        ?: return refuse(HttpStatusCode.Forbidden, "forbidden")
    val (email, phone) = validInput { contactsInput() } ?: return
    val changed = try {
        database.onDatabaseThreadRefusingBadData { Dependents(it).replaceContacts(actor.accountId, minor, email, phone) }
    } catch (_: DataRefusedException) {
        null
    }
    when (changed) {
        null -> refuse(HttpStatusCode.BadRequest, "invalid")
        true -> respondText("", status = HttpStatusCode.NoContent)
        false -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

/** A member's or dependent's new email and phone; an absent one is cleared. */
internal suspend fun ApplicationCall.contactsInput(): Pair<String?, String?> {
    val body = receiveJsonObject(required = emptySet(), optional = setOf("email", "phone"))
    return MemberFieldValidation.email(body.optionalText("email")) to MemberFieldValidation.phone(body.optionalText("phone"))
}

private suspend fun ApplicationCall.answer(result: MemberGuardianships.Change) = when (result) {
    MemberGuardianships.Change.DONE, MemberGuardianships.Change.ABSENT -> respondText("", status = HttpStatusCode.NoContent)
    MemberGuardianships.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
    MemberGuardianships.Change.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
    MemberGuardianships.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
}

private fun names(members: List<MemberDirectory.Summary>) = buildJsonObject {
    put("items", JsonArray(members.map { memberNameJson(it.id, it.firstName, it.lastName) }))
}

/** An optional string field; JSON null and an absent key both mean "clear". */
internal fun JsonObject.optionalText(key: String): String? = when (val value = this[key]) {
    null, JsonNull -> null
    is JsonPrimitive -> value.content.also { require(value.isString) { "Expected a string" } }
    else -> throw IllegalArgumentException("Expected a string")
}
