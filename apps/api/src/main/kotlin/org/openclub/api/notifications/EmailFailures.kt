package org.openclub.api.notifications

import org.jooq.DSLContext
import org.openclub.api.members.ActorSql
import org.openclub.api.members.ClubCapabilityAccess
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Undelivered emails (OpenAPI 1.43.0, ADR-0008 addendum 47): messages the mail worker gave up on in the last 30 days
 * and nobody dismissed, for `EDIT_MEMBERS` holders, so the address can be fixed. Only the member's name, the subject
 * and the time: the text is cleared when a message is given up.
 */
internal class EmailFailures(private val database: DSLContext) {
    data class Failure(
        val id: UUID, val memberId: UUID, val firstName: String, val lastName: String, val subject: String, val failedAt: OffsetDateTime,
    )

    /** Newest first, at most 200; null when the actor does not hold `EDIT_MEMBERS`. */
    fun list(actor: UUID): List<Failure>? {
        if (!ClubCapabilityAccess(database).has(actor, Capability.EDIT_MEMBERS)) return null
        return database.fetch(
            """SELECT o.id, m.id AS member_id, m.first_name, m.last_name, o.subject, o.failed_at
               FROM email_outbox o JOIN members m ON m.id = o.member_id
               WHERE o.failed_at > now() - INTERVAL '30 days' AND o.failure_dismissed_at IS NULL
               ORDER BY o.failed_at DESC, o.id
               LIMIT 200""",
        ).map {
            Failure(it.get("id", UUID::class.java), it.get("member_id", UUID::class.java),
                it.get("first_name", String::class.java), it.get("last_name", String::class.java),
                it.get("subject", String::class.java), it.get("failed_at", OffsetDateTime::class.java))
        }
    }

    /** Dismisses one failure; the right is checked in the same statement. False for an unknown or already dismissed one. */
    fun dismiss(actor: UUID, id: UUID): Boolean = database.execute(
        """UPDATE email_outbox SET failure_dismissed_at = now()
           WHERE id = ? AND failed_at IS NOT NULL AND failure_dismissed_at IS NULL
             AND ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS)}""",
        id, actor) == 1
}
