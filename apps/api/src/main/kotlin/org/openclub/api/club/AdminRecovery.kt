package org.openclub.api.club

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.AdvisoryLocks
import org.openclub.api.database.AuditEvents
import org.openclub.api.database.executeNamed
import java.util.UUID

/**
 * Offline operator-only re-binding of the sole administrator member after
 * loss of its login. No HTTP path, member creation or role promotion.
 */
internal class AdminRecovery(private val database: DSLContext) {
    data class Input(
        val clubId: UUID,
        val adminMemberId: UUID,
        val oldAccountId: UUID,
        val replacementAccountId: UUID,
    )

    fun rebind(input: Input) {
        require(input.oldAccountId != input.replacementAccountId) {
            "Replacement must be a different account"
        }
        database.transaction { configuration ->
            val db = DSL.using(configuration)
            // Recoveries also serialize with protected role and grant changes,
            // so the sole-admin precondition cannot change mid-transaction.
            // Always acquire bootstrap before permission mutation to avoid lock inversion.
            db.fetchValue(AdvisoryLocks.BOOTSTRAP)
            db.fetchValue(AdvisoryLocks.PERMISSION_MUTATION)
            check(db.fetchOne("SELECT 1 FROM clubs WHERE id = ?", input.clubId) != null) {
                "Installation club does not match"
            }
            check(db.fetchOne(
                """SELECT 1 FROM members
                   WHERE id = ? AND account_id = ? AND role = 'ADMIN' FOR UPDATE""",
                input.adminMemberId, input.oldAccountId,
            ) != null) { "Administrator member and previous account do not match" }
            // Recovery must not be usable as an alternative to normal admin management.
            check(db.fetchOne("SELECT COUNT(*) AS total FROM members WHERE role = 'ADMIN'")
                ?.get("total", Int::class.java) == 1) {
                "Recovery is limited to installations with exactly one administrator"
            }
            // Keep at least one verified identity binding stable until recovery commits.
            check(db.fetchOne(
                "SELECT 1 FROM account_identities WHERE account_id = ? LIMIT 1 FOR SHARE",
                input.replacementAccountId,
            ) != null) { "Replacement account must have a verified OIDC identity" }
            // Serialize concurrent session INSERTs through their FK's account-row
            // lock, so a pre-recovery login cannot escape session revocation.
            check(db.fetchOne(
                "SELECT 1 FROM accounts WHERE id = ? FOR UPDATE",
                input.replacementAccountId,
            ) != null) { "Replacement account does not exist" }
            check(db.fetchOne(
                "SELECT 1 FROM members WHERE account_id = ? LIMIT 1",
                input.replacementAccountId,
            ) == null) { "Replacement account is already linked to a member" }
            check(db.executeNamed(
                """UPDATE members SET account_id = :newAccount
                   WHERE id = :admin AND account_id = :oldAccount AND role = 'ADMIN'""",
                "newAccount" to input.replacementAccountId, "admin" to input.adminMemberId, "oldAccount" to input.oldAccountId,
            ) == 1) { "Administrator link changed during recovery" }
            // Operator command: no browser-session actor.
            AuditEvents.record(db, AuditEvents.Type.ADMIN_RECOVERED, null, input.adminMemberId)
            // Revoke existing sessions on both accounts. A replacement account may
            // already be signed in as an unlinked user and must reauthenticate
            // after receiving administrator privileges.
            db.execute("DELETE FROM auth_sessions WHERE account_id IN (?, ?)",
                input.oldAccountId, input.replacementAccountId)
        }
    }
}
