package org.openclub.api.notifications

import org.jooq.DSLContext
import org.jooq.Record
import java.time.OffsetDateTime
import java.util.UUID

/**
 * The reminders [MailWorker] queues on its own (the `queue…` functions) and the answer reminder a coach can also send.
 * Each finds what is due, records it so it never repeats and queues the messages, all in the caller's transaction.
 */
internal class Reminders(private val enabled: Boolean, private val messages: Messages, private val outbox: Outbox) {
    /**
     * Queues the reminders for sign-ups whose shift starts within the next 24 hours, once per sign-up (recorded in
     * `shift_reminders_sent` in the same transaction). The volunteer gets it, or for a current minor their guardians.
     * Returns how many sign-ups were handled.
     */
    fun queueShiftReminders(db: DSLContext, limit: Int = 200): Int {
        if (!enabled) return 0
        val due = db.fetch(
            """SELECT v.shift_id, v.member_id, s.title AS shift_title, s.starts_at, s.ends_at, e.title AS event_title,
                      t.name AS team_name, m.first_name
               FROM shift_volunteers v
               JOIN event_shifts s ON s.id = v.shift_id
               JOIN team_events e ON e.id = s.event_id
               JOIN teams t ON t.id = e.team_id
               JOIN members m ON m.id = v.member_id
               WHERE s.starts_at > now() AND s.starts_at <= now() + INTERVAL '24 hours' AND NOT e.cancelled
                 AND NOT EXISTS (SELECT 1 FROM shift_reminders_sent r WHERE r.shift_id = v.shift_id AND r.member_id = v.member_id)
               ORDER BY s.starts_at LIMIT ? FOR UPDATE OF v SKIP LOCKED""", limit)
        for (row in due) {
            val volunteer = row.get("member_id", UUID::class.java)
            val inserted = db.execute(
                "INSERT INTO shift_reminders_sent (shift_id, member_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                row.get("shift_id", UUID::class.java), volunteer)
            if (inserted == 0) continue
            val people = Recipients.member(db, volunteer, MessageKind.SHIFT_REMINDER)
            val shift = shift(row)
            outbox.queue(db, MessageKind.SHIFT_REMINDER, people, about = volunteer) { text, club ->
                messages.shiftReminder(text, club, shift, row.get("team_name", String::class.java), row.get("event_title", String::class.java))
            }
        }
        return due.size
    }

    /**
     * Helpers wanted (OpenAPI 1.24.0, ADR-0008 addendum 28): shifts that start in more than a day and at most seven
     * days and still have free places are called once each (recorded in `helper_calls_sent` in the same transaction).
     * One message per event goes to the team and the guardians of its minors, except people who already signed up for
     * a shift of that event and the guardians of children who did. Counts only, never names. Returns how many shifts
     * were called.
     */
    fun queueHelperCalls(db: DSLContext, limit: Int = 200): Int {
        if (!enabled) return 0
        val due = db.fetch(
            """SELECT s.id AS shift_id, s.title AS shift_title, s.starts_at, s.ends_at, s.needed, f.filled,
                      e.id AS event_id, e.team_id, t.name AS team_name, e.title, e.starts_at AS event_starts,
                      e.ends_at AS event_ends, e.location
               FROM event_shifts s
               JOIN team_events e ON e.id = s.event_id
               JOIN teams t ON t.id = e.team_id
               CROSS JOIN LATERAL (SELECT count(*)::int AS filled FROM shift_volunteers v WHERE v.shift_id = s.id) f
               WHERE NOT e.cancelled AND f.filled < s.needed
                 AND s.starts_at > now() + INTERVAL '1 day' AND s.starts_at <= now() + INTERVAL '7 days'
                 AND NOT EXISTS (SELECT 1 FROM helper_calls_sent h WHERE h.shift_id = s.id)
               ORDER BY e.id, s.starts_at, s.title, s.id LIMIT ? FOR UPDATE OF s SKIP LOCKED""", limit)
        val called = due.filter { row ->
            db.execute("INSERT INTO helper_calls_sent (shift_id) VALUES (?) ON CONFLICT DO NOTHING",
                row.get("shift_id", UUID::class.java)) == 1
        }
        for ((eventId, shifts) in called.groupBy { it.get("event_id", UUID::class.java) }) {
            val first = shifts.first()
            val event = EventDetails(first.get("team_id", UUID::class.java), first.get("team_name", String::class.java),
                first.get("title", String::class.java), first.get("event_starts", OffsetDateTime::class.java),
                first.get("event_ends", OffsetDateTime::class.java), first.get("location", String::class.java), null)
            val open = shifts.map {
                val needed = it.get("needed", Int::class.java)
                OpenShift(shift(it), needed - it.get("filled", Int::class.java), needed)
            }
            val helping = db.fetch(
                """SELECT v.member_id AS id FROM shift_volunteers v JOIN event_shifts s ON s.id = v.shift_id WHERE s.event_id = ?
                   UNION
                   SELECT gs.guardian_member_id FROM member_guardianships gs
                   JOIN shift_volunteers v ON v.member_id = gs.minor_member_id
                   JOIN event_shifts s ON s.id = v.shift_id WHERE s.event_id = ?""", eventId, eventId)
                .map { it.get("id", UUID::class.java) }.toSet()
            val people = Recipients.team(db, event.teamId, MessageKind.HELPERS_WANTED).filter { it.memberId !in helping }
            outbox.queue(db, MessageKind.HELPERS_WANTED, people) { text, club -> messages.helpersWanted(text, club, eventId, event, open) }
        }
        return called.size
    }

    private fun shift(row: Record) = Shift(row.get("shift_title", String::class.java),
        row.get("starts_at", OffsetDateTime::class.java), row.get("ends_at", OffsetDateTime::class.java))

    /**
     * The automatic run: events that start in more than one day and at most two days and are not cancelled get one
     * reminder each (recorded first, so it never repeats). An event with an answer deadline (1.39.0) gets it instead
     * in the 24 hours before the deadline (at least an hour before it). Returns how many events were handled.
     */
    fun queueAnswerReminders(db: DSLContext, limit: Int = 50): Int {
        if (!enabled) return 0
        val due = db.fetch(
            """SELECT e.id FROM team_events e
               WHERE NOT e.cancelled AND CASE WHEN e.answers_until IS NULL
                         THEN e.starts_at > now() + INTERVAL '1 day' AND e.starts_at <= now() + INTERVAL '2 days'
                         ELSE e.answers_until > now() + INTERVAL '1 hour' AND e.answers_until <= now() + INTERVAL '1 day' END
                 AND NOT EXISTS (SELECT 1 FROM answer_reminders r WHERE r.event_id = e.id AND r.automatic)
               ORDER BY e.starts_at LIMIT ? FOR NO KEY UPDATE OF e SKIP LOCKED""", limit).map { it.get(0, UUID::class.java) }
        for (event in due) {
            val recorded = db.execute(
                "INSERT INTO answer_reminders (event_id, automatic) VALUES (?, TRUE) ON CONFLICT DO NOTHING", event)
            if (recorded == 1) answersMissing(db, event)
        }
        return due.size
    }

    /**
     * Answer reminders (OpenAPI 1.25.0, ADR-0008 addendum 29): one message per team member without an answer (an
     * explicit one or an absence) to that member and, for a current minor, to their guardians, naming the child to the
     * guardian. The caller records the run in `answer_reminders` in the same transaction. Returns how many members
     * have not answered (also without a mail configuration, so a coach learns the number).
     */
    fun answersMissing(db: DSLContext, eventId: UUID): Int {
        val missing = db.fetch(
            """SELECT m.id FROM team_events e
               JOIN member_team_assignments a ON a.team_id = e.team_id
               JOIN members m ON m.id = a.member_id AND m.archived_at IS NULL
               WHERE e.id = ? AND NOT EXISTS (SELECT 1 FROM effective_attendance ea WHERE ea.event_id = e.id AND ea.member_id = m.id)
               ORDER BY m.id""", eventId).map { it.get(0, UUID::class.java) }
        val event = if (enabled && missing.isNotEmpty()) EventDetails.find(db, eventId) else null
        if (event != null) for (member in missing) {
            val people = Recipients.member(db, member, MessageKind.ANSWER_REMINDER)
            outbox.queue(db, MessageKind.ANSWER_REMINDER, people, about = member) { text, club -> messages.answerMissing(text, club, eventId, event) }
        }
        return missing.size
    }
}
