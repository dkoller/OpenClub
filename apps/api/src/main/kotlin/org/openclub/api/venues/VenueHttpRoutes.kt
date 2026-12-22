package org.openclub.api.venues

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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.time.Duration
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Fields and halls (OpenAPI 1.30.0, ADR-0008 addendum 34). Reads need an active membership (403); changes need
 * exact Origin and CSRF, then `MANAGE_VENUES` (403) before the body is read (400). Never cacheable.
 */
internal fun Application.installVenueHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/venues") {
            call.readSession(sessions, cookies) { actor ->
                val result = database.onDatabaseThread { db ->
                    val venues = Venues(db)
                    if (!venues.isMember(actor.accountId)) null else venues.list() to venues.canManage(actor.accountId)
                } ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("canManage", result.second)
                    put("items", JsonArray(result.first.map { buildJsonObject { put("id", it.id.toString()); put("name", it.name) } }))
                })
            }
        }
        get("/api/v1/venues/{venueId}/bookings") {
            call.readSession(sessions, cookies) { call.venueBookings(it, database) }
        }
        // Every field and hall in one read (1.42.0): the same rules and fields as one venue's bookings, plus venueId.
        get("/api/v1/venue-bookings") {
            call.readSession(sessions, cookies) { call.allBookings(it, database) }
        }
        post("/api/v1/venues") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_VENUES) { call.createVenue(it, database) }
        }
        put("/api/v1/venues/{venueId}") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_VENUES) { actor ->
                val (venue, name) = call.validInput { call.uuidParameter("venueId") to call.venueName() } ?: return@guarded
                call.answer(database.onDatabaseThread { Venues(it).rename(actor.accountId, venue, name) })
            }
        }
        delete("/api/v1/venues/{venueId}") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_VENUES) { actor ->
                val venue = call.validInput { call.uuidParameter("venueId") } ?: return@guarded
                call.answer(database.onDatabaseThread { Venues(it).delete(actor.accountId, venue) })
            }
        }
    }
}

private suspend fun ApplicationCall.venueBookings(actor: ActiveSession, database: DatabaseRuntime) {
    if (!database.onDatabaseThread { Venues(it).isMember(actor.accountId) }) return refuse(HttpStatusCode.Forbidden, "forbidden")
    val (venue, range) = validInput { uuidParameter("venueId") to range() } ?: return
    val bookings = database.onDatabaseThread { db ->
        val venues = Venues(db)
        if (!venues.exists(venue)) null else venues.bookings(venue, range.first, range.second)
    }
    if (bookings == null) refuse(HttpStatusCode.NotFound, "not_found")
    else respondJson(buildJsonObject { put("items", JsonArray(bookings.map { it.toJson() })) })
}

private suspend fun ApplicationCall.allBookings(actor: ActiveSession, database: DatabaseRuntime) {
    if (!database.onDatabaseThread { Venues(it).isMember(actor.accountId) }) return refuse(HttpStatusCode.Forbidden, "forbidden")
    val (from, to) = validInput { range() } ?: return
    val bookings = database.onDatabaseThread { Venues(it).allBookings(from, to) }
    respondJson(buildJsonObject { put("items", JsonArray(bookings.map { (venue, booking) -> booking.toJson(venue) })) })
}

private suspend fun ApplicationCall.createVenue(actor: ActiveSession, database: DatabaseRuntime) {
    val name = validInput { venueName() } ?: return
    when (val result = database.onDatabaseThread { Venues(it).create(actor.accountId, name) }) {
        is Venues.Created.Done -> respondJson(buildJsonObject { put("id", result.id.toString()) }, HttpStatusCode.Created)
        Venues.Created.Duplicate -> refuse(HttpStatusCode.Conflict, "duplicate")
        Venues.Created.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private fun Venues.Booking.toJson(venueId: UUID? = null) = buildJsonObject {
    if (venueId != null) put("venueId", venueId.toString())
    put("eventId", eventId.toString()); put("teamName", teamName); put("kind", kind)
    put("title", title); put("startsAt", startsAt.rfc3339()); put("endsAt", endsAt.rfc3339())
}

/** A trimmed name of 1 to 100 characters without control characters. */
private suspend fun ApplicationCall.venueName(): String = receiveJsonObject(setOf("name")).requiredString("name").trim()
    .also { require(it.length in 1..100 && it.none(Character::isISOControl)) { "name" } }

/** `from` (default now) and `to` (default 14 days later), RFC 3339; `to` after `from`, at most 62 days. */
private fun ApplicationCall.range(): Pair<OffsetDateTime, OffsetDateTime> {
    val query = request.queryParameters
    require(query.names().all { it == "from" || it == "to" } && query.names().all { query.getAll(it)?.size == 1 })
    val from = query["from"]?.let(OffsetDateTime::parse) ?: OffsetDateTime.now()
    val to = query["to"]?.let(OffsetDateTime::parse) ?: from.plusDays(14)
    require(to.isAfter(from) && Duration.between(from, to) <= Duration.ofDays(62))
    return from to to
}

private suspend fun ApplicationCall.answer(change: Venues.Change) = when (change) {
    Venues.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
    Venues.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
    Venues.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    Venues.Change.DUPLICATE -> refuse(HttpStatusCode.Conflict, "duplicate")
}
