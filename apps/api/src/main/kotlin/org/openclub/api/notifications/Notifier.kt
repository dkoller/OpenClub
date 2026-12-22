package org.openclub.api.notifications

import org.jooq.DSLContext
import org.openclub.api.members.InvitationMail
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * What the app reports to its members (OpenAPI 1.19.0, ADR-0008 addendum 23): one function for each thing that happened.
 * It queues the message in the caller's transaction, so a message is queued exactly when the change it reports commits.
 * [Recipients] picks who gets it, [Messages] and [Texts] word it, [Outbox] stores it and [MailWorker] sends it;
 * [reminders] holds the messages that are due at a time.
 */
internal class Notifier(config: MailConfig?, private val origin: String, val push: PushConfig? = null) {
    /** Whether this installation sends email at all: only with an SMTP host (FR-005). */
    val sendsEmail: Boolean = config != null

    /** Messages are queued when the club sends email or push notifications (1.33.0). */
    val enabled: Boolean = sendsEmail || push != null

    /** Invitation emails (1.45.0), only when the club sends email: push cannot reach someone without a sign-in. */
    val invitations: InvitationMail? get() = if (sendsEmail) InvitationMail(origin) else null

    // The zone is only used to write messages, which needs a configuration; UTC only for a disabled notifier.
    private val messages = Messages(origin, config?.zone ?: ZoneOffset.UTC)
    private val outbox = Outbox(sendsEmail)

    val reminders = Reminders(enabled, messages, outbox)

    /** New events of one team (a weekly series is one message). Past events are left out. */
    fun eventsCreated(db: DSLContext, ids: List<UUID>) {
        if (!enabled || ids.isEmpty()) return
        val events = EventDetails.find(db, ids).filter { it.endsAt.isAfter(OffsetDateTime.now()) }
        val first = events.firstOrNull() ?: return
        val people = Recipients.team(db, first.teamId, MessageKind.NEW_EVENTS)
        outbox.queue(db, MessageKind.NEW_EVENTS, people) { text, club -> messages.newEvents(text, club, events) }
    }

    /** A changed, cancelled or reinstated event that has not ended (deleted ones: [eventCancelled]). */
    fun eventChanged(db: DSLContext, id: UUID, cancelled: Boolean) {
        if (enabled) EventDetails.find(db, id)?.let { reportChange(db, it, cancelled) }
    }

    /** A deleted event that had not ended. */
    fun eventCancelled(db: DSLContext, event: EventDetails) {
        if (enabled) reportChange(db, event, cancelled = true)
    }

    private fun reportChange(db: DSLContext, event: EventDetails, cancelled: Boolean) {
        if (!event.endsAt.isAfter(OffsetDateTime.now())) return
        val kind = MessageKind.ofChange(cancelled)
        outbox.queue(db, kind, Recipients.team(db, event.teamId, kind)) { text, club -> messages.eventChanged(text, club, event, cancelled) }
    }

    /**
     * A bulk change (OpenAPI 1.29.0, ADR-0008 addendum 33): one message per recipient listing every changed or
     * cancelled event of their teams (and their minors' teams), instead of one message per event.
     */
    fun eventsBulkChanged(db: DSLContext, ids: List<UUID>, cancelled: Boolean) {
        if (!enabled || ids.isEmpty()) return
        val kind = MessageKind.ofChange(cancelled)
        val events = EventDetails.find(db, ids).filter { it.endsAt.isAfter(OffsetDateTime.now()) }
        val byPerson = linkedMapOf<Recipient, MutableList<EventDetails>>()
        for ((teamId, teamEvents) in events.groupBy { it.teamId }) {
            Recipients.team(db, teamId, kind).forEach { byPerson.getOrPut(it) { mutableListOf() } += teamEvents }
        }
        for ((person, list) in byPerson) {
            outbox.queue(db, kind, listOf(person)) { text, club -> messages.eventsBulkChanged(text, club, list, cancelled) }
        }
    }

    /** A new announcement for its audience: the team, or every member when it is club-wide. */
    fun announcementPosted(db: DSLContext, id: UUID) {
        if (!enabled) return
        val row = db.fetchOne(
            """SELECT a.team_id, t.name AS team_name, a.title, a.body FROM announcements a
               LEFT JOIN teams t ON t.id = a.team_id WHERE a.id = ?""", id) ?: return
        val teamId = row.get("team_id", UUID::class.java)
        val people = if (teamId == null) Recipients.club(db, MessageKind.ANNOUNCEMENT) else Recipients.team(db, teamId, MessageKind.ANNOUNCEMENT)
        outbox.queue(db, MessageKind.ANNOUNCEMENT, people) { text, club ->
            messages.announcement(text, club, row.get("team_name", String::class.java), row.get("title", String::class.java),
                row.get("body", String::class.java))
        }
    }

    /** See [Reminders.answersMissing]. */
    fun answerReminders(db: DSLContext, eventId: UUID): Int = reminders.answersMissing(db, eventId)

    /**
     * A coach message (OpenAPI 1.31.0, ADR-0008 addendum 35): the coach's subject and text, with the event and the
     * sender's name, to each of [members] and the guardians of a current minor among them (naming the child).
     */
    fun coachMessage(db: DSLContext, eventId: UUID, members: List<UUID>, message: CoachMessage) {
        if (!enabled || members.isEmpty()) return
        val event = EventDetails.find(db, eventId) ?: return
        for (member in members) {
            val people = Recipients.member(db, member, MessageKind.TEAM_MESSAGE)
            outbox.queue(db, MessageKind.TEAM_MESSAGE, people, about = member) { text, club -> messages.fromCoach(text, club, eventId, event, message) }
        }
    }

    /**
     * Squad calls (OpenAPI 1.28.0, ADR-0008 addendum 32): one message per newly called member to that member and, for a
     * current minor, their guardians (naming the child), with the match, the meeting time and the meeting point.
     */
    fun squadCalled(db: DSLContext, eventId: UUID, members: Collection<UUID>) {
        if (!enabled || members.isEmpty()) return
        val event = EventDetails.find(db, eventId)?.takeIf { it.startsAt.isAfter(OffsetDateTime.now()) } ?: return
        val squad = db.fetchOne("SELECT meet_at, meeting_point FROM event_squads WHERE event_id = ?", eventId)
        val meeting = Meeting(squad?.get("meet_at", OffsetDateTime::class.java), squad?.get("meeting_point", String::class.java))
        for (member in members.sorted()) {
            val people = Recipients.member(db, member, MessageKind.SQUAD_CALLED)
            outbox.queue(db, MessageKind.SQUAD_CALLED, people, about = member) { text, club -> messages.squadCalled(text, club, eventId, event, meeting) }
        }
    }

    /**
     * The first ride request of an event (OpenAPI 1.41.0, ADR-0008 addendum 44): one message to each of [drivers], who
     * already offer a ride to it, without the name of who asked, under the `teamMessages` switch.
     */
    fun rideRequested(db: DSLContext, eventId: UUID, drivers: List<UUID>) {
        if (!enabled) return
        val event = EventDetails.find(db, eventId)?.takeIf { it.startsAt.isAfter(OffsetDateTime.now()) } ?: return
        val people = Recipients.members(db, drivers, MessageKind.TEAM_MESSAGE)
        outbox.queue(db, MessageKind.TEAM_MESSAGE, people) { text, club -> messages.rideWanted(text, club, eventId, event) }
    }

    companion object {
        val DISABLED = Notifier(null, "")
    }
}
