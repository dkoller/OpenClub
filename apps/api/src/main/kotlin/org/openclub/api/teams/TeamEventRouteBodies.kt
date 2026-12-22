package org.openclub.api.teams

import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.members.optionalText
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredBoolean
import org.openclub.api.requiredInt
import org.openclub.api.requiredString
import org.openclub.api.rfc3339
import org.openclub.api.uuidParameter
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

private val EVENT_FIELDS = setOf("kind", "title", "startsAt", "endsAt")
private val OPTIONAL_FIELDS = setOf("location", "notes", "venueId", "answersUntil")

/** Notes of 2,000 characters and a 200-character title and place can exceed 4 KiB as JSON. */
private const val EVENT_BODY = 16 * 1024

/** A note with an answer or an absence (1.39.0). */
internal const val NOTE_LENGTH = 100
private val EARLIEST = OffsetDateTime.parse("2000-01-01T00:00:00Z")
private val LATEST = OffsetDateTime.parse("2100-01-01T00:00:00Z")

/** A start or meeting time from 2000 to 2099. */
internal fun OffsetDateTime.isPlausible(): Boolean = !isBefore(EARLIEST) && isBefore(LATEST)

internal class NewEventsInput(val team: UUID, val event: TeamEvents.Input, val starts: List<OffsetDateTime>)

internal suspend fun ApplicationCall.newEventsInput(): NewEventsInput {
    val team = uuidParameter("teamId")
    val body = receiveJsonObject(EVENT_FIELDS, OPTIONAL_FIELDS + setOf("repeatWeeklyUntil", "timeZone", "repeatEveryWeeks"), EVENT_BODY)
    val event = body.eventInput()
    val until = body.optionalText("repeatWeeklyUntil")?.let(LocalDate::parse)
    val zone = body.optionalText("timeZone")?.let(ZoneId::of)
    require((until == null) == (zone == null)) { "A weekly repeat needs both an end date and a time zone" }
    // Every 1–4 weeks (1.40.0), only with a repeat; default every week.
    val every = if ("repeatEveryWeeks" in body) body.requiredInt("repeatEveryWeeks", 1..4) else 1
    require(until != null || "repeatEveryWeeks" !in body) { "repeatEveryWeeks" }
    val starts = requireNotNull(TeamEvents.weeklyStarts(event.startsAt, until, zone, every.toLong())) { "Too many copies" }
    return NewEventsInput(team, event, starts)
}

internal class EventChangeInput(val eventId: UUID, val event: TeamEvents.Input, val cancelled: Boolean)

internal suspend fun ApplicationCall.eventChangeInput(): EventChangeInput {
    val id = uuidParameter("eventId")
    val body = receiveJsonObject(EVENT_FIELDS + "cancelled", OPTIONAL_FIELDS, EVENT_BODY)
    return EventChangeInput(id, body.eventInput(), body.requiredBoolean("cancelled"))
}

internal suspend fun ApplicationCall.bulkEventsInput(): BulkEvents.Input {
    val body = receiveJsonObject(setOf("teamIds", "from", "to", "kinds", "action", "location", "preview"), setOf("venueId", "startTime", "endTime"))
    val teams = body.uuidSet("teamIds", 50)
    require(teams.isNotEmpty())
    val (from, to) = checkedDates(strictDate(body.requiredString("from")), strictDate(body.requiredString("to")))
    val kinds = requireNotNull(body["kinds"] as? JsonArray) { "kinds" }.map { kind ->
        TeamEvents.Kind.valueOf(requireNotNull((kind as? JsonPrimitive)?.takeIf { it.isString }?.content) { "kind" })
    }
    require(kinds.isNotEmpty() && kinds.toSet().size == kinds.size)
    val action = BulkEvents.Action.valueOf(body.requiredString("action"))
    val location = text(body.optionalText("location"), 200)
    require(action == BulkEvents.Action.SET_LOCATION || location == null)
    // SET_VENUE (1.30.0) names a venue, or null to clear it; other actions take no venue.
    val venue = body.optionalText("venueId")?.let(UUID::fromString)
    require(action == BulkEvents.Action.SET_VENUE || venue == null)
    // SET_TIMES (1.40.0) needs both times ("18:30"), the end after the start; other actions take none.
    val startTime = body.optionalText("startTime")?.let(::localTime)
    val endTime = body.optionalText("endTime")?.let(::localTime)
    if (action == BulkEvents.Action.SET_TIMES) require(startTime != null && endTime != null && endTime.isAfter(startTime))
    else require(startTime == null && endTime == null)
    return BulkEvents.Input(teams, from, to, kinds.toSet(), action, location, body.requiredBoolean("preview"), venue, startTime, endTime)
}

/** A local time of day, "18:30". */
private fun localTime(value: String): LocalTime =
    LocalTime.parse(value, DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT))

private fun JsonObject.eventInput(): TeamEvents.Input {
    val kind = TeamEvents.Kind.valueOf(requiredString("kind"))
    val title = requireNotNull(text(requiredString("title"), 200)) { "title" }
    val startsAt = OffsetDateTime.parse(requiredString("startsAt"))
    val endsAt = OffsetDateTime.parse(requiredString("endsAt"))
    require(startsAt.isPlausible()) { "start" }
    require(endsAt.isAfter(startsAt) && Duration.between(startsAt, endsAt) <= Duration.ofDays(7)) { "end" }
    // The answer deadline (1.39.0) lies before the start and at most 60 days before it.
    val answersUntil = optionalText("answersUntil")?.let(OffsetDateTime::parse)
    require(answersUntil == null || (answersUntil.isBefore(startsAt) && Duration.between(answersUntil, startsAt) <= Duration.ofDays(60))) { "answersUntil" }
    return TeamEvents.Input(kind, title, startsAt, endsAt, text(optionalText("location"), 200), text(optionalText("notes"), 2000, multiline = true),
        optionalText("venueId")?.let(UUID::fromString), answersUntil)
}

internal fun TeamEvents.Event.toJson(withFor: Boolean) = buildJsonObject {
    put("id", id.toString())
    put("teamId", teamId.toString())
    put("teamName", teamName)
    put("kind", kind.name)
    put("title", title)
    put("startsAt", startsAt.rfc3339())
    put("endsAt", endsAt.rfc3339())
    put("location", location)
    put("notes", notes)
    put("cancelled", cancelled)
    put("counts", counts.toJson())
    put("venueId", venueId?.toString())
    put("venueName", venueName)
    put("answersUntil", answersUntil?.rfc3339())
    if (withFor) put("for", JsonArray(forMembers.map { it.toJson() }))
}

private fun TeamEvents.For.toJson() = buildJsonObject {
    put("id", id.toString()); put("firstName", firstName)
    put("response", response?.name)
    put("note", note)
    put("squad", squad?.toJson() ?: JsonNull)
}

private fun TeamEvents.Squad.toJson() = buildJsonObject {
    put("called", called)
    put("meetAt", meetAt)
    put("meetingPoint", meetingPoint)
}

internal fun EventAttendance.Counts.toJson() = buildJsonObject { put("yes", yes); put("no", no); put("maybe", maybe) }
