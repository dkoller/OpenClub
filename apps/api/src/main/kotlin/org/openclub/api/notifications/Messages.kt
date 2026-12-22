package org.openclub.api.notifications

import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.UUID

internal data class Message(val subject: String, val body: String)

/** A helper shift as its reminder names it. */
internal data class Shift(val title: String, val startsAt: OffsetDateTime, val endsAt: OffsetDateTime)

/** A shift that still looks for helpers: [free] of its [needed] places. */
internal data class OpenShift(val shift: Shift, val free: Int, val needed: Int)

/** Where and when a called-up squad meets, when the coach said so. */
internal data class Meeting(val at: OffsetDateTime?, val point: String?)

/** What a coach writes to the team. */
internal data class CoachMessage(val sender: String, val subject: String, val text: String)

/**
 * The subject and body of each message, in the language of the given [Texts] and with times in the club's [zone]. They hold
 * club, team, event or announcement details and a link to [origin], never other members' names, except a coach's message,
 * which names its sender.
 */
internal class Messages(private val origin: String, private val zone: ZoneId) {
    /** [events] are of one team; the first one stands for a series. */
    fun newEvents(text: Texts, club: String, events: List<EventDetails>): Message {
        val first = events.first()
        val count = if (events.size > 1) " (${events.size})" else ""
        return Message(text.subject(club, text.newEvents, "${first.teamName} – ${first.title}$count"), buildString {
            appendLine("${first.teamName}: ${first.title}")
            events.forEach { appendLine(text.period(it.startsAt, it.endsAt, zone)) }
            first.location?.let { appendLine("${text.place}: $it") }
            first.notes?.let { appendLine(); appendLine(it) }
            append(text.footer(origin))
        })
    }

    fun eventChanged(text: Texts, club: String, event: EventDetails, cancelled: Boolean) =
        Message(text.subject(club, if (cancelled) text.cancelled else text.changed, "${event.teamName} – ${event.title}"), buildString {
            appendLine("${event.teamName}: ${event.title}")
            appendLine(text.period(event.startsAt, event.endsAt, zone))
            if (cancelled) appendLine(text.cancelledLine)
            event.location?.let { appendLine("${text.place}: $it") }
            event.notes?.let { appendLine(); appendLine(it) }
            append(text.footer(origin))
        })

    /** One line for each of [events], the earliest first. */
    fun eventsBulkChanged(text: Texts, club: String, events: List<EventDetails>, cancelled: Boolean) =
        Message(text.subject(club, if (cancelled) text.cancelled else text.changed, "${events.size} × ${events.first().teamName}"), buildString {
            events.sortedBy { it.startsAt }.forEach { event ->
                val place = event.location?.let { " – ${text.place}: $it" }.orEmpty()
                appendLine("${event.teamName}: ${event.title}, ${text.period(event.startsAt, event.endsAt, zone)}$place")
            }
            append(text.footer(origin))
        })

    /** [teamName] is null for a club-wide announcement. */
    fun announcement(text: Texts, club: String, teamName: String?, title: String, body: String) =
        Message(text.subject(club, text.announcement, title), buildString {
            teamName?.let { appendLine(it) }
            appendLine(title)
            appendLine()
            appendLine(body)
            append(text.footer(origin))
        })

    fun shiftReminder(text: Texts, club: String, shift: Shift, teamName: String, eventTitle: String) =
        Message(text.subject(club, text.reminder, "${shift.title} – $teamName"), buildString {
            appendLine("${shift.title}: ${text.period(shift.startsAt, shift.endsAt, zone)}")
            appendLine("$teamName: $eventTitle")
            append(text.footer(origin))
        })

    fun helpersWanted(text: Texts, club: String, eventId: UUID, event: EventDetails, shifts: List<OpenShift>) =
        Message(text.subject(club, text.helpersWanted, "${event.teamName} – ${event.title}"), buildString {
            appendLine("${event.teamName}: ${event.title}")
            appendLine(text.period(event.startsAt, event.endsAt, zone))
            event.location?.let { appendLine("${text.place}: $it") }
            appendLine()
            for ((shift, free, needed) in shifts) {
                appendLine("${shift.title}, ${text.period(shift.startsAt, shift.endsAt, zone)}: ${text.freePlaces.format(free, needed)}")
            }
            append(text.footer("$origin/#/schedule/$eventId"))
        })

    fun answerMissing(text: Texts, club: String, eventId: UUID, event: EventDetails) =
        Message(text.subject(club, text.answerReminder, "${event.teamName} – ${event.title}"), buildString {
            appendLine("${event.teamName}: ${event.title}")
            appendLine(text.period(event.startsAt, event.endsAt, zone))
            event.location?.let { appendLine("${text.place}: $it") }
            appendLine()
            appendLine(text.answerPlease)
            append(text.footer("$origin/#/schedule/$eventId"))
        })

    fun fromCoach(text: Texts, club: String, eventId: UUID, event: EventDetails, message: CoachMessage) =
        Message(text.subject(club, event.teamName, message.subject), buildString {
            appendLine("${event.teamName}: ${event.title}, ${text.period(event.startsAt, event.endsAt, zone)}")
            appendLine("${text.from}: ${message.sender}")
            appendLine()
            appendLine(message.text)
            append(text.footer("$origin/#/schedule/$eventId"))
        })

    fun squadCalled(text: Texts, club: String, eventId: UUID, event: EventDetails, meeting: Meeting) =
        Message(text.subject(club, text.squadCalled, "${event.teamName} – ${event.title}"), buildString {
            appendLine("${event.teamName}: ${event.title}")
            appendLine(text.period(event.startsAt, event.endsAt, zone))
            event.location?.let { appendLine("${text.place}: $it") }
            meeting.at?.let { appendLine("${text.meetAt}: ${text.moment(it, zone)}") }
            meeting.point?.let { appendLine("${text.meetingPoint}: $it") }
            append(text.footer("$origin/#/schedule/$eventId"))
        })

    fun rideWanted(text: Texts, club: String, eventId: UUID, event: EventDetails) =
        Message(text.subject(club, text.rideWanted, "${event.teamName} – ${event.title}"), buildString {
            appendLine("${event.teamName}: ${event.title}")
            appendLine(text.period(event.startsAt, event.endsAt, zone))
            appendLine()
            appendLine(text.rideWantedLine)
            append(text.footer("$origin/#/schedule/$eventId"))
        })
}
