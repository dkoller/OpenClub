package org.openclub.api.notifications

import org.jooq.DSLContext
import org.jooq.Record
import org.openclub.api.members.ActorSql
import org.openclub.api.members.AgeSql
import java.util.UUID

/** One person who gets a message, and the language they read it in. */
internal data class Recipient(val memberId: UUID, val language: String)

/**
 * Who receives a message of one [MessageKind]: the people it is for and the guardians of current minors among them, but
 * only active members with a current verified sign-in and an email address or a push device, who have not turned that
 * kind off (no settings row means on). Always ordered by member ID.
 */
internal object Recipients {
    /** The team's members. */
    fun team(db: DSLContext, teamId: UUID, kind: MessageKind): List<Recipient> =
        db.fetch(among("SELECT a.member_id AS id FROM member_team_assignments a WHERE a.team_id = ?", kind), teamId).map(::recipient)

    /** Everyone in the club. */
    fun club(db: DSLContext, kind: MessageKind): List<Recipient> =
        db.fetch(among("SELECT m.id FROM members m", kind)).map(::recipient)

    /** One member; their guardians too when they are a current minor. */
    fun member(db: DSLContext, memberId: UUID, kind: MessageKind): List<Recipient> =
        db.fetch(among("SELECT m.id FROM members m WHERE m.id = ?", kind), memberId).map(::recipient)

    /** These members. */
    fun members(db: DSLContext, memberIds: List<UUID>, kind: MessageKind): List<Recipient> =
        db.fetch(among("SELECT m.id FROM members m WHERE m.id = ANY(?::uuid[])", kind), memberIds.toTypedArray()).map(::recipient)

    /** [people] is a SELECT of `id`. Binds only what [people] binds. */
    private fun among(people: String, kind: MessageKind) =
        """WITH people AS ($people),
                targets AS (
                  SELECT id FROM people
                  UNION
                  SELECT gs.guardian_member_id FROM member_guardianships gs
                  JOIN people p ON p.id = gs.minor_member_id
                  JOIN members minor ON minor.id = gs.minor_member_id
                  JOIN members guardian ON guardian.id = gs.guardian_member_id
                  JOIN clubs c ON TRUE
                  WHERE minor.archived_at IS NULL AND ${AgeSql.minor("minor")} AND ${AgeSql.adult("guardian")})
           SELECT m.id, COALESCE(s.language, 'de') AS language
           FROM targets t JOIN members m ON m.id = t.id
           LEFT JOIN notification_settings s ON s.member_id = m.id
           WHERE (m.email IS NOT NULL OR EXISTS (SELECT 1 FROM push_subscriptions ps WHERE ps.member_id = m.id))
             AND ${ActorSql.activeVerified("m")} AND COALESCE(s.${kind.column}, TRUE)
           ORDER BY m.id"""

    private fun recipient(row: Record) = Recipient(row.get("id", UUID::class.java), row.get("language", String::class.java))
}
