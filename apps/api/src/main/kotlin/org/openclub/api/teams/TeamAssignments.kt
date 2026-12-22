package org.openclub.api.teams

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.executeNamed
import org.openclub.api.database.fetchNamed
import org.openclub.api.database.fetchOneNamed
import org.openclub.api.members.ActorSql
import org.openclub.api.members.ClubCapabilityAccess
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.util.UUID

/** Club-wide MANAGE_TEAMS; binds the actor account ID. */
private val MANAGE_TEAMS_GATE = ActorSql.holdsClubCapability(Capability.MANAGE_TEAMS)

/** MANAGE_TEAMS club-wide or on one team; binds `:actor` (account ID) and `:team`. */
private val MANAGE_ONE_TEAM_GATE = ActorSql.holdsTeamCapability(":team", Capability.MANAGE_TEAMS, actor = ":actor")

/**
 * Whom the actor may add to a team they run (OpenAPI 1.47.1, decision 102): with MANAGE_TEAMS or EDIT_MEMBERS club-wide
 * anyone; with MANAGE_TEAMS for teams only a member in no team yet or in a team the actor also runs. Otherwise a coach
 * could add anyone, read their contacts as a team manager and remove them again (independent review 2026-12-04).
 * Binds `:actor` (account ID); [member] is the members row alias.
 */
private fun mayAdd(member: String) = """(
    ${ActorSql.holdsClubCapability(Capability.MANAGE_TEAMS, actor = ":actor")}
    OR ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS, actor = ":actor")}
    OR NOT EXISTS (SELECT 1 FROM member_team_assignments other WHERE other.member_id = $member.id)
    OR EXISTS (SELECT 1 FROM member_team_assignments other WHERE other.member_id = $member.id
               AND ${ActorSql.holdsTeamCapability("other.team_id", Capability.MANAGE_TEAMS, actor = ":actor")})
)"""

/** VIEW_TEAMS or MANAGE_TEAMS club-wide or on the listed `team` row; binds actor account ID. */
private val VIEW_LISTED_TEAM_GATE =
    ActorSql.holdsTeamCapability("team.id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)

/**
 * Internal team operations. actorAccountId must come from a verified session.
 * HTTP routes call this service with a session-derived actor; every query also
 * requires the actor's current verified account identity in the same SQL operation. Team grants allow
 * scoped assignment mutations and visibility; create/rename/delete require a club grant.
 */
internal class TeamAssignments(private val database: DSLContext) {
    data class Team(val id: UUID, val name: String, val memberCount: Int)

    fun create(actorAccountId: UUID, name: String): UUID? {
        val normalized = validName(name)
        val id = UUID.randomUUID()
        return if (database.execute(
            """INSERT INTO teams (id, name)
               SELECT ?, ? WHERE $MANAGE_TEAMS_GATE""",
            id, normalized, actorAccountId,
        ) == 1) id else null
    }

    fun rename(actorAccountId: UUID, teamId: UUID, name: String): Boolean =
        database.execute(
            """UPDATE teams SET name = ?
               WHERE id = ? AND $MANAGE_TEAMS_GATE""",
            validName(name), teamId, actorAccountId,
        ) == 1

    /** Club-wide MANAGE_TEAMS; a cheap check that runs before request input is validated. */
    fun mayManage(actorAccountId: UUID): Boolean = database.fetchOne("SELECT 1 WHERE $MANAGE_TEAMS_GATE", actorAccountId) != null

    /** MANAGE_TEAMS on at least one team (or club-wide); required for any assignment before path parameters are validated. */
    fun mayManageSome(actorAccountId: UUID): Boolean =
        database.fetchOne("SELECT ${ActorSql.holdsTeamCapability(null, Capability.MANAGE_TEAMS)}", actorAccountId)
            ?.get(0, Boolean::class.java) == true

    enum class Deletion { FORBIDDEN, NOT_FOUND, NAME_CHANGED, DELETED }

    /** Deletes the team once the human's exact-name confirmation still matches; the row is held so a rename cannot slip in. */
    fun delete(actorAccountId: UUID, teamId: UUID, expectedName: String): Deletion = database.transactionResult { configuration ->
        val tx = DSL.using(configuration)
        if (TeamAssignments(tx).mayManage(actorAccountId).not()) return@transactionResult Deletion.FORBIDDEN
        val name = tx.fetchOne("SELECT name FROM teams WHERE id = ? FOR UPDATE", teamId)?.get(0, String::class.java)
        when {
            name == null -> Deletion.NOT_FOUND
            name != expectedName -> Deletion.NAME_CHANGED
            TeamAssignments(tx).remove(actorAccountId, teamId) -> Deletion.DELETED
            else -> Deletion.NOT_FOUND
        }
    }

    /**
     * Adds or removes one assignment. Null when the actor may not (including a member they may not add, decision 102);
     * otherwise whether anything changed.
     */
    fun change(actorAccountId: UUID, teamId: UUID, memberId: UUID, assign: Boolean): Boolean? = when {
        !ClubCapabilityAccess(database).hasForTeam(actorAccountId, teamId, ClubCapabilityAccess.Capability.MANAGE_TEAMS) -> null
        assign && !mayAdd(actorAccountId, memberId) -> null
        assign -> assign(actorAccountId, teamId, memberId)
        else -> unassign(actorAccountId, teamId, memberId)
    }

    /**
     * The teams the actor sees, or null without VIEW_TEAMS or MANAGE_TEAMS on any team. The query filters individual
     * team visibility, so readers with a grant on only one team need no club-wide grant.
     */
    fun listVisible(actorAccountId: UUID): List<Team>? {
        val allowed = database.fetchOne(
            "SELECT ${ActorSql.holdsTeamCapability(null, Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)}", actorAccountId,
        )?.get(0, Boolean::class.java) == true
        return if (allowed) list(actorAccountId) else null
    }

    fun remove(actorAccountId: UUID, teamId: UUID): Boolean =
        database.execute(
            """DELETE FROM teams WHERE id = ? AND $MANAGE_TEAMS_GATE""",
            teamId, actorAccountId,
        ) == 1

    /** False for a member the actor may not add to a team (decision 102); true for an unknown member. */
    fun mayAdd(actorAccountId: UUID, memberId: UUID): Boolean =
        database.fetchOneNamed("SELECT ${mayAdd("member")} FROM members member WHERE member.id = :member",
            "actor" to actorAccountId, "member" to memberId)?.get(0, Boolean::class.java) != false

    fun assign(actorAccountId: UUID, teamId: UUID, memberId: UUID): Boolean =
        database.executeNamed(
            """INSERT INTO member_team_assignments (team_id, member_id)
               SELECT team.id, member.id FROM teams team
               JOIN members member ON member.id = :member AND member.archived_at IS NULL
               WHERE team.id = :team AND $MANAGE_ONE_TEAM_GATE AND ${mayAdd("member")}
               FOR UPDATE OF member ON CONFLICT DO NOTHING""",
            "member" to memberId, "team" to teamId, "actor" to actorAccountId,
        ) == 1

    /** What a bulk assignment did (1.46.0): new in the team, there already, removed from the other team, skipped. */
    data class Bulk(val added: Int, val alreadyIn: Int, val removed: Int, val skipped: Int)

    /**
     * Assigns up to [MAX_BULK] active members to [teamId] at once and, with [fromTeamId], removes them from that team:
     * the season move of decision 95. Needs MANAGE_TEAMS for the team, and for the other team when moving; null
     * otherwise (also for an unknown team). Archived or unknown members, and members the actor may not add
     * (decision 102), are skipped. One transaction.
     */
    fun bulk(actorAccountId: UUID, teamId: UUID, memberIds: List<UUID>, fromTeamId: UUID?): Bulk? =
        database.transactionResult { configuration ->
            val db = DSL.using(configuration)

            // The rights stay locked until the writes below are done (security review 2026-12-03).
            fun manages(team: UUID) = ActorSql.holdsForTeamLocked(db, actorAccountId, team, Capability.MANAGE_TEAMS)
            if (!manages(teamId) || (fromTeamId != null && !manages(fromTeamId))) return@transactionResult null
            val ids = memberIds.distinct()
            // Members the actor may not add (decision 102) are skipped like unknown ones.
            val active = db.fetchNamed(
                """SELECT member.id FROM members member
                   WHERE member.id = ANY(:members::uuid[]) AND member.archived_at IS NULL AND ${mayAdd("member")}
                   ORDER BY member.id FOR UPDATE OF member""",
                "members" to ids.toTypedArray(), "actor" to actorAccountId).map { it.get(0, UUID::class.java) }
            val added = db.execute(
                """INSERT INTO member_team_assignments (team_id, member_id)
                   SELECT ?, id FROM unnest(?::uuid[]) AS id ON CONFLICT DO NOTHING""",
                teamId, active.toTypedArray())
            val removed = if (fromTeamId == null) 0 else db.execute(
                "DELETE FROM member_team_assignments WHERE team_id = ? AND member_id = ANY(?::uuid[])",
                fromTeamId, active.toTypedArray())
            Bulk(added, active.size - added, removed, ids.size - active.size)
        }

    fun unassign(actorAccountId: UUID, teamId: UUID, memberId: UUID): Boolean =
        database.executeNamed(
            """DELETE FROM member_team_assignments
               WHERE team_id = :team AND member_id = :member AND $MANAGE_ONE_TEAM_GATE""",
            "team" to teamId, "member" to memberId, "actor" to actorAccountId,
        ) == 1

    fun list(actorAccountId: UUID): List<Team> =
        database.fetch(
            """SELECT team.id, team.name, COUNT(assignment.member_id)::int AS member_count
               FROM teams team
               LEFT JOIN member_team_assignments assignment ON assignment.team_id = team.id
               WHERE $VIEW_LISTED_TEAM_GATE
               GROUP BY team.id, team.name ORDER BY team.name, team.id""",
            actorAccountId,
        ).map {
            Team(
                requireNotNull(it.get("id", UUID::class.java)),
                requireNotNull(it.get("name", String::class.java)),
                requireNotNull(it.get("member_count", Int::class.java)),
            )
        }

    companion object {
        const val MAX_BULK = 200

        /** Trimmed 1..200 characters; also applied at the HTTP boundary so bad names are a 400. */
        fun validName(name: String): String =
            name.trim().also { require(it.length in 1..200 && it.none(Character::isISOControl)) { "Invalid team name" } }
    }
}
