package org.openclub.api.members

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.json.*
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DataRefusedException
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.onDatabaseThreadRefusingBadData
import org.openclub.api.isSameOriginWrite
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredString
import org.openclub.api.unavailableOnFailure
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
                call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                call.unavailableOnFailure {
                    val actor = call.requireActor(sessions, cookies) ?: return@post
                    if (!call.requireWrite(actor, origin)) return@post
                    if (!call.requireCapability(database, actor, ClubCapabilityAccess.Capability.EDIT_MEMBERS)) {
                        return@post
                    }
                    val input = try {
                        call.readNewMember(database.today())
                    } catch (_: IllegalArgumentException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@post
                    }
                    // Database field constraints and rules remain authoritative; never echo stored values.
                    val id = try {
                        database.onDatabaseThreadRefusingBadData { MemberCreation(it).create(actor.accountId, input) }
                    } catch (_: DataRefusedException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@post
                    }
                    if (id == null) call.error(HttpStatusCode.Forbidden, "forbidden")
                    else {
                        call.response.headers.append(HttpHeaders.Location, "/api/v1/members/$id")
                        call.respondText(buildJsonObject { put("id", id.toString()) }.toString(),
                            ContentType.Application.Json, HttpStatusCode.Created)
                    }
                }
            }
            get("/{memberId}") {
                call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                call.unavailableOnFailure {
                    val actor = call.requireActor(sessions, cookies) ?: return@get
                    if (!call.requireCapability(database, actor, ClubCapabilityAccess.Capability.VIEW_MEMBER_DIRECTORY)) {
                        return@get
                    }
                    val id = try {
                        UUID.fromString(call.parameters["memberId"])
                    } catch (_: IllegalArgumentException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@get
                    }
                    // A missing target is told apart from a missing grant without revealing anything about the target.
                    when (val name = database.onDatabaseThread { MemberDirectory(it).name(actor.accountId, id) }) {
                        is MemberDirectory.NameRead.Found -> call.respondText(
                            memberNameResponse(id, name.firstName, name.lastName).toString(), ContentType.Application.Json)
                        MemberDirectory.NameRead.NotFound -> call.error(HttpStatusCode.NotFound, "not_found")
                        MemberDirectory.NameRead.Denied -> call.error(HttpStatusCode.Forbidden, "forbidden")
                    }
                }
            }
            patch("/{memberId}") {
                call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                call.unavailableOnFailure {
                    val actor = call.requireActor(sessions, cookies) ?: return@patch
                    if (!call.requireWrite(actor, origin)) return@patch
                    if (!call.requireCapability(database, actor, ClubCapabilityAccess.Capability.EDIT_MEMBERS)) {
                        return@patch
                    }
                    val (id, firstName, lastName) = try {
                        val id = UUID.fromString(call.parameters["memberId"])
                        val fields = call.readObject(setOf("firstName", "lastName"), emptySet())
                        Triple(id, MemberFieldValidation.name(fields.string("firstName")),
                            MemberFieldValidation.name(fields.string("lastName")))
                    } catch (_: IllegalArgumentException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@patch
                    }
                    when (database.onDatabaseThread { MemberDetailsUpdate(it).rename(actor.accountId, id, firstName, lastName) }) {
                        MemberDetailsUpdate.Rename.DENIED -> call.error(HttpStatusCode.Forbidden, "forbidden")
                        MemberDetailsUpdate.Rename.NOT_FOUND -> call.error(HttpStatusCode.NotFound, "not_found")
                        MemberDetailsUpdate.Rename.UPDATED -> call.respond(HttpStatusCode.NoContent)
                    }
                }
            }
            // Full replacement (OpenAPI 1.4.0, owner-approved 2026-11-19). Every editable field is sent: an omitted
            // contact or gender clears it, so the browser must first read the current values (GET .../details).
            put("/{memberId}") {
                call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                call.unavailableOnFailure {
                    val actor = call.requireActor(sessions, cookies) ?: return@put
                    if (!call.requireWrite(actor, origin)) return@put
                    if (!call.requireCapability(database, actor, ClubCapabilityAccess.Capability.EDIT_MEMBERS)) {
                        return@put
                    }
                    val (id, input) = try {
                        UUID.fromString(call.parameters["memberId"]) to call.readNewMember(database.today())
                    } catch (_: IllegalArgumentException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@put
                    }
                    // OpenAPI 1.8.0: the version from the editor's detail read. Missing is 428; anything that is not
                    // exactly the current version, including a malformed value or `*`, is 412 and changes nothing.
                    val ifMatch = call.request.headers[HttpHeaders.IfMatch]
                        ?: return@put call.error(HttpStatusCode.PreconditionRequired, "precondition_required")
                    val expected = parseMemberETag(ifMatch)
                        ?: return@put call.error(HttpStatusCode.PreconditionFailed, "changed")
                    // The database rules (adult contacts, player gender) are authoritative, as for creation.
                    val result = try {
                        database.onDatabaseThreadRefusingBadData {
                            MemberDetailsUpdate(it).replace(actor.accountId, id, MemberDetailsUpdate.Input(
                                input.firstName, input.lastName, input.dateOfBirth,
                                input.email, input.phone, input.gender, input.isPlayer), expected)
                        }
                    } catch (_: DataRefusedException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@put
                    }
                    when (result) {
                        MemberDetailsUpdate.Replaced.Denied -> call.error(HttpStatusCode.Forbidden, "forbidden")
                        MemberDetailsUpdate.Replaced.NotFound -> call.error(HttpStatusCode.NotFound, "not_found")
                        MemberDetailsUpdate.Replaced.Changed -> call.error(HttpStatusCode.PreconditionFailed, "changed")
                        is MemberDetailsUpdate.Replaced.Updated -> {
                            call.response.headers.append(HttpHeaders.ETag, memberETag(result.version))
                            call.respond(HttpStatusCode.NoContent)
                        }
                    }
                }
            }
            // Reactivation (OpenAPI 1.4.0, owner-approved 2026-11-19): restores only active status, never grants,
            // teams or a login link. 404 for an unknown or active member; 409 when the archived record no longer
            // satisfies the club's current policy (for example an adult without email or phone).
            post("/{memberId}/reactivate") {
                call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                call.unavailableOnFailure {
                    val actor = call.requireActor(sessions, cookies) ?: return@post
                    if (!call.requireWrite(actor, origin)) return@post
                    if (!call.requireCapability(database, actor, ClubCapabilityAccess.Capability.EDIT_MEMBERS)) {
                        return@post
                    }
                    val id = try {
                        UUID.fromString(call.parameters["memberId"])
                    } catch (_: IllegalArgumentException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@post
                    }
                    when (database.onDatabaseThread { MemberReactivation(it).reactivateArchived(actor.accountId, id) }) {
                        MemberReactivation.Result.REACTIVATED -> call.respond(HttpStatusCode.NoContent)
                        MemberReactivation.Result.NOT_FOUND -> call.error(HttpStatusCode.NotFound, "not_found")
                        MemberReactivation.Result.CONFLICT -> call.error(HttpStatusCode.Conflict, "conflict")
                        MemberReactivation.Result.DENIED -> call.error(HttpStatusCode.Forbidden, "forbidden")
                    }
                }
            }
            post("/{memberId}/archive") {
                call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                call.unavailableOnFailure {
                    val actor = call.requireActor(sessions, cookies) ?: return@post
                    if (!call.requireWrite(actor, origin)) return@post
                    if (!call.requireCapability(database, actor, ClubCapabilityAccess.Capability.EDIT_MEMBERS)) {
                        return@post
                    }
                    val id = try {
                        UUID.fromString(call.parameters["memberId"])
                    } catch (_: IllegalArgumentException) {
                        call.error(HttpStatusCode.BadRequest, "invalid")
                        return@post
                    }
                    when (database.onDatabaseThread { MemberArchive(it).archiveActive(actor.accountId, id) }) {
                        MemberArchive.Result.ARCHIVED -> call.respond(HttpStatusCode.NoContent)
                        MemberArchive.Result.NOT_FOUND -> call.error(HttpStatusCode.NotFound, "not_found")
                        MemberArchive.Result.CONFLICT -> call.error(HttpStatusCode.Conflict, "conflict")
                        MemberArchive.Result.DENIED -> call.error(HttpStatusCode.Forbidden, "forbidden")
                    }
                }
            }
        }
    }
}

private suspend fun ApplicationCall.requireActor(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
): ActiveSession? {
    val actor = sessions.read(request.cookies[cookies.sessionName])
    if (actor == null) error(HttpStatusCode.Unauthorized, "unauthenticated")
    return actor
}

private suspend fun ApplicationCall.requireWrite(actor: ActiveSession, origin: String): Boolean {
    if (!isSameOriginWrite(actor, origin)) {
        error(HttpStatusCode.Forbidden, "forbidden")
        return false
    }
    return true
}

/** Checked before any request input is validated, so callers without the grant always get 403. */
private suspend fun ApplicationCall.requireCapability(
    database: DatabaseRuntime,
    actor: ActiveSession,
    capability: ClubCapabilityAccess.Capability,
): Boolean {
    val allowed = database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, capability) }
    if (!allowed) error(HttpStatusCode.Forbidden, "forbidden")
    return allowed
}

/**
 * One page of member names: active members for VIEW_MEMBER_DIRECTORY, or archived members (with their
 * archive time) for EDIT_MEMBERS. Authorization comes before validation, so a caller without the grant
 * always gets 403. Cursors are scoped to the actor, the query and the list, so a token from one list is
 * rejected by the other.
 */
private suspend fun ApplicationCall.memberPage(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    database: DatabaseRuntime,
    archived: Boolean,
) {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    val capability = if (archived) ClubCapabilityAccess.Capability.EDIT_MEMBERS
        else ClubCapabilityAccess.Capability.VIEW_MEMBER_DIRECTORY
    unavailableOnFailure {
        val actor = requireActor(sessions, cookies) ?: return
        if (!requireCapability(database, actor, capability)) return
        val (q, limit, after) = try {
            val q = request.queryParameters["q"] ?: ""
            require(q.trim().length <= 100 && (q.isEmpty() || q.isNotBlank()) && q.none(Character::isISOControl))
            val limit = request.queryParameters["limit"]?.toIntOrNull() ?: run {
                require(request.queryParameters["limit"] == null)
                20
            }
            require(limit in 1..50)
            val after = request.queryParameters["cursor"]?.let {
                MemberPageCursor.decode(actor.accountId, cursorScope(q, archived), it)
            }
            MemberQuery(q, limit, after)
        } catch (_: IllegalArgumentException) {
            error(HttpStatusCode.BadRequest, "invalid")
            return
        }
        val page = database.onDatabaseThread { MemberDirectory(it).pageFor(actor.accountId, archived, q, limit, after) }
        if (page == null) {
            error(HttpStatusCode.Forbidden, "forbidden")
            return
        }
        val body = buildJsonObject {
            put("items", buildJsonArray {
                page.members.forEach { member ->
                    val names = memberNameResponse(member.id, member.firstName, member.lastName)
                    add(if (!archived) JsonObject(names + ("teams" to JsonArray(member.teams.map(::JsonPrimitive))))
                        else JsonObject(names + ("archivedAt" to
                        JsonPrimitive(requireNotNull(member.archivedAt).toInstant().toString()))))
                }
            })
            page.next?.let { put("nextCursor", MemberPageCursor.encode(actor.accountId, cursorScope(q, archived), it)) }
        }
        respondText(body.toString(), ContentType.Application.Json)
    }
}

private fun cursorScope(q: String, archived: Boolean) = if (archived) "archived\u0000" + q.trim() else q.trim()

private data class MemberQuery(val q: String, val limit: Int, val after: MemberDirectory.After?)

/** Parses and validates a new member; every violation throws [IllegalArgumentException] (400). */
private suspend fun ApplicationCall.readNewMember(today: LocalDate): MemberCreation.Input {
    val fields = readObject(setOf("firstName", "lastName", "dateOfBirth"),
        setOf("email", "phone", "gender", "isPlayer"))
    return MemberCreation.Input(
        firstName = MemberFieldValidation.name(fields.string("firstName")),
        lastName = MemberFieldValidation.name(fields.string("lastName")),
        dateOfBirth = MemberFieldValidation.birthDate(
            runCatching { LocalDate.parse(fields.string("dateOfBirth")) }
                .getOrElse { throw IllegalArgumentException("Invalid date") }, today),
        email = MemberFieldValidation.email(fields.optionalString("email")),
        phone = MemberFieldValidation.phone(fields.optionalString("phone")),
        gender = MemberFieldValidation.gender(fields.optionalString("gender")),
        isPlayer = fields.optionalBoolean("isPlayer") ?: false,
    )
}

private suspend fun ApplicationCall.readObject(required: Set<String>, optional: Set<String>): JsonObject =
    receiveJsonObject(required, optional)

private fun JsonObject.string(key: String): String = requiredString(key)

private fun JsonObject.optionalString(key: String): String? = this[key]?.let {
    if (it is JsonNull) null else {
        require(it is JsonPrimitive && it.isString)
        it.content
    }
}

/** A JSON boolean only; strings, numbers and null are rejected instead of failing later. */
private fun JsonObject.optionalBoolean(key: String): Boolean? = this[key]?.let {
    require(it is JsonPrimitive && !it.isString)
    it.booleanOrNull ?: throw IllegalArgumentException("Expected a boolean")
}

private suspend fun ApplicationCall.error(status: HttpStatusCode, code: String) {
    respondText(buildJsonObject { put("code", code); put("message", "Request rejected") }.toString(),
        ContentType.Application.Json, status)
}

/** Shared public shape of authorized member name reads; never add private member fields here. */
private fun memberNameResponse(id: UUID, firstName: String, lastName: String): JsonObject =
    buildJsonObject {
        put("id", id.toString())
        put("firstName", firstName)
        put("lastName", lastName)
    }
