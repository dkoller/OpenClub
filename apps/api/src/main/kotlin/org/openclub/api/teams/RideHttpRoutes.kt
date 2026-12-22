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
import org.openclub.api.notifications.Notifier
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredInt
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.time.OffsetDateTime

/**
 * Carpooling (OpenAPI 1.21.0, ADR-0008 addendum 25). Order of answers: session (401); for changes exact Origin and
 * CSRF (403); an active membership (403); the IDs and body (400); then 403 for a ride or event the caller may not
 * see or change (404 for unknown ones only to club-wide team holders), 409 `exists` for a second offer on one event,
 * 409 `closed` after departure or for a cancelled event, 409 `full` and 409 `conflict` for fewer seats than bookings.
 * Phones only between a driver and the people they carry. Responses are `no-store`. Ride requests (1.41.0) follow the
 * booking rules: one 403 for a person or event the caller may not ask for, 409 `closed` once the event started or is
 * cancelled.
 */
internal fun Application.installRideHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    notifier: Notifier = Notifier.DISABLED,
) {
    routing {
        get("/api/v1/events/{eventId}/rides") {
            call.readAsMember(sessions, cookies, database) { call.rides(it, database) }
        }
        post("/api/v1/events/{eventId}/rides") {
            call.changeAsMember(sessions, cookies, origin, database) { call.offerRide(it, database) }
        }
        put("/api/v1/rides/{rideId}") {
            call.changeAsMember(sessions, cookies, origin, database) { actor ->
                val (ride, input) = call.validInput { call.uuidParameter("rideId") to call.rideInput() } ?: return@changeAsMember
                call.answer(database.onDatabaseThread { Rides(it).replace(actor.accountId, ride, input) })
            }
        }
        delete("/api/v1/rides/{rideId}") {
            call.changeAsMember(sessions, cookies, origin, database) { actor ->
                val ride = call.validInput { call.uuidParameter("rideId") } ?: return@changeAsMember
                call.answer(database.onDatabaseThread { Rides(it).delete(actor.accountId, ride) })
            }
        }
        put("/api/v1/events/{eventId}/ride-requests/{memberId}") { call.changeAsMember(sessions, cookies, origin, database) { call.rideRequest(it, database, notifier, withdraw = false) } }
        delete("/api/v1/events/{eventId}/ride-requests/{memberId}") { call.changeAsMember(sessions, cookies, origin, database) { call.rideRequest(it, database, notifier, withdraw = true) } }
        put("/api/v1/rides/{rideId}/passengers/{memberId}") { call.changeAsMember(sessions, cookies, origin, database) { call.passenger(it, database, cancel = false) } }
        delete("/api/v1/rides/{rideId}/passengers/{memberId}") { call.changeAsMember(sessions, cookies, origin, database) { call.passenger(it, database, cancel = true) } }
    }
}

private suspend fun ApplicationCall.rides(actor: ActiveSession, database: DatabaseRuntime) {
    val event = validInput { uuidParameter("eventId") } ?: return
    when (val result = database.onDatabaseThread { Rides(it).list(actor.accountId, event) }) {
        is Rides.Listing.Found -> respondJson(result.toJson())
        Rides.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        Rides.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.offerRide(actor: ActiveSession, database: DatabaseRuntime) {
    val (event, input) = validInput { uuidParameter("eventId") to rideInput() } ?: return
    when (val result = database.onDatabaseThread { Rides(it).create(actor.accountId, event, input) }) {
        is Rides.Created.Done -> respondJson(buildJsonObject { put("id", result.id.toString()) }, HttpStatusCode.Created)
        Rides.Created.Invalid -> refuse(HttpStatusCode.BadRequest, "invalid")
        Rides.Created.Exists -> refuse(HttpStatusCode.Conflict, "exists")
        Rides.Created.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        Rides.Created.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private fun Rides.Listing.Found.toJson() = buildJsonObject {
    put("items", JsonArray(rides.map { it.toJson() }))
    put("people", JsonArray(people.map { buildJsonObject { put("id", it.id.toString()); put("firstName", it.firstName) } }))
    put("canOffer", canOffer)
    put("requests", JsonArray(requests.map { buildJsonObject {
        put("displayName", it.displayName); put("direction", it.direction.name)
        put("memberId", it.memberId?.toString())
    } }))
}

private fun Rides.Ride.toJson() = buildJsonObject {
    put("id", id.toString())
    put("driver", driver)
    put("mine", mine)
    put("direction", direction.name)
    put("seats", seats)
    put("meetingPoint", meetingPoint)
    put("departsAt", departsAt.rfc3339())
    put("driverPhone", driverPhone)
    put("passengers", JsonArray(passengers.map { buildJsonObject { put("displayName", it.displayName); put("phone", it.phone) } }))
    put("booked", JsonArray(booked.map { JsonPrimitive(it.toString()) }))
}

/** Direction THERE/BACK/BOTH, 1–8 seats, a meeting point of 1–200 characters, departure RFC 3339 with offset. */
private suspend fun ApplicationCall.rideInput(): Rides.Input {
    val body = receiveJsonObject(setOf("direction", "seats", "meetingPoint", "departsAt"))
    val meetingPoint = body.requiredString("meetingPoint").trim()
    require(meetingPoint.length in 1..200 && meetingPoint.none(Character::isISOControl)) { "meetingPoint" }
    return Rides.Input(Rides.Direction.valueOf(body.requiredString("direction")), body.requiredInt("seats", 1..8), meetingPoint,
        OffsetDateTime.parse(body.requiredString("departsAt")))
}

private suspend fun ApplicationCall.answer(change: Rides.Change) = when (change) {
    Rides.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
    Rides.Change.INVALID -> refuse(HttpStatusCode.BadRequest, "invalid")
    Rides.Change.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
    Rides.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
    Rides.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
}

/** Book (PUT) or cancel (DELETE) a seat for oneself or one's minor: one 403 for everything the caller may not do. */
private suspend fun ApplicationCall.passenger(actor: ActiveSession, database: DatabaseRuntime, cancel: Boolean) {
    val (ride, member) = validInput { uuidParameter("rideId") to uuidParameter("memberId") } ?: return
    val result = database.onDatabaseThread {
        if (cancel) Rides(it).cancelBooking(actor.accountId, ride, member) else Rides(it).book(actor.accountId, ride, member)
    }
    when (result) {
        Rides.Booking.DONE -> respondText("", status = HttpStatusCode.NoContent)
        Rides.Booking.CLOSED -> refuse(HttpStatusCode.Conflict, "closed")
        Rides.Booking.FULL -> refuse(HttpStatusCode.Conflict, "full")
        Rides.Booking.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

/**
 * Ask for a ride (PUT, body `direction`) or withdraw the request (DELETE) for oneself or one's minor (1.41.0). The
 * first request of an event tells its drivers, without a name.
 */
private suspend fun ApplicationCall.rideRequest(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier, withdraw: Boolean) {
    val (event, member, direction) = validInput {
        Triple(uuidParameter("eventId"), uuidParameter("memberId"),
            if (withdraw) null else Rides.Direction.valueOf(receiveJsonObject(setOf("direction")).requiredString("direction")))
    } ?: return
    val result = database.onDatabaseThread { Rides(it).requestOrWithdraw(actor.accountId, event, member, direction, notifier) }
    when (result) {
        Rides.Booking.DONE -> respondText("", status = HttpStatusCode.NoContent)
        Rides.Booking.CLOSED -> refuse(HttpStatusCode.Conflict, "closed")
        Rides.Booking.FULL, Rides.Booking.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}
