package org.openclub.api.teams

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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredInt
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.time.Duration
import java.time.OffsetDateTime

/**
 * Volunteer shifts (OpenAPI 1.16.0, ADR-0008 addendum 20; the unfilled overview since 1.23.0, addendum 27). Order of answers: session (401); for changes exact Origin
 * and CSRF (403); an active membership (403); the IDs and body (400); then the event or shift itself: 403 for one the
 * caller may not see or change (404 for an unknown one only to club-wide team holders), 409 `closed` once a shift has
 * started or its event is cancelled, 409 `full` when no place is free and 409 `conflict` when a change would leave
 * fewer places than volunteers. Responses are `no-store`; times are RFC 3339, answered in UTC.
 */
internal fun Application.installEventShiftHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        // Managers' overview (1.23.0): shifts of the next two weeks that still need people, for the teams they manage.
        get("/api/v1/shifts/unfilled") {
            call.readAsMember(sessions, cookies, database) { actor ->
                val result = database.onDatabaseThread { EventShifts(it).unfilled(actor.accountId) }
                    ?: return@readAsMember call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("items", JsonArray(result.items.map { it.toJson() }))
                    put("truncated", result.truncated)
                })
            }
        }
        get("/api/v1/events/{eventId}/shifts") {
            call.readAsMember(sessions, cookies, database) { call.shifts(it, database) }
        }
        post("/api/v1/events/{eventId}/shifts") {
            call.changeAsMember(sessions, cookies, origin, database) { call.createShift(it, database) }
        }
        put("/api/v1/shifts/{shiftId}") {
            call.changeAsMember(sessions, cookies, origin, database) { actor ->
                val (shift, input) = call.validInput { call.uuidParameter("shiftId") to call.shiftInput() } ?: return@changeAsMember
                call.answer(database.onDatabaseThread { EventShifts(it).replace(actor.accountId, shift, input) })
            }
        }
        delete("/api/v1/shifts/{shiftId}") {
            call.changeAsMember(sessions, cookies, origin, database) { actor ->
                val shift = call.validInput { call.uuidParameter("shiftId") } ?: return@changeAsMember
                call.answer(database.onDatabaseThread { EventShifts(it).delete(actor.accountId, shift) })
            }
        }
        put("/api/v1/shifts/{shiftId}/volunteers/{memberId}") {
            call.changeAsMember(sessions, cookies, origin, database) { call.volunteer(it, database, withdraw = false) }
        }
        delete("/api/v1/shifts/{shiftId}/volunteers/{memberId}") {
            call.changeAsMember(sessions, cookies, origin, database) { call.volunteer(it, database, withdraw = true) }
        }
    }
}

private suspend fun ApplicationCall.shifts(actor: ActiveSession, database: DatabaseRuntime) {
    val event = validInput { uuidParameter("eventId") } ?: return
    when (val result = database.onDatabaseThread { EventShifts(it).list(actor.accountId, event) }) {
        is EventShifts.Listing.Found -> respondJson(buildJsonObject {
            put("items", JsonArray(result.shifts.map { it.toJson() }))
            put("people", JsonArray(result.people.map { buildJsonObject { put("id", it.id.toString()); put("firstName", it.firstName) } }))
            put("canManage", result.canManage)
        })
        EventShifts.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        EventShifts.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.createShift(actor: ActiveSession, database: DatabaseRuntime) {
    val (event, input) = validInput { uuidParameter("eventId") to shiftInput() } ?: return
    when (val result = database.onDatabaseThread { EventShifts(it).create(actor.accountId, event, input) }) {
        is EventShifts.Created.Done -> respondJson(buildJsonObject { put("id", result.id.toString()) }, HttpStatusCode.Created)
        EventShifts.Created.Invalid -> refuse(HttpStatusCode.BadRequest, "invalid")
        EventShifts.Created.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        EventShifts.Created.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private fun EventShifts.Unfilled.toJson() = buildJsonObject {
    put("id", id.toString())
    put("title", title)
    put("startsAt", startsAt.rfc3339())
    put("endsAt", endsAt.rfc3339())
    put("needed", needed)
    put("filled", filled)
    put("eventId", eventId.toString())
    put("eventTitle", eventTitle)
    put("teamId", teamId.toString())
    put("teamName", teamName)
}

private fun EventShifts.Shift.toJson() = buildJsonObject {
    put("id", id.toString())
    put("title", title)
    put("startsAt", startsAt.rfc3339())
    put("endsAt", endsAt.rfc3339())
    put("needed", needed)
    put("volunteers", JsonArray(volunteers.map(::JsonPrimitive)))
    put("signedUp", JsonArray(signedUp.map { JsonPrimitive(it.toString()) }))
}

/** Title 1–200 characters (trimmed, no control characters), start and end RFC 3339 with offset, at most 24 hours, 1–100 places. */
private suspend fun ApplicationCall.shiftInput(): EventShifts.Input {
    val body = receiveJsonObject(setOf("title", "startsAt", "endsAt", "needed"))
    val title = body.requiredString("title").trim()
    require(title.length in 1..200 && title.none(Character::isISOControl)) { "title" }
    val startsAt = OffsetDateTime.parse(body.requiredString("startsAt"))
    val endsAt = OffsetDateTime.parse(body.requiredString("endsAt"))
    require(startsAt.isPlausible()) { "start" }
    require(endsAt.isAfter(startsAt) && Duration.between(startsAt, endsAt) <= Duration.ofHours(24)) { "end" }
    return EventShifts.Input(title, startsAt, endsAt, body.requiredInt("needed", 1..100))
}

private suspend fun ApplicationCall.answer(change: EventShifts.Change) = when (change) {
    EventShifts.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
    EventShifts.Change.INVALID -> refuse(HttpStatusCode.BadRequest, "invalid")
    EventShifts.Change.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
    EventShifts.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
    EventShifts.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
}

/** Sign up (PUT) or withdraw (DELETE) one member: one 403 for every shift or member the caller may not act for. */
private suspend fun ApplicationCall.volunteer(actor: ActiveSession, database: DatabaseRuntime, withdraw: Boolean) {
    val (shift, member) = validInput { uuidParameter("shiftId") to uuidParameter("memberId") } ?: return
    val result = database.onDatabaseThread {
        if (withdraw) EventShifts(it).withdraw(actor.accountId, shift, member)
        else EventShifts(it).signUp(actor.accountId, shift, member)
    }
    when (result) {
        EventShifts.SignUp.DONE -> respondText("", status = HttpStatusCode.NoContent)
        EventShifts.SignUp.CLOSED -> refuse(HttpStatusCode.Conflict, "closed")
        EventShifts.SignUp.FULL -> refuse(HttpStatusCode.Conflict, "full")
        EventShifts.SignUp.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}
