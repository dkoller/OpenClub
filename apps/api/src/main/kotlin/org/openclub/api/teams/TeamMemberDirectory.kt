package org.openclub.api.teams

import org.jooq.DSLContext
import org.openclub.api.database.namedSql
import org.openclub.api.members.ActorSql
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.util.UUID

/**
 * Internal-only team roster. Both directory visibility and exact-team viewing
 * are required before any member name is selected. No HTTP route or PII export.
 */
internal class TeamMemberDirectory(private val database: DSLContext) {
    data class Summary(val id: UUID, val firstName: String, val lastName: String)
    data class After(val lastName: String, val firstName: String, val id: UUID)
    data class Page(val members: List<Summary>, val next: After?)

    fun list(accountId: UUID, teamId: UUID, limit: Int = 20, after: After? = null): Page {
        require(limit in 1..50) { "Page size must be between 1 and 50" }
        val cursorSql = if (after == null) "" else
            "AND (target.last_name, target.first_name, target.id) > (:afterLastName, :afterFirstName, :afterId)"
        val values = mutableListOf<Pair<String, Any?>>("team" to teamId, "actor" to accountId, "limit" to limit + 1)
        if (after != null) {
            values += listOf("afterLastName" to after.lastName, "afterFirstName" to after.firstName, "afterId" to after.id)
        }

        val rows = database.fetch(namedSql(
            """SELECT target.id, target.first_name, target.last_name
               FROM member_team_assignments a
               JOIN members target ON target.id = a.member_id
               WHERE a.team_id = :team AND target.archived_at IS NULL
                 AND ${ActorSql.holdsClubCapability(Capability.VIEW_MEMBER_DIRECTORY, actor = ":actor")}
                 AND ${ActorSql.holdsTeamCapability("a.team_id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS, actor = ":actor")}
               $cursorSql
               ORDER BY target.last_name, target.first_name, target.id
               LIMIT :limit""",
            values,
        )).map {
            Summary(
                requireNotNull(it.get("id", UUID::class.java)),
                requireNotNull(it.get("first_name", String::class.java)),
                requireNotNull(it.get("last_name", String::class.java)),
            )
        }
        val members = rows.take(limit)
        val next = members.lastOrNull()?.takeIf { rows.size > limit }?.let {
            After(it.lastName, it.firstName, it.id)
        }
        return Page(members, next)
    }
}
