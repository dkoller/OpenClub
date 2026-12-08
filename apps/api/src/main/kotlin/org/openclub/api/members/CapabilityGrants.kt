package org.openclub.api.members

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.AdvisoryLocks
import org.openclub.api.database.AuditEvents
import java.util.UUID

/**
 * Internal-only grant mutation boundary, called with a verified session account.
 * Serializes every grant mutation across processes to prevent competing requests
 * from removing the last eligible permission manager.
 */
internal class CapabilityGrants(private val database: DSLContext) {
    enum class Scope { CLUB, TEAM }
    enum class Change { GRANTED, REVOKED, UNCHANGED, DENIED }

    /** One grant: a club-wide one has no [teamId]. */
    data class Grant(val capability: String, val teamId: UUID?)

    sealed interface Read {
        data object Denied : Read
        data object Invalid : Read
        data class Items(val grants: List<Grant>) : Read
    }

    /** One row of the overview: a member with one grant ([teamId] and [teamName] only for a team grant). */
    data class OverviewRow(
        val memberId: UUID, val firstName: String, val lastName: String, val capability: String, val teamId: UUID?, val teamName: String?,
    )

    /**
     * The grants of [memberId]: club-wide ones first, then team ones. Authorization is decided before the input is
     * checked, so a caller without MANAGE_PERMISSIONS learns nothing about expected input ([Read.Denied] before
     * [Read.Invalid]); an unknown member has no grants.
     */
    fun read(actorAccountId: UUID, memberId: UUID?): Read = when {
        !ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS) -> Read.Denied
        memberId == null -> Read.Invalid
        database.fetchOne("SELECT 1 FROM members WHERE id = ?", memberId) == null -> Read.Items(emptyList())
        else -> {
            val club = database.fetch(
                "SELECT capability FROM club_capability_grants WHERE member_id = ? ORDER BY capability", memberId,
            ).map { Grant(requireNotNull(it.get(0, String::class.java)), null) }
            val teams = database.fetch(
                """SELECT capability, team_id FROM team_capability_grants
                   WHERE member_id = ? ORDER BY capability, team_id""", memberId,
            ).map { Grant(requireNotNull(it.get(0, String::class.java)), requireNotNull(it.get(1, UUID::class.java))) }
            Read.Items(club + teams)
        }
    }

    /** Every grant of every active member, by member; null when the actor does not hold MANAGE_PERMISSIONS. */
    fun overview(actorAccountId: UUID): List<OverviewRow>? {
        if (!ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS)) return null
        return database.fetch(
            """SELECT m.id, m.first_name, m.last_name, g.capability, g.team_id, t.name
               FROM (SELECT member_id, capability, NULL::uuid AS team_id FROM club_capability_grants
                     UNION ALL
                     SELECT member_id, capability, team_id FROM team_capability_grants) g
               JOIN members m ON m.id = g.member_id AND m.archived_at IS NULL
               LEFT JOIN teams t ON t.id = g.team_id
               ORDER BY m.last_name, m.first_name, m.id, g.team_id NULLS FIRST, t.name, g.capability""",
        ).map { row -> OverviewRow(
            requireNotNull(row.get(0, UUID::class.java)), requireNotNull(row.get(1, String::class.java)),
            requireNotNull(row.get(2, String::class.java)), requireNotNull(row.get(3, String::class.java)),
            row.get(4, UUID::class.java), row.get(5, String::class.java),
        ) }
    }

    fun grant(actorAccountId: UUID, memberId: UUID, capability: ClubCapabilityAccess.Capability,
              scope: Scope, teamId: UUID? = null): Change =
        mutate(actorAccountId, memberId, capability, scope, teamId, granting = true)

    fun revoke(actorAccountId: UUID, memberId: UUID, capability: ClubCapabilityAccess.Capability,
               scope: Scope, teamId: UUID? = null): Change =
        mutate(actorAccountId, memberId, capability, scope, teamId, granting = false)

    private fun mutate(
        actorAccountId: UUID,
        memberId: UUID,
        capability: ClubCapabilityAccess.Capability,
        scope: Scope,
        teamId: UUID?,
        granting: Boolean,
    ): Change {
        require((scope == Scope.TEAM) == (teamId != null)) { "Team ID must match scope" }
        require(scope != Scope.TEAM ||
            capability == ClubCapabilityAccess.Capability.VIEW_TEAMS ||
            capability == ClubCapabilityAccess.Capability.MANAGE_TEAMS) {
            "Capability cannot be delegated to a team"
        }
        return database.transactionResult { transaction ->
            val db = DSL.using(transaction)
            // Fixed installation-wide lock; both grants and revokes use the same order.
            db.fetchValue(AdvisoryLocks.PERMISSION_MUTATION)
            val actor = db.fetchOne(
                """SELECT actor.id FROM members actor
                   JOIN club_capability_grants g ON g.member_id = actor.id
                   WHERE actor.account_id = ? AND ${ActorSql.activeVerified("actor")} AND actor.role = 'ADMIN'
                     AND g.capability = 'MANAGE_PERMISSIONS'""",
                actorAccountId,
            )?.get("id", UUID::class.java) ?: return@transactionResult Change.DENIED
            if (actor == memberId) return@transactionResult Change.DENIED

            val recipient = db.fetchOne(
                """SELECT m.role, m.archived_at, EXISTS (
                       SELECT 1 FROM account_identities ai WHERE ai.account_id = m.account_id
                   ) AS verified FROM members m WHERE m.id = ?""", memberId,
            )
                ?: return@transactionResult Change.DENIED
            if (recipient.get("archived_at") != null) return@transactionResult Change.DENIED
            if (granting && capability == ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS &&
                (recipient.get("role", String::class.java) != "ADMIN" ||
                    recipient.get("verified", Boolean::class.java) != true)
            ) return@transactionResult Change.DENIED
            if (scope == Scope.TEAM &&
                db.fetchOne("SELECT 1 FROM teams WHERE id = ?", teamId) == null
            ) return@transactionResult Change.DENIED

            if (!granting && scope == Scope.CLUB &&
                capability == ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS &&
                recipient.get("role", String::class.java) == "ADMIN" &&
                recipient.get("verified", Boolean::class.java) == true &&
                db.fetchOne("""SELECT 1 FROM club_capability_grants
                    WHERE member_id = ? AND capability = 'MANAGE_PERMISSIONS'""", memberId) != null
            ) {
                val managers = db.fetchValue(
                    """SELECT COUNT(*) FROM members m
                       JOIN club_capability_grants g ON g.member_id = m.id
                       WHERE m.role = 'ADMIN' AND ${ActorSql.activeVerified("m")}
                         AND g.capability = 'MANAGE_PERMISSIONS'""",
                )?.toString()?.toLongOrNull() ?: error("Cannot count permission managers")
                if (managers <= 1) return@transactionResult Change.DENIED
            }

            val changed = if (scope == Scope.CLUB) {
                if (granting) db.execute(
                    """INSERT INTO club_capability_grants (member_id, capability)
                       VALUES (?, ?) ON CONFLICT DO NOTHING""", memberId, capability.name,
                ) else db.execute(
                    "DELETE FROM club_capability_grants WHERE member_id = ? AND capability = ?",
                    memberId, capability.name,
                )
            } else {
                if (granting) db.execute(
                    """INSERT INTO team_capability_grants (team_id, member_id, capability)
                       VALUES (?, ?, ?) ON CONFLICT DO NOTHING""",
                    teamId, memberId, capability.name,
                ) else db.execute(
                    """DELETE FROM team_capability_grants
                       WHERE team_id = ? AND member_id = ? AND capability = ?""",
                    teamId, memberId, capability.name,
                )
            }
            if (changed > 0) {
                AuditEvents.record(
                    db, if (granting) AuditEvents.Type.GRANT_ADDED else AuditEvents.Type.GRANT_REVOKED,
                    actorAccountId, memberId, capability = capability.name, scope = scope.name, teamId = teamId,
                )
            }
            when {
                changed == 0 -> Change.UNCHANGED
                granting -> Change.GRANTED
                else -> Change.REVOKED
            }
        }
    }
}
