package org.openclub.api.teams

import io.ktor.http.ContentType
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
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import org.openclub.api.uuidParameter
import org.openclub.api.validInput

/**
 * Trainings and events (OpenAPI 1.10.0, ADR-0008 addendum 13): reading, creating, changing in bulk and deleting them.
 * Answers, presence, call-ups and coach messages are in EventAnswerHttpRoutes.kt. Order of answers: session (401); for changes exact
 * Origin and CSRF (403); a team grant on some team, or for `/me/events` an active membership (403); then the input
 * (400); then the team or event itself (403 without the grant for it, 404 when it does not exist). Responses are
 * `no-store`; times are RFC 3339 and answered in UTC.
 */
internal fun Application.installTeamEventHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    notifier: Notifier = Notifier.DISABLED,
) {
    routing {
        get("/api/v1/me/events") {
            call.readAsMember(sessions, cookies, database) { call.myEvents(it, database) }
        }
        // One event of My schedule (1.42.0): 404 for an event none of the caller's people can see, as for a missing one.
        get("/api/v1/me/events/{eventId}") {
            call.readAsMember(sessions, cookies, database) { call.myEvent(it, database) }
        }
        get("/api/v1/teams/{teamId}/events") {
            call.readAsTeamViewer(sessions, cookies, database) { call.teamEvents(it, database) }
        }
        post("/api/v1/teams/{teamId}/events") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.createEvents(it, database, notifier) }
        }
        // Several events at once (1.29.0): cancel, reinstate or move to another place, with a preview.
        post("/api/v1/events/bulk") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.changeEvents(it, database, notifier) }
        }
        put("/api/v1/events/{eventId}") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.replaceEvent(it, database, notifier) }
        }
        delete("/api/v1/events/{eventId}") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.deleteEvent(it, database, notifier) }
        }
    }
}

private suspend fun ApplicationCall.myEvents(actor: ActiveSession, database: DatabaseRuntime) {
    val (from, to) = validInput { range() } ?: return
    val page = database.onDatabaseThread { TeamEvents(it).mine(actor.accountId, from, to) }
        ?: return refuse(HttpStatusCode.Forbidden, "forbidden")
    respondJson(buildJsonObject {
        put("items", JsonArray(page.events.map { it.toJson(withFor = true) }))
        put("truncated", page.truncated)
    })
}

private suspend fun ApplicationCall.myEvent(actor: ActiveSession, database: DatabaseRuntime) {
    val event = validInput { uuidParameter("eventId") } ?: return
    val found = database.onDatabaseThread { TeamEvents(it).mineOne(actor.accountId, event) }
        ?: return refuse(HttpStatusCode.NotFound, "not_found")
    respondJson(found.toJson(withFor = true))
}

private suspend fun ApplicationCall.teamEvents(actor: ActiveSession, database: DatabaseRuntime) {
    val (team, range) = validInput { uuidParameter("teamId") to range() } ?: return
    when (val result = database.onDatabaseThread { TeamEvents(it).listForTeam(actor.accountId, team, range.first, range.second) }) {
        is TeamEvents.Listing.Found -> respondJson(buildJsonObject {
            put("items", JsonArray(result.page.events.map { it.toJson(withFor = false) }))
            put("truncated", result.page.truncated)
            put("canManage", result.canManage)
        })
        TeamEvents.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        TeamEvents.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.createEvents(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier) {
    val input = validInput { newEventsInput() } ?: return
    val created = venueRace {
        database.onDatabaseThread { TeamEvents(it, notifier).createAtomically(actor.accountId, input.team, input.event, input.starts) }
    }
    when (created) {
        null -> refuse(HttpStatusCode.Conflict, "venue_taken")
        is TeamEvents.Created.Done -> respondJson(buildJsonObject {
            put("ids", JsonArray(created.ids.map { JsonPrimitive(it.toString()) }))
        }, HttpStatusCode.Created)
        TeamEvents.Created.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        TeamEvents.Created.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        TeamEvents.Created.UnknownVenue -> refuse(HttpStatusCode.BadRequest, "invalid")
        is TeamEvents.Created.VenueTaken -> venueTaken(created.clash)
    }
}

private suspend fun ApplicationCall.changeEvents(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier) {
    val input = validInput { bulkEventsInput() } ?: return
    when (val result = venueRace { database.onDatabaseThread { BulkEvents(it, notifier).apply(actor.accountId, input) } }) {
        // Two of the moved events, or a moved one and another, would hold the venue at the same time.
        null -> refuse(HttpStatusCode.Conflict, "venue_taken")
        is BulkEvents.Result.Done -> respondJson(buildJsonObject { put("matched", result.matched); put("changed", result.changed) })
        BulkEvents.Result.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        BulkEvents.Result.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        BulkEvents.Result.TooMany -> refuse(HttpStatusCode.Conflict, "too_many")
        BulkEvents.Result.UnknownVenue -> refuse(HttpStatusCode.BadRequest, "invalid")
    }
}

private suspend fun ApplicationCall.replaceEvent(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier) {
    val input = validInput { eventChangeInput() } ?: return
    val (change, clash) = venueRace {
        database.onDatabaseThread { TeamEvents(it, notifier).replaceAtomically(actor.accountId, input.eventId, input.event, input.cancelled) }
    } ?: (TeamEvents.Change.VENUE_TAKEN to null)
    if (change == TeamEvents.Change.VENUE_TAKEN && clash != null) venueTaken(clash) else answer(change)
}

private suspend fun ApplicationCall.deleteEvent(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier) {
    val event = validInput { uuidParameter("eventId") } ?: return
    answer(database.onDatabaseThread { TeamEvents(it, notifier).deleteAtomically(actor.accountId, event) })
}

private suspend fun ApplicationCall.answer(change: TeamEvents.Change) = when (change) {
    TeamEvents.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
    TeamEvents.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
    TeamEvents.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    TeamEvents.Change.UNKNOWN_VENUE -> refuse(HttpStatusCode.BadRequest, "invalid")
    TeamEvents.Change.VENUE_TAKEN -> refuse(HttpStatusCode.Conflict, "venue_taken")
}

/** 409 `venue_taken` with the event already holding the venue (team, title, start), so the coach can choose. */
private suspend fun ApplicationCall.venueTaken(clash: TeamEvents.Clash) = respondText(buildJsonObject {
    put("code", "venue_taken")
    put("clash", buildJsonObject {
        put("teamName", clash.teamName); put("title", clash.title); put("startsAt", clash.startsAt.rfc3339())
    })
}.toString(), ContentType.Application.Json, HttpStatusCode.Conflict)
