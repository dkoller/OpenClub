package org.openclub.api.members

import org.jooq.DSLContext
import java.util.UUID

/**
 * Installation-local, live database permission check. Use only an account ID from a verified session; never trust a
 * caller-supplied actor or capability. Team-scoped checks allow only VIEW_TEAMS and MANAGE_TEAMS. Who may grant rights
 * and who may read which member fields is decided elsewhere ([CapabilityGrants], [MemberDetailsRead]).
 */
internal class ClubCapabilityAccess(private val database: DSLContext) {
    enum class Capability { VIEW_MEMBER_DIRECTORY, EDIT_MEMBERS, MANAGE_PERMISSIONS, VIEW_TEAMS, MANAGE_TEAMS, MANAGE_FEES, POST_ANNOUNCEMENTS, MANAGE_VENUES }

    fun has(accountId: UUID, capability: Capability): Boolean =
        database.fetchOne(
            """SELECT 1 FROM club_capability_grants g
               JOIN members actor ON actor.id = g.member_id
               JOIN clubs club ON TRUE
               WHERE actor.account_id = ? AND ${ActorSql.activeVerified("actor")} AND g.capability = ?
                 AND (? <> 'MANAGE_PERMISSIONS' OR actor.role = 'ADMIN')
               LIMIT 1""",
            accountId, capability.name, capability.name,
        ) != null

    /** MANAGE_TEAMS held club-wide or on at least one team: the precondition for reading team members' contacts. */
    fun holdsAnyTeamManagement(accountId: UUID): Boolean =
        database.fetchOne("SELECT 1 WHERE ${ActorSql.holdsTeamCapability(null, Capability.MANAGE_TEAMS)}", accountId) != null

    /** Team grants never authorize club-level administration or member editing. */
    fun hasForTeam(accountId: UUID, teamId: UUID, capability: Capability): Boolean {
        require(capability == Capability.VIEW_TEAMS || capability == Capability.MANAGE_TEAMS) {
            "Only team capabilities can be checked at team scope"
        }
        return database.fetchOne(
            """SELECT 1 FROM teams team
               JOIN members actor ON actor.account_id = ?
               WHERE team.id = ? AND ${ActorSql.activeVerified("actor")}
                 AND (
                   EXISTS (SELECT 1 FROM club_capability_grants g
                           WHERE g.member_id = actor.id AND g.capability IN (?, 'MANAGE_TEAMS'))
                   OR EXISTS (SELECT 1 FROM team_capability_grants g
                              WHERE g.team_id = team.id AND g.member_id = actor.id
                                AND g.capability IN (?, 'MANAGE_TEAMS'))
               ) LIMIT 1""",
            accountId, teamId, capability.name, capability.name,
        ) != null
    }
}
