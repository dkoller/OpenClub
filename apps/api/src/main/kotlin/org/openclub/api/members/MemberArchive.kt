package org.openclub.api.members

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.AdvisoryLocks
import org.openclub.api.database.AuditEvents
import java.util.UUID

/**
 * Archiving is reversible: it hides a member from active workflows without deleting personal data. The sign-in of a
 * member who has one ends in the same transaction (sessions, push devices, the account link, `ACCOUNT_UNLINKED`), so an
 * editor needs no permission manager to unlink them first. Administrators and the editor themself are never archived
 * here.
 */
internal class MemberArchive(private val database: DSLContext) {
    enum class Result { ARCHIVED, NOT_FOUND, CONFLICT, DENIED }

    /**
     * [archive] with the answers a route needs: [Result.DENIED] without EDIT_MEMBERS, [Result.NOT_FOUND] for an unknown
     * or already archived member, [Result.CONFLICT] when it is refused (an administrator or the editor themself).
     */
    fun archiveActive(actorAccountId: UUID, targetMemberId: UUID): Result = when {
        !ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.EDIT_MEMBERS) -> Result.DENIED
        database.fetchOne("SELECT 1 FROM members WHERE id = ? AND archived_at IS NULL", targetMemberId) == null -> Result.NOT_FOUND
        archive(actorAccountId, targetMemberId) -> Result.ARCHIVED
        else -> Result.CONFLICT
    }

    fun archive(actorAccountId: UUID, targetMemberId: UUID): Boolean =
        database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            // Archiving revokes grants; coordinate with other privilege mutations.
            db.fetchValue(AdvisoryLocks.PERMISSION_MUTATION)
            // Lock the actor and their grant first, including against direct
            // SQL revocation, so denied requests never delete dependencies.
            val authorized = db.fetchOne(
                """SELECT 1 FROM members actor
                   JOIN club_capability_grants g ON g.member_id = actor.id
                   WHERE actor.account_id = ? AND ${ActorSql.activeVerified("actor")}
                     AND g.capability = 'EDIT_MEMBERS'
                   FOR SHARE OF actor, g""",
                actorAccountId,
            ) != null
            if (!authorized) return@transactionResult false

            // Lock the member row before cleaning up dependencies. Grant and
            // assignment inserts take a sharing lock on this same row.
            val target = db.fetchOne(
                """SELECT account_id FROM members WHERE id = ? AND role = 'MEMBER'
                   AND archived_at IS NULL FOR UPDATE""",
                targetMemberId,
            ) ?: return@transactionResult false
            val account = target.get("account_id", UUID::class.java)
            if (account == actorAccountId) return@transactionResult false
            if (account != null) {
                // The sign-in ends with the membership: no session, no device, no link.
                db.execute("DELETE FROM auth_sessions WHERE account_id = ?", account)
                db.execute("DELETE FROM push_subscriptions WHERE member_id = ?", targetMemberId)
                check(db.execute("UPDATE members SET account_id = NULL WHERE id = ? AND account_id = ?", targetMemberId, account) == 1) {
                    "Member changed while archival locks were held"
                }
                AuditEvents.record(db, AuditEvents.Type.ACCOUNT_UNLINKED, actorAccountId, targetMemberId)
            }
            db.execute(
                "UPDATE member_invitations SET revoked_at = now() WHERE member_id = ? AND used_at IS NULL AND revoked_at IS NULL",
                targetMemberId)

            // The actor and target locks hold the authorization boundary
            // stable until the transaction commits.
            db.execute("DELETE FROM team_capability_grants WHERE member_id = ?", targetMemberId)
            db.execute("DELETE FROM club_capability_grants WHERE member_id = ?", targetMemberId)
            db.execute("DELETE FROM member_team_assignments WHERE member_id = ?", targetMemberId)
            check(db.execute(
                """UPDATE members SET archived_at = CURRENT_TIMESTAMP
                   WHERE id = ? AND role = 'MEMBER' AND account_id IS NULL
                     AND archived_at IS NULL""",
                targetMemberId,
            ) == 1) { "Member changed while archival locks were held" }
            AuditEvents.record(db, AuditEvents.Type.MEMBER_ARCHIVED, actorAccountId, targetMemberId)
            true
        }
}
