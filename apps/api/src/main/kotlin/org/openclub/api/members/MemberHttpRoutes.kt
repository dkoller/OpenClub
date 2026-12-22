package org.openclub.api.members

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DataRefusedException
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.onDatabaseThreadRefusingBadData
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.time.LocalDate
import java.util.UUID

/** Member administration is always session-linked and capability-checked server-side. */
internal fun Application.installMemberHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        route("/api/v1/members") {
            get {
                call.memberPage(sessions, cookies, database, archived = false)
            }
            // Archived members for editors (OpenAPI 1.5.0, owner-approved 2026-11-19, ADR-0008 addendum 7).
            // A literal segment, so Ktor prefers it to the /{memberId} parameter route below.
            get("/archived") {
                call.memberPage(sessions, cookies, database, archived = true)
            }
            post {
                call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.createMember(it, database) }
            }
            get("/{memberId}") {
                call.readSession(sessions, cookies) { call.memberName(it, database) }
            }
            patch("/{memberId}") {
                call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.renameMember(it, database) }
            }
            // Full replacement (OpenAPI 1.4.0, owner-approved 2026-11-19). Every editable field is sent: an omitted
            // contact or gender clears it, so the browser must first read the current values (GET .../details).
            put("/{memberId}") {
                call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.replaceMember(it, database) }
            }
            // Reactivation (OpenAPI 1.4.0, owner-approved 2026-11-19): restores only active status, never grants,
            // teams or a login link. 404 for an unknown or active member; 409 when the archived record no longer
            // satisfies the club's current policy (for example an adult without email or phone).
            post("/{memberId}/reactivate") {
                call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.reactivateMember(it, database) }
            }
            post("/{memberId}/archive") {
                call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.archiveMember(it, database) }
            }
        }
    }
}

private suspend fun ApplicationCall.createMember(actor: ActiveSession, database: DatabaseRuntime) {
    val input = validInput { memberInput(database.today()) } ?: return
    // Database field constraints and rules remain authoritative; never echo stored values.
    val id = try {
        database.onDatabaseThreadRefusingBadData { MemberCreation(it).create(actor.accountId, input) }
    } catch (_: DataRefusedException) {
        return refuse(HttpStatusCode.BadRequest, "invalid")
    }
    if (id == null) refuse(HttpStatusCode.Forbidden, "forbidden")
    else {
        response.headers.append(HttpHeaders.Location, "/api/v1/members/$id")
        respondJson(buildJsonObject { put("id", id.toString()) }, HttpStatusCode.Created)
    }
}

private suspend fun ApplicationCall.memberName(actor: ActiveSession, database: DatabaseRuntime) {
    // Checked before the ID is validated, so callers without the grant always get 403.
    if (!database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, Capability.VIEW_MEMBER_DIRECTORY) }) {
        return refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    val id = validInput { uuidParameter("memberId") } ?: return
    // A missing target is told apart from a missing grant without revealing anything about the target.
    when (val name = database.onDatabaseThread { MemberDirectory(it).name(actor.accountId, id) }) {
        is MemberDirectory.NameRead.Found -> respondJson(memberNameJson(id, name.firstName, name.lastName))
        MemberDirectory.NameRead.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberDirectory.NameRead.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.renameMember(actor: ActiveSession, database: DatabaseRuntime) {
    val (id, firstName, lastName) = validInput {
        val id = uuidParameter("memberId")
        val fields = receiveJsonObject(setOf("firstName", "lastName"))
        Triple(id, MemberFieldValidation.name(fields.requiredString("firstName")), MemberFieldValidation.name(fields.requiredString("lastName")))
    } ?: return
    when (database.onDatabaseThread { MemberDetailsUpdate(it).rename(actor.accountId, id, firstName, lastName) }) {
        MemberDetailsUpdate.Rename.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
        MemberDetailsUpdate.Rename.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberDetailsUpdate.Rename.UPDATED -> respond(HttpStatusCode.NoContent)
    }
}

private suspend fun ApplicationCall.replaceMember(actor: ActiveSession, database: DatabaseRuntime) {
    val (id, input) = validInput { uuidParameter("memberId") to memberInput(database.today()) } ?: return
    // OpenAPI 1.8.0: the version from the editor's detail read.
    val expected = expectedVersion() ?: return
    // The database rules (adult contacts, player gender) are authoritative, as for creation.
    val result = try {
        database.onDatabaseThreadRefusingBadData {
            MemberDetailsUpdate(it).replace(actor.accountId, id, MemberDetailsUpdate.Input(
                input.firstName, input.lastName, input.dateOfBirth,
                input.email, input.phone, input.gender, input.isPlayer), expected)
        }
    } catch (_: DataRefusedException) {
        null
    }
    when (result) {
        null -> refuse(HttpStatusCode.BadRequest, "invalid")
        MemberDetailsUpdate.Replaced.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        MemberDetailsUpdate.Replaced.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberDetailsUpdate.Replaced.Changed -> refuse(HttpStatusCode.PreconditionFailed, "changed")
        is MemberDetailsUpdate.Replaced.Updated -> {
            response.headers.append(HttpHeaders.ETag, memberETag(result.version))
            respond(HttpStatusCode.NoContent)
        }
    }
}

private suspend fun ApplicationCall.reactivateMember(actor: ActiveSession, database: DatabaseRuntime) {
    val id = validInput { uuidParameter("memberId") } ?: return
    when (database.onDatabaseThread { MemberReactivation(it).reactivateArchived(actor.accountId, id) }) {
        MemberReactivation.Result.REACTIVATED -> respond(HttpStatusCode.NoContent)
        MemberReactivation.Result.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberReactivation.Result.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
        MemberReactivation.Result.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.archiveMember(actor: ActiveSession, database: DatabaseRuntime) {
    val id = validInput { uuidParameter("memberId") } ?: return
    when (database.onDatabaseThread { MemberArchive(it).archiveActive(actor.accountId, id) }) {
        MemberArchive.Result.ARCHIVED -> respond(HttpStatusCode.NoContent)
        MemberArchive.Result.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
        MemberArchive.Result.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
        MemberArchive.Result.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

/** Parses and validates a member's fields; every violation throws [IllegalArgumentException] (400). */
private suspend fun ApplicationCall.memberInput(today: LocalDate): MemberCreation.Input {
    val fields = receiveJsonObject(setOf("firstName", "lastName", "dateOfBirth"),
        setOf("email", "phone", "gender", "isPlayer"))
    return MemberCreation.Input(
        firstName = MemberFieldValidation.name(fields.requiredString("firstName")),
        lastName = MemberFieldValidation.name(fields.requiredString("lastName")),
        dateOfBirth = MemberFieldValidation.birthDate(LocalDate.parse(fields.requiredString("dateOfBirth")), today),
        email = MemberFieldValidation.email(fields.optionalText("email")),
        phone = MemberFieldValidation.phone(fields.optionalText("phone")),
        gender = MemberFieldValidation.gender(fields.optionalText("gender")),
        isPlayer = fields.optionalBoolean("isPlayer") ?: false,
    )
}

/** A JSON boolean only; strings, numbers and null are rejected instead of failing later. */
private fun JsonObject.optionalBoolean(key: String): Boolean? = this[key]?.let {
    require(it is JsonPrimitive && !it.isString)
    it.booleanOrNull ?: throw IllegalArgumentException("Expected a boolean")
}

/** Shared public shape of authorized member name reads; never add private member fields here. */
internal fun memberNameJson(id: UUID, firstName: String, lastName: String): JsonObject = buildJsonObject {
    put("id", id.toString())
    put("firstName", firstName)
    put("lastName", lastName)
}
