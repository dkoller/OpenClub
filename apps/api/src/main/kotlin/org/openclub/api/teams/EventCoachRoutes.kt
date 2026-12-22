package org.openclub.api.teams

import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.clubZone
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.members.isCrossSiteRequest
import org.openclub.api.members.optionalText
import org.openclub.api.notifications.Notifier
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.UUID

/** 500 member IDs as JSON. */
private const val PRESENCE_BODY = 24 * 1024

// The handlers behind the coach routes of EventAnswerHttpRoutes.kt: presence, call-ups, coach messages and the J+S
// list. The routes check MANAGE_TEAMS on some team first; the services check the event's own team.

internal suspend fun ApplicationCall.presence(actor: ActiveSession, database: DatabaseRuntime) {
    val event = validInput { uuidParameter("eventId") } ?: return
    when (val result = database.onDatabaseThread { EventPresence(it).read(actor.accountId, event) }) {
        is EventPresence.Listing.Found -> respondJson(buildJsonObject {
            put("open", result.open)
            put("items", JsonArray(result.people.map { buildJsonObject {
                put("memberId", it.memberId.toString())
                put("displayName", it.displayName)
                put("role", it.role.name)
                put("response", it.response)
                put("present", it.present)
            } }))
        })
        EventPresence.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        EventPresence.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

internal suspend fun ApplicationCall.replacePresence(actor: ActiveSession, database: DatabaseRuntime) {
    val (event, present) = validInput {
        uuidParameter("eventId") to receiveJsonObject(setOf("present"), maxBytes = PRESENCE_BODY).uuidSet("present", 500)
    } ?: return
    when (database.onDatabaseThread { EventPresence(it).replace(actor.accountId, event, present) }) {
        EventPresence.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
        EventPresence.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
        EventPresence.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
        EventPresence.Change.CLOSED -> refuse(HttpStatusCode.Conflict, "not_started")
        EventPresence.Change.INVALID -> refuse(HttpStatusCode.BadRequest, "invalid")
    }
}

internal suspend fun ApplicationCall.squad(actor: ActiveSession, database: DatabaseRuntime) {
    val event = validInput { uuidParameter("eventId") } ?: return
    when (val result = database.onDatabaseThread { EventSquads(it).read(actor.accountId, event) }) {
        is EventSquads.Listing.Found -> respondJson(buildJsonObject {
            put("open", result.open)
            put("meetAt", result.meetAt?.rfc3339())
            put("meetingPoint", result.meetingPoint)
            put("items", JsonArray(result.people.map { buildJsonObject {
                put("memberId", it.memberId.toString())
                put("displayName", it.displayName)
                put("response", it.response)
                put("called", it.called)
            } }))
        })
        EventSquads.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        EventSquads.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        EventSquads.Listing.NotMatch -> refuse(HttpStatusCode.Conflict, "not_match")
    }
}

internal suspend fun ApplicationCall.replaceSquad(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier) {
    val (event, input) = validInput { uuidParameter("eventId") to squadInput() } ?: return
    when (database.onDatabaseThread { EventSquads(it, notifier).replace(actor.accountId, event, input) }) {
        EventSquads.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
        EventSquads.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
        EventSquads.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
        EventSquads.Change.NOT_MATCH -> refuse(HttpStatusCode.Conflict, "not_match")
        EventSquads.Change.CLOSED -> refuse(HttpStatusCode.Conflict, "closed")
        EventSquads.Change.INVALID -> refuse(HttpStatusCode.BadRequest, "invalid")
    }
}

private suspend fun ApplicationCall.squadInput(): EventSquads.Input {
    val body = receiveJsonObject(setOf("memberIds", "meetAt", "meetingPoint"), maxBytes = PRESENCE_BODY)
    val meetAt = body.optionalText("meetAt")?.let(OffsetDateTime::parse)
    require(meetAt == null || meetAt.isPlausible()) { "meetAt" }
    return EventSquads.Input(body.uuidSet("memberIds", 500), meetAt, text(body.optionalText("meetingPoint"), 200))
}

private class CoachMessageInput(val eventId: UUID, val audience: CoachMessages.Audience, val subject: String, val body: String)

private suspend fun ApplicationCall.coachMessageInput(): CoachMessageInput {
    val event = uuidParameter("eventId")
    val json = receiveJsonObject(setOf("audience", "subject", "body"), maxBytes = 32 * 1024)
    return CoachMessageInput(event, CoachMessages.Audience.valueOf(json.requiredString("audience")),
        requireNotNull(text(json.requiredString("subject"), 150)) { "subject" },
        requireNotNull(text(json.requiredString("body"), 5000, multiline = true)) { "body" })
}

internal suspend fun ApplicationCall.sendCoachMessage(actor: ActiveSession, database: DatabaseRuntime, notifier: Notifier) {
    val input = validInput { coachMessageInput() } ?: return
    val result = database.onDatabaseThread {
        CoachMessages(it, notifier).send(actor.accountId, input.eventId, input.audience, input.subject, input.body)
    }
    when (result) {
        is CoachMessages.Outcome.Sent -> respondJson(buildJsonObject { put("members", result.members) })
        CoachMessages.Outcome.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        CoachMessages.Outcome.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        CoachMessages.Outcome.EmailOff -> refuse(HttpStatusCode.Conflict, "email_off")
        CoachMessages.Outcome.Limit -> refuse(HttpStatusCode.Conflict, "limit")
        CoachMessages.Outcome.NotMatch -> refuse(HttpStatusCode.Conflict, "not_match")
        CoachMessages.Outcome.Closed -> refuse(HttpStatusCode.Conflict, "closed")
    }
}

/**
 * The J+S check (JSON) or the NDS import file (CSV, audited) for a team's dates `from`..`to` (ISO dates, Swiss time,
 * defaults as for the statistics). Session (401), cross-site request for the file (403), `MANAGE_TEAMS` somewhere
 * (403), input (400), then the team (403/404).
 */
internal suspend fun ApplicationCall.jsAttendance(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, database: DatabaseRuntime, file: Boolean,
) = readSession(sessions, cookies) { actor ->
    if (file && isCrossSiteRequest()) return@readSession refuse(HttpStatusCode.Forbidden, "forbidden")
    if (!database.onDatabaseThread { TeamEvents(it).holdsSomeTeamCapability(actor.accountId, Capability.MANAGE_TEAMS) }) {
        return@readSession refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    val today = database.onDatabaseThread { LocalDate.now(it.clubZone()) }
    val (team, dates) = validInput { uuidParameter("teamId") to dateRange(today) } ?: return@readSession
    val (from, to) = dates
    when (val result = database.onDatabaseThread { EventPresence(it).export(actor.accountId, team, from, to, audit = file) }) {
        is EventPresence.Export.Found -> if (file) {
            response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment
                .withParameter(ContentDisposition.Parameters.FileName, "js-attendance-$from-$to.csv").toString())
            response.header("X-Content-Type-Options", "nosniff")
            respondText(EventPresence.csv(result.check.rows), ContentType.Text.CSV.withParameter("charset", "utf-8"))
        } else respondJson(buildJsonObject {
            put("from", from.toString())
            put("to", to.toString())
            put("rows", result.check.rows.size)
            put("withoutNumber", JsonArray(result.check.withoutNumber.map(::JsonPrimitive)))
            put("trainingsWithoutPlace", JsonArray(result.check.trainingsWithoutPlace.map(::JsonPrimitive)))
        })
        EventPresence.Export.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        EventPresence.Export.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}
