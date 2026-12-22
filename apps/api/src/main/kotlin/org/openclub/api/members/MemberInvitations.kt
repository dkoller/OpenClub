package org.openclub.api.members

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.AuditEvents
import org.openclub.api.database.executeNamed
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Invitations so that an administrator-managed adult member can sign in themselves (invitation design,
 * owner-approved 2026-11-18). Linking needs **two proofs**: the invitation secret and a verified OIDC session
 * account. The secret is 256 random bits; only its SHA-256 hash is stored. Linking grants nothing: the member
 * keeps role MEMBER and no capability. Email and name are never inputs.
 *
 * Lock order is always account, then invitation, then member, so concurrent calls cannot deadlock; [revoke]
 * deliberately never locks the member row.
 */
internal class MemberInvitations(
    private val database: DSLContext,
    private val random: SecureRandom = SecureRandom(),
) {
    sealed interface CreateResult {
        data class Created(val secret: String, val expiresAt: Instant, val emailed: Boolean) : CreateResult
        data object Denied : CreateResult
        data object NotFound : CreateResult

        /** Open invitation, already linked, administrator, minor or archived. */
        data object Conflict : CreateResult

        /** A ticked child is not an active minor, is the member, or has two guardians already (1.45.0). */
        data object GuardianConflict : CreateResult

        /** Sending by email was asked for, but the member has no address. */
        data object NoEmail : CreateResult

        /** Sending by email was asked for, but the club sends no email. */
        data object EmailOff : CreateResult
    }

    /** 1.45.0: send the link by email, and the children the invited adult becomes guardian of on acceptance. */
    data class Options(val sendEmail: Boolean = false, val guardianOf: List<UUID> = emptyList())

    /** What `POST /v1/invitations/bulk` did (1.45.0); null result means no EDIT_MEMBERS. */
    data class Bulk(val sent: Int, val alreadyInvited: Int, val withoutEmail: Int)

    enum class RevokeResult { REVOKED, NOTHING_OPEN, DENIED, NOT_FOUND }

    /** Every failure to accept is the same value, so a caller learns nothing about members or invitations. */
    enum class AcceptResult { ACCEPTED, REFUSED }

    /**
     * Creates the single open invitation for an active, unlinked, adult, ordinary member, under a current
     * verified club-wide EDIT_MEMBERS grant. Minors are not invited: a guardian signs in for a minor (ADR-0008).
     */
    fun create(
        actorAccountId: UUID, memberId: UUID, options: Options = Options(), mail: InvitationMail? = null,
    ): CreateResult = database.transactionResult { configuration ->
        val db = DSL.using(configuration)
        if (!holdsEditMembers(db, actorAccountId)) return@transactionResult CreateResult.Denied
        if (options.sendEmail && mail == null) return@transactionResult CreateResult.EmailOff
        val member = db.fetchOne(
            """SELECT m.role, m.account_id IS NOT NULL AS linked,
                      m.date_of_birth <= (CURRENT_DATE - make_interval(years => c.adult_age_years))::date AS adult
               FROM members m CROSS JOIN clubs c WHERE m.id = ? AND m.archived_at IS NULL FOR UPDATE OF m""",
            memberId,
        ) ?: return@transactionResult CreateResult.NotFound
        if (member.get("linked", Boolean::class.java) || member.get("role", String::class.java) != "MEMBER" ||
            !member.get("adult", Boolean::class.java)) return@transactionResult CreateResult.Conflict

        // An expired, never-used invitation is dead; retire it so it cannot block a new one.
        db.execute(
            """UPDATE member_invitations SET revoked_at = now()
               WHERE member_id = ? AND used_at IS NULL AND revoked_at IS NULL AND expires_at <= now()""", memberId)
        if (db.fetchOne(
                "SELECT 1 FROM member_invitations WHERE member_id = ? AND used_at IS NULL AND revoked_at IS NULL", memberId,
            ) != null) return@transactionResult CreateResult.Conflict
        val minors = options.guardianOf.distinct().sorted()
        if (minors.size > MAX_MINORS || memberId in minors || !minors.all { guardianSlotFree(db, it) }) {
            return@transactionResult CreateResult.GuardianConflict
        }
        if (options.sendEmail && db.fetchValue("SELECT email FROM members WHERE id = ?", memberId) == null) {
            return@transactionResult CreateResult.NoEmail
        }
        val (invitationId, secret, expiresAt) = insert(db, actorAccountId, memberId)
        minors.forEach {
            db.execute("""INSERT INTO member_invitation_minors (invitation_id, minor_member_id, attested_by_account_id)
                          VALUES (?, ?, ?)""", invitationId, it, actorAccountId)
        }
        val emailed = options.sendEmail && requireNotNull(mail).queue(db, memberId, secret, minors)
        CreateResult.Created(secret, expiresAt, emailed)
    }

    /**
     * Invites by email every active, unlinked, adult, ordinary member with an address and no open invitation (1.45.0,
     * decision 90), at most [BULK_LIMIT] per call, under a current verified club-wide EDIT_MEMBERS grant. Null without
     * it; the caller checks that the club sends email.
     */
    fun inviteAll(actorAccountId: UUID, mail: InvitationMail): Bulk? = database.transactionResult { configuration ->
        val db = DSL.using(configuration)
        if (!holdsEditMembers(db, actorAccountId)) return@transactionResult null
        db.execute(
            """UPDATE member_invitations SET revoked_at = now()
               WHERE used_at IS NULL AND revoked_at IS NULL AND expires_at <= now()""")
        val candidates = db.fetch(
            """SELECT m.id, m.email IS NOT NULL AS has_email,
                      EXISTS (SELECT 1 FROM member_invitations i WHERE i.member_id = m.id
                              AND i.used_at IS NULL AND i.revoked_at IS NULL) AS invited
               FROM members m CROSS JOIN clubs c
               WHERE m.archived_at IS NULL AND m.account_id IS NULL AND m.role = 'MEMBER' AND ${AgeSql.adult("m")}
               ORDER BY invited, m.last_name, m.first_name, m.id
               LIMIT $BULK_LIMIT FOR UPDATE OF m""")
        var sent = 0; var already = 0; var withoutEmail = 0
        candidates.forEach { row ->
            val id = row.get("id", UUID::class.java)
            when {
                row.get("invited", Boolean::class.java) -> already++
                !row.get("has_email", Boolean::class.java) -> withoutEmail++
                else -> { mail.queue(db, id, insert(db, actorAccountId, id).second); sent++ }
            }
        }
        Bulk(sent, already, withoutEmail)
    }

    /** A new invitation row and its audit event: id, the one-time secret, the expiry. */
    private fun insert(db: DSLContext, actorAccountId: UUID, memberId: UUID): Triple<UUID, String, Instant> {
        val id = UUID.randomUUID()
        val secret = ByteArray(32).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        val expiresAt = Instant.now().plusSeconds(LIFETIME_DAYS * 86_400)
        db.executeNamed(
            """INSERT INTO member_invitations (id, member_id, secret_hash, created_by_account_id, expires_at)
               VALUES (:id, :member, :secretHash, :actor, :expiresAt::timestamptz)""",
            "id" to id, "member" to memberId, "secretHash" to digest(secret), "actor" to actorAccountId,
            "expiresAt" to expiresAt.toString())
        AuditEvents.record(db, AuditEvents.Type.INVITATION_CREATED, actorAccountId, memberId)
        return Triple(id, secret, expiresAt)
    }

    /** An active minor with fewer than two guardians, locked so the count holds until commit. */
    private fun guardianSlotFree(db: DSLContext, minorId: UUID): Boolean =
        db.fetchOne(
            "SELECT 1 FROM members m CROSS JOIN clubs c WHERE m.id = ? AND m.archived_at IS NULL AND ${AgeSql.minor("m")} FOR UPDATE OF m",
            minorId) != null &&
            (db.fetchValue("SELECT count(*) FROM member_guardianships WHERE minor_member_id = ?", minorId) as Number).toInt() < 2

    /** Revokes the member's open invitation. Idempotent as to the outcome: nothing is open afterwards. */
    fun revoke(actorAccountId: UUID, memberId: UUID): RevokeResult = database.transactionResult { configuration ->
        val db = DSL.using(configuration)
        if (!holdsEditMembers(db, actorAccountId)) return@transactionResult RevokeResult.DENIED
        if (db.fetchOne("SELECT 1 FROM members WHERE id = ?", memberId) == null) return@transactionResult RevokeResult.NOT_FOUND
        val revoked = db.execute(
            """UPDATE member_invitations SET revoked_at = now()
               WHERE member_id = ? AND used_at IS NULL AND revoked_at IS NULL AND expires_at > now()""", memberId)
        if (revoked == 0) return@transactionResult RevokeResult.NOTHING_OPEN
        // A revoked invitation's email that is still waiting is not sent (independent review 2026-12-04).
        db.execute("DELETE FROM email_outbox WHERE member_id = ? AND kind = 'INVITATION' AND sent_at IS NULL", memberId)
        AuditEvents.record(db, AuditEvents.Type.INVITATION_REVOKED, actorAccountId, memberId)
        RevokeResult.REVOKED
    }

    /**
     * Links the caller's verified account to the invited member in one transaction. Refused, with no change,
     * unless the secret names an open invitation, the member is still active, unlinked, ordinary and adult, and
     * the account has a verified identity and no member yet. Racing accepts of one secret have exactly one winner.
     */
    fun accept(accountId: UUID, secret: String): AcceptResult {
        if (!validSecret(secret)) return AcceptResult.REFUSED
        return database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            db.fetchOne(
                """SELECT 1 FROM accounts a
                   WHERE a.id = ? AND EXISTS (SELECT 1 FROM account_identities i WHERE i.account_id = a.id)
                     AND NOT EXISTS (SELECT 1 FROM members m WHERE m.account_id = a.id)
                   FOR UPDATE OF a""", accountId,
            ) ?: return@transactionResult AcceptResult.REFUSED
            val invitation = db.fetchOne(
                """SELECT id, member_id, created_by_account_id FROM member_invitations
                   WHERE secret_hash = ? AND used_at IS NULL AND revoked_at IS NULL AND expires_at > now() FOR UPDATE""",
                digest(secret),
            ) ?: return@transactionResult AcceptResult.REFUSED
            val memberId = invitation.get("member_id", UUID::class.java)
            db.fetchOne(
                """SELECT 1 FROM members m CROSS JOIN clubs c
                   WHERE m.id = ? AND m.archived_at IS NULL AND m.account_id IS NULL AND m.role = 'MEMBER'
                     AND m.date_of_birth <= (CURRENT_DATE - make_interval(years => c.adult_age_years))::date
                   FOR UPDATE OF m""", memberId,
            ) ?: return@transactionResult AcceptResult.REFUSED
            check(db.execute("UPDATE members SET account_id = ? WHERE id = ? AND account_id IS NULL", accountId, memberId) == 1) {
                "Invited member changed while the accept locks were held"
            }
            db.execute(
                "UPDATE member_invitations SET used_at = now(), accepted_by_account_id = ? WHERE id = ?",
                accountId, invitation.get("id", UUID::class.java))
            AuditEvents.record(db, AuditEvents.Type.INVITATION_ACCEPTED, accountId, memberId)
            // 1.45.0: the children an editor named become this member's wards, each while still an active minor with
            // a free place (at most two guardians). Since the security review of 2026-12-03 only while the editor who
            // attested that child still holds EDIT_MEMBERS (locked until the end); that editor is the audit actor.
            db.fetch(
                """SELECT minor_member_id, attested_by_account_id FROM member_invitation_minors
                   WHERE invitation_id = ? ORDER BY minor_member_id""",
                invitation.get("id", UUID::class.java)).forEach { row ->
                val minor = row.get("minor_member_id", UUID::class.java)
                val editor = row.get("attested_by_account_id", UUID::class.java)
                if (editor != null && holdsEditMembers(db, editor) &&
                    guardianSlotFree(db, minor) && db.execute(
                        """INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)
                           ON CONFLICT DO NOTHING""", minor, memberId) == 1) {
                    AuditEvents.record(db, AuditEvents.Type.GUARDIAN_LINKED, editor, minor, relatedMemberId = memberId)
                }
            }
            AcceptResult.ACCEPTED
        }
    }

    private fun holdsEditMembers(db: DSLContext, actorAccountId: UUID): Boolean = db.fetchOne(
        """SELECT 1 FROM members actor
           JOIN club_capability_grants g ON g.member_id = actor.id
           WHERE actor.account_id = ? AND ${ActorSql.activeVerified("actor")} AND g.capability = 'EDIT_MEMBERS'
           FOR SHARE OF actor, g""", actorAccountId) != null

    private fun validSecret(value: String): Boolean =
        value.length in 43..128 && value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_' }

    private fun digest(raw: String): String = MessageDigest.getInstance("SHA-256")
        .digest(raw.toByteArray(StandardCharsets.US_ASCII)).joinToString("") { "%02x".format(it) }

    companion object {
        const val LIFETIME_DAYS = 7L
        const val MAX_MINORS = 4
        const val BULK_LIMIT = 500
    }
}
