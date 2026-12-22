package org.openclub.api.notifications

import org.jooq.DSLContext
import org.openclub.api.database.executeNamed
import java.util.UUID

/** Why a message is sent. The name is stored with it; [column] is the member's switch in `notification_settings`. */
internal enum class MessageKind(val column: String) {
    NEW_EVENTS("new_events"), EVENT_CHANGED("event_changes"), EVENT_CANCELLED("event_changes"),
    ANNOUNCEMENT("announcements"), SHIFT_REMINDER("shift_reminders"), HELPERS_WANTED("helpers_wanted"),
    ANSWER_REMINDER("answer_reminders"), SQUAD_CALLED("squad_calls"), TEAM_MESSAGE("team_messages");

    companion object {
        fun ofChange(cancelled: Boolean) = if (cancelled) EVENT_CANCELLED else EVENT_CHANGED
    }
}

/**
 * Writes messages to `email_outbox`, from where [MailWorker] sends them. Without email ([sendsEmail] false) only push is
 * sent: messages are queued without their text.
 */
internal class Outbox(private val sendsEmail: Boolean) {
    /**
     * Queues one message for each of [people], rendered in their language with the club's name. A message [about] a member
     * says whom it is for in everyone else's copy: a guardian reads which child is meant.
     */
    fun queue(db: DSLContext, kind: MessageKind, people: List<Recipient>, about: UUID? = null, render: (Texts, String) -> Message) {
        if (people.isEmpty()) return
        val club = db.fetchValue("SELECT name FROM clubs LIMIT 1")?.toString() ?: "OpenClub"
        val aboutName by lazy { db.fetchValue("SELECT first_name FROM members WHERE id = ?", about)?.toString().orEmpty() }
        val rows = people.map { person ->
            val text = Texts.of(person.language)
            val message = render(text, club)
            val body = if (about != null && about != person.memberId) "${text.forPerson}: $aboutName\n${message.body}" else message.body
            Triple(person.memberId, message.subject.take(300), body.take(20000))
        }
        db.executeNamed(
            """INSERT INTO email_outbox (id, member_id, kind, subject, body)
               SELECT gen_random_uuid(), u.member_id::uuid, :kind, u.subject, CASE WHEN m.email IS NULL OR :pushOnly::boolean THEN '' ELSE u.body END
               FROM unnest(:members::text[], :subjects::text[], :bodies::text[]) AS u(member_id, subject, body)
               -- Push-only recipients, and everyone when the club sends no email, get no stored text: devices show the subject only.
               JOIN members m ON m.id = u.member_id::uuid""",
            "kind" to kind.name, "pushOnly" to !sendsEmail, "members" to rows.map { it.first.toString() }.toTypedArray(),
            "subjects" to rows.map { it.second }.toTypedArray(), "bodies" to rows.map { it.third }.toTypedArray())
    }
}
