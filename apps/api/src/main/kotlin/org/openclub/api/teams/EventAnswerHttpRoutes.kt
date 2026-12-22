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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.clubZone
import org.openclub.api.members.optionalText
import org.openclub.api.notifications.Notifier
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.time.LocalDate
import java.util.UUID

/** Events one "Yes to all" may list (1.44.0): about two months of trainings; 60 IDs fit the 4 KiB body limit. */
private const val BULK_ANSWERS = 60

/**
 * What happens around one event (split from TeamEventHttpRoutes.kt on 2026-11-28): answers and their reminders
 * (1.11.0, 1.25.0, notes and deadline 1.39.0), statistics, presence and the J+S list (1.34.0), call-ups (1.35.0) and
 * coach messages (from presence on, the handlers are in EventCoachRoutes.kt). The same order of answers as
 * TeamEventHttpRoutes.kt; responses are `no-store`.
 */
internal fun Application.installEventAnswerHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    notifier: Notifier = Notifier.DISABLED,
) {
    routing {
        get("/api/v1/events/{eventId}/attendance") {
            call.readAsTeamViewer(sessions, cookies, database) { call.eventAnswers(it, database) }
        }
        get("/api/v1/teams/{teamId}/attendance-statistics") {
            call.readAsTeamViewer(sessions, cookies, database) { call.attendanceStatistics(it, database) }
        }
        // A coach reminds everyone who has not answered (1.25.0): 200 with the count, 409 `closed` once the event
        // started or was cancelled, `email_off` without a mail configuration, `recent` within 12 hours of the last one.
        post("/api/v1/events/{eventId}/attendance-reminders") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.remind(it, database, notifier) }
        }
        // Actual attendance (1.27.0): who came, recorded by a coach once the event has started.
        get("/api/v1/events/{eventId}/presence") {
            call.readAsTeamManager(sessions, cookies, database) { call.presence(it, database) }
        }
        put("/api/v1/events/{eventId}/presence") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.replacePresence(it, database) }
        }
        // Match squads (1.28.0): the team's managers call up members for a match until it starts.
        get("/api/v1/events/{eventId}/squad") {
            call.readAsTeamManager(sessions, cookies, database) { call.squad(it, database) }
        }
        put("/api/v1/events/{eventId}/squad") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.replaceSquad(it, database, notifier) }
        }
        // Coach messages (1.31.0): an email to part of the event's people, sent by the server, 10 per team per day.
        post("/api/v1/events/{eventId}/messages") {
            call.changeAsTeamManager(sessions, cookies, origin, database) { call.sendCoachMessage(it, database, notifier) }
        }
        get("/api/v1/teams/{teamId}/js-attendance") {
            call.jsAttendance(sessions, cookies, database, file = false)
        }
        get("/api/v1/teams/{teamId}/js-attendance.csv") {
            call.jsAttendance(sessions, cookies, database, file = true)
        }
        put("/api/v1/events/{eventId}/attendance/{memberId}") {
            call.changeAsMember(sessions, cookies, origin, database) { call.changeAnswer(it, database, clear = false) }
        }
        delete("/api/v1/events/{eventId}/attendance/{memberId}") {
            call.changeAsMember(sessions, cookies, origin, database) { call.changeAnswer(it, database, clear = true) }
        }
        // "Yes to all" (1.44.0): one answer for the listed open events that have none yet; existing answers stay.
        post("/api/v1/attendance/bulk") {
            call.changeAsMember(sessions, cookies, origin, database) { call.answerOpenEvents(it, database) }
        }
    }
}

private suspend fun ApplicationCall.eventAnswers(actor: ActiveSession, database: DatabaseRuntime) {
    val event = validInput { uuidParameter("eventId") } ?: return
    when (val result = database.onDatabaseThread { EventAttendance(it).list(actor.accountId, event) }) {
        is EventAttendance.Listing.Found -> respondJson(buildJsonObject {
            put("items", JsonArray(result.answers.map { buildJsonObject {
                put("displayName", it.displayName)
                put("response", it.response?.name)
                put("note", it.note)
            } }))
            put("counts", result.counts.toJson())
        })
        EventAttendance.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        EventAttendance.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.attendanceStatistics(actor: ActiveSession, database: DatabaseRuntime) {
    val today = database.onDatabaseThread { LocalDate.now(it.clubZone()) }
    val (team, dates) = validInput { uuidParameter("teamId") to dateRange(today) } ?: return
    when (val result = database.onDatabaseThread { EventAttendance(it).statistics(actor.accountId, team, dates.first, dates.second) }) {
        is EventAttendance.Statistics.Found -> respondJson(buildJsonObject {
            put("from", dates.first.toString())
            put("to", dates.second.toString())
            put("held", result.held)
            put("items", JsonArray(result.rows.map { buildJsonObject {
                put("displayName", it.displayName)
                put("yes", it.yes); put("no", it.no); put("maybe", it.maybe); put("noAnswer", it.noAnswer)
            } }))
            put("totals", buildJsonObject {
                put("yes", result.rows.sumOf { it.yes }); put("no", result.rows.sumOf { it.no })
                put("maybe", result.rows.sumOf { it.maybe }); put("noAnswer", result.rows.sumOf { it.noAnswer })
            })
        })
        EventAttendance.Statistics.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        EventAttendance.Statistics.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.remind(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier) {
    val event = validInput { uuidParameter("eventId") } ?: return
    when (val result = database.onDatabaseThread { AnswerReminders(it, notifier).remind(actor.accountId, event) }) {
        is AnswerReminders.Outcome.Done -> respondJson(buildJsonObject { put("reminded", result.reminded) })
        AnswerReminders.Outcome.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        AnswerReminders.Outcome.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        AnswerReminders.Outcome.Closed -> refuse(HttpStatusCode.Conflict, "closed")
        AnswerReminders.Outcome.EmailOff -> refuse(HttpStatusCode.Conflict, "email_off")
        AnswerReminders.Outcome.Recent -> refuse(HttpStatusCode.Conflict, "recent")
    }
}

/**
 * Answer (PUT) or clear (DELETE) one member's attendance. Session (401), Origin and CSRF (403), an active membership
 * (403), the IDs and body (400); then one 403 for every event or member the actor may not answer for, and 409 once
 * the event has started or is cancelled.
 */
private suspend fun ApplicationCall.changeAnswer(actor: ActiveSession, database: DatabaseRuntime, clear: Boolean) {
    val (event, member) = validInput { uuidParameter("eventId") to uuidParameter("memberId") } ?: return
    val change = if (clear) database.onDatabaseThread { EventAttendance(it).clear(actor.accountId, event, member) }
    else {
        val input = validInput { answerInput() } ?: return
        database.onDatabaseThread { EventAttendance(it).answer(actor.accountId, event, member, input.response, input.setNote, input.note) }
    }
    when (change) {
        EventAttendance.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
        EventAttendance.Change.CLOSED -> refuse(HttpStatusCode.Conflict, "conflict")
        EventAttendance.Change.DEADLINE -> refuse(HttpStatusCode.Conflict, "answers_closed")
        EventAttendance.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

/** Since 1.39.0 an optional `note` (at most 100 characters): left out keeps the stored note, null or blank removes it. */
private class AnswerInput(val response: EventAttendance.Response, val setNote: Boolean, val note: String?)

private suspend fun ApplicationCall.answerInput(): AnswerInput {
    val body = receiveJsonObject(setOf("response"), setOf("note"))
    return AnswerInput(EventAttendance.Response.valueOf(body.requiredString("response")), "note" in body,
        text(body.optionalText("note"), NOTE_LENGTH))
}

private suspend fun ApplicationCall.answerOpenEvents(actor: ActiveSession, database: DatabaseRuntime) {
    val (member, response, events) = validInput {
        val body = receiveJsonObject(setOf("memberId", "response", "eventIds"))
        val events = body.uuidSet("eventIds", BULK_ANSWERS)
        require(events.isNotEmpty()) { "eventIds" }
        Triple(UUID.fromString(body.requiredString("memberId")), EventAttendance.Response.valueOf(body.requiredString("response")), events)
    } ?: return
    val filled = database.onDatabaseThread { EventAttendance(it).answerOpen(actor.accountId, member, events, response) }
        ?: return refuse(HttpStatusCode.Forbidden, "forbidden")
    respondJson(buildJsonObject { put("answered", filled.answered); put("skipped", filled.skipped) })
}
