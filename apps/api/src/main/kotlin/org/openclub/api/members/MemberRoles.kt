package org.openclub.api.members

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.AdvisoryLocks
import org.openclub.api.database.AuditEvents
import java.util.UUID

/**
 * Serialized role changes shared by the verified, CSRF-protected synthetic-M1
 * HTTP route and internal callers. Production privacy/contract approval is separate.
 */
internal class MemberRoles(private val database: DSLContext) {
    enum class Role { ADMIN, MEMBER }
    enum class Change { UPDATED, UNCHANGED, DENIED }

    data class Holder(val memberId: UUID, val firstName: String, val lastName: String, val role: String)

    sealed interface Read {
        data object Denied : Read
        data object Invalid : Read
        data class Found(val role: String) : Read
    }

    /** Everyone with a role above member, by name; null when the actor does not hold MANAGE_PERMISSIONS. */
    fun holders(actorAccountId: UUID): List<Holder>? {
        if (!ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS)) return null
        return database.fetch(
            """SELECT id, first_name, last_name, role FROM members
               WHERE archived_at IS NULL AND role <> 'MEMBER' ORDER BY last_name, first_name, id""",
        ).map { Holder(it.get(0, UUID::class.java), it.get(1, String::class.java), it.get(2, String::class.java), it.get(3, String::class.java)) }
    }

    /**
     * The role of an active member. Authorization is decided before the input is checked ([Read.Denied] before
     * [Read.Invalid]); an unknown or archived member is [Read.Denied] too, so nothing is revealed about them.
     */
    fun read(actorAccountId: UUID, memberId: UUID?): Read = when {
        !ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS) -> Read.Denied
        memberId == null -> Read.Invalid
        else -> database.fetchOne("SELECT role FROM members WHERE id = ? AND archived_at IS NULL", memberId)
            ?.get("role", String::class.java)?.let { Read.Found(it) } ?: Read.Denied
    }

    /** True when the actor holds MANAGE_PERMISSIONS: the advisory up-front check of [change], which repeats it atomically. */
    fun mayChange(actorAccountId: UUID): Boolean =
        ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS)

    fun change(actorAccountId: UUID, targetMemberId: UUID, role: Role): Change =
        database.transactionResult { transaction ->
            val db = DSL.using(transaction)
            // Shared with CapabilityGrants: grant and role mutations cannot
            // race one another into removing the final permission manager.
            db.fetchValue(AdvisoryLocks.PERMISSION_MUTATION)
            val actor = db.fetchOne(
                """SELECT m.id FROM members m
                   JOIN club_capability_grants g ON g.member_id = m.id
                   WHERE m.account_id = ? AND m.role = 'ADMIN' AND ${ActorSql.activeVerified("m")}
                     AND g.capability = 'MANAGE_PERMISSIONS'""",
                actorAccountId,
            )?.get("id", UUID::class.java) ?: return@transactionResult Change.DENIED
            // Even a permission manager cannot demote or promote themself.
            if (actor == targetMemberId) return@transactionResult Change.DENIED

            val existing = db.fetchOne("SELECT role FROM members WHERE id = ? AND archived_at IS NULL", targetMemberId)
                ?.get("role", String::class.java) ?: return@transactionResult Change.DENIED
            if (existing == role.name) return@transactionResult Change.UNCHANGED

            if (existing == Role.ADMIN.name) {
                val admins = db.fetchValue(
                    "SELECT COUNT(*) FROM members WHERE role = 'ADMIN' AND archived_at IS NULL",
                )?.toString()?.toLongOrNull() ?: error("Cannot count administrators")
                val managers = db.fetchValue(
                    """SELECT COUNT(*) FROM members m
                       JOIN club_capability_grants g ON g.member_id = m.id
                       WHERE m.role = 'ADMIN' AND ${ActorSql.activeVerified("m")}
                         AND g.capability = 'MANAGE_PERMISSIONS'""",
                )?.toString()?.toLongOrNull() ?: error("Cannot count permission managers")
                val targetManagesPermissions = db.fetchOne(
                    """SELECT 1 FROM club_capability_grants g
                       JOIN members m ON m.id = g.member_id
                       WHERE g.member_id = ? AND ${ActorSql.activeVerified("m")}
                         AND g.capability = 'MANAGE_PERMISSIONS'""",
                    targetMemberId,
                ) != null
                if (admins <= 1 || (targetManagesPermissions && managers <= 1)) {
                    return@transactionResult Change.DENIED
                }
            }
            if (db.execute(
                "UPDATE members SET role = ? WHERE id = ? AND archived_at IS NULL",
                role.name, targetMemberId,
            ) != 1) return@transactionResult Change.DENIED
            // No dormant permission-manager grant may reactivate on later promotion.
            db.execute(
                """DELETE FROM club_capability_grants
                   WHERE member_id = ? AND capability = 'MANAGE_PERMISSIONS'""",
                targetMemberId,
            )
            // The cleanup of the target's permission-manager grant is implied by this event.
            AuditEvents.record(db, AuditEvents.Type.ROLE_CHANGED, actorAccountId, targetMemberId, newRole = role.name)
            Change.UPDATED
        }
}
