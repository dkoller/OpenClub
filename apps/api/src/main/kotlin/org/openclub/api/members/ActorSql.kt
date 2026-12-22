package org.openclub.api.members

import org.jooq.DSLContext
import org.openclub.api.database.checkedPlaceholder
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.util.UUID

/**
 * The single definition of the SQL actor-authorization predicate.
 *
 * Every protected query resolves the actor from a verified-session account ID and
 * requires, inside the same SQL statement as the read or write, that the actor is
 * an active (not archived) member whose account still has a verified OIDC identity.
 * Keep that rule here so a new revocation condition changes one place instead of
 * drifting across copies. Embedding these fragments preserves atomic authorization:
 * never replace them with a separate check followed by an unguarded write.
 *
 * Fragments interpolate only compile-time table aliases and [Capability] enum names,
 * never request input. The actor account ID is always a bind parameter: `?`, or the `:name` a statement with
 * named values (`NamedSql.kt`) passes as `actor`.
 */
internal object ActorSql {
    private val alias = Regex("[a-z_]+")

    /** `<member>` is an active member with a current verified identity. Binds nothing. */
    fun activeVerified(member: String): String {
        require(alias.matches(member)) { "Invalid SQL alias" }
        return """$member.archived_at IS NULL
            AND EXISTS (SELECT 1 FROM account_identities identity
                        WHERE identity.account_id = $member.account_id)"""
    }

    /**
     * EXISTS predicate: the installation's club exists and the actor (one bind, [actor]:
     * the actor's account ID) is active, verified and holds the club-wide [capability].
     * [requireAdmin] additionally requires the ADMIN role (club settings writes).
     */
    fun holdsClubCapability(capability: Capability, requireAdmin: Boolean = false, actor: String = "?"): String =
        """EXISTS (
            SELECT 1 FROM members actor
            JOIN club_capability_grants g ON g.member_id = actor.id
            JOIN clubs club ON TRUE
            WHERE actor.account_id = ${checkedPlaceholder(actor)} AND ${activeVerified("actor")}
              AND g.capability = '${capability.name}'${if (requireAdmin) " AND actor.role = 'ADMIN'" else ""}
        )"""

    /**
     * EXISTS predicate: the actor (first bind, [actor]: the actor's account ID) is active, verified
     * and holds one of [capabilities] club-wide or on the team identified by [team]
     * (a column reference such as `team.id`, or `?` or `:name` for one more bind parameter).
     * A null [team] accepts a team-scoped grant on any team.
     */
    fun holdsTeamCapability(team: String?, vararg capabilities: Capability, actor: String = "?"): String {
        require(capabilities.isNotEmpty() &&
            capabilities.all { it == Capability.VIEW_TEAMS || it == Capability.MANAGE_TEAMS }) {
            "Only team capabilities can be checked at team scope"
        }
        if (team != null && !Regex("[a-z_]+\\.[a-z_]+").matches(team)) checkedPlaceholder(team)
        val names = capabilities.joinToString(", ") { "'${it.name}'" }
        val teamFilter = if (team == null) "" else " AND g.team_id = $team"
        return """EXISTS (
            SELECT 1 FROM members actor
            WHERE actor.account_id = ${checkedPlaceholder(actor)} AND ${activeVerified("actor")}
              AND (
                EXISTS (SELECT 1 FROM club_capability_grants g
                        WHERE g.member_id = actor.id AND g.capability IN ($names))
                OR EXISTS (SELECT 1 FROM team_capability_grants g
                           WHERE g.member_id = actor.id$teamFilter AND g.capability IN ($names))
              )
        )"""
    }

    /**
     * The 404-or-403 decision for team content (backend review 2026-11-29): an unknown event, ride, shift or team is 404
     * only for someone who may see every team (`VIEW_TEAMS` or `MANAGE_TEAMS` club-wide), so nobody else learns which
     * IDs exist. Writes that need `MANAGE_TEAMS` pass only that capability to [holdsClubWide] instead.
     */
    fun seesEveryTeam(db: DSLContext, actor: UUID): Boolean =
        holdsClubWide(db, actor, Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)

    /**
     * True when the actor holds [capability] (a team capability) club-wide or for [team], which must exist. Share-locks
     * the team row, the actor's member row and the grant until the transaction ends, so a revocation, an archive or a
     * team deletion waits for the writes it authorizes: for a check followed by several writes (the season move;
     * security review 2026-12-03).
     */
    fun holdsForTeamLocked(db: DSLContext, actor: UUID, team: UUID, capability: Capability): Boolean {
        require(capability == Capability.VIEW_TEAMS || capability == Capability.MANAGE_TEAMS) { "A team capability" }
        if (db.fetchOne("SELECT 1 FROM teams WHERE id = ? FOR SHARE", team) == null) return false
        if (holdsClubWide(db, actor, capability, lock = true)) return true
        return db.fetchOne(
            """SELECT 1 FROM members actor JOIN team_capability_grants g ON g.member_id = actor.id
               WHERE actor.account_id = ? AND ${activeVerified("actor")} AND g.team_id = ? AND g.capability = '${capability.name}'
               LIMIT 1 FOR SHARE OF actor, g""", actor, team) != null
    }

    /**
     * True when the actor (verified-session account ID) is active, verified and holds one of [capabilities]
     * club-wide. Used to answer 404 only to club-wide holders, and as the up-front check of a transaction. With
     * [lock], the actor's member row and grant are share-locked until the transaction ends, so a concurrent
     * revocation waits for the work it authorizes.
     */
    fun holdsClubWide(db: DSLContext, actor: UUID, vararg capabilities: Capability, lock: Boolean = false): Boolean {
        require(capabilities.isNotEmpty()) { "At least one capability" }
        val names = capabilities.joinToString(", ") { "'${it.name}'" }
        return db.fetchOne(
            """SELECT 1 FROM members actor JOIN club_capability_grants g ON g.member_id = actor.id
               WHERE actor.account_id = ? AND ${activeVerified("actor")} AND g.capability IN ($names)
               LIMIT 1${if (lock) " FOR SHARE OF actor, g" else ""}""", actor) != null
    }
}
