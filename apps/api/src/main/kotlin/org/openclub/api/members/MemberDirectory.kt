package org.openclub.api.members

import org.jooq.DSLContext
import org.openclub.api.database.namedSql
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Member name search behind `GET /api/v1/members` (active members, VIEW_MEMBER_DIRECTORY) and
 * `GET /api/v1/members/archived` (archived members, EDIT_MEMBERS; OpenAPI 1.5.0, owner-approved 2026-11-19).
 *
 * The installation-local actor's verified identity and the explicit grant are checked in the same SQL
 * statement as the read; linking an account alone is insufficient. Only names, the names of the member's teams
 * (active list, since 1.37.0) and, for archived members, the archive time are returned; contacts and birth dates stay behind the restricted detail read.
 */
internal class MemberDirectory(private val database: DSLContext) {
    data class Summary(
        val id: UUID, val firstName: String, val lastName: String, val archivedAt: OffsetDateTime? = null,
        val teams: List<String> = emptyList(),
    )
    data class After(val lastName: String, val firstName: String, val id: UUID)
    data class Page(val members: List<Summary>, val next: After?)

    sealed interface NameRead {
        data class Found(val firstName: String, val lastName: String) : NameRead
        data object NotFound : NameRead
        data object Denied : NameRead
    }

    /**
     * The name of one active member for a holder of VIEW_MEMBER_DIRECTORY and nothing else. A caller without the grant
     * is [NameRead.Denied], one with it and an unknown or archived member [NameRead.NotFound]; the grant is asked again
     * on a miss, so a revocation in between is not reported as "not found".
     */
    fun name(accountId: UUID, memberId: UUID): NameRead {
        fun allowed() = ClubCapabilityAccess(database).has(accountId, ClubCapabilityAccess.Capability.VIEW_MEMBER_DIRECTORY)
        if (!allowed()) return NameRead.Denied
        val row = database.fetchOne(
            """SELECT m.first_name, m.last_name FROM members m
               JOIN members actor ON actor.account_id = ?
               JOIN club_capability_grants g ON g.member_id = actor.id
                  AND g.capability = 'VIEW_MEMBER_DIRECTORY'
               WHERE m.id = ? AND m.archived_at IS NULL
                  AND ${ActorSql.activeVerified("actor")}""",
            accountId, memberId,
        ) ?: return if (allowed()) NameRead.NotFound else NameRead.Denied
        return NameRead.Found(row.get(0, String::class.java), row.get(1, String::class.java))
    }

    /**
     * One page of the active members (VIEW_MEMBER_DIRECTORY) or of the archived ones (EDIT_MEMBERS); null when the actor
     * does not hold that right.
     */
    fun pageFor(accountId: UUID, archived: Boolean, query: String, limit: Int, after: After?): Page? {
        val needed = if (archived) ClubCapabilityAccess.Capability.EDIT_MEMBERS else ClubCapabilityAccess.Capability.VIEW_MEMBER_DIRECTORY
        if (!ClubCapabilityAccess(database).has(accountId, needed)) return null
        return if (archived) searchArchived(accountId, query, limit, after) else search(accountId, query, limit, after)
    }

    fun search(accountId: UUID, query: String = "", limit: Int = 20, after: After? = null): Page =
        page(accountId, query, limit, after, archived = false)

    /** Archived members only, for editors (reactivation, export, erasure). */
    fun searchArchived(accountId: UUID, query: String = "", limit: Int = 20, after: After? = null): Page =
        page(accountId, query, limit, after, archived = true)

    private fun page(accountId: UUID, query: String, limit: Int, after: After?, archived: Boolean): Page {
        val name = query.trim()
        require(name.length <= 100) { "Search must be 100 characters or fewer" }
        require(limit in 1..50) { "Page size must be between 1 and 50" }

        val afterSql = if (after == null) "" else
            "AND (target.last_name, target.first_name, target.id) > (:afterLastName, :afterFirstName, :afterId)"
        val values = mutableListOf<Pair<String, Any?>>("actor" to accountId, "name" to name, "limit" to limit + 1)
        if (after != null) {
            values += listOf("afterLastName" to after.lastName, "afterFirstName" to after.firstName, "afterId" to after.id)
        }

        val rows = database.fetch(namedSql(
            """SELECT target.id, target.first_name, target.last_name, target.archived_at,
                      ARRAY(SELECT t.name FROM member_team_assignments a JOIN teams t ON t.id = a.team_id
                            WHERE a.member_id = target.id ORDER BY t.name) AS teams
               FROM members target
               JOIN members actor ON actor.account_id = :actor AND ${ActorSql.activeVerified("actor")}
               JOIN club_capability_grants g ON g.member_id = actor.id
                   AND g.capability = '${if (archived) "EDIT_MEMBERS" else "VIEW_MEMBER_DIRECTORY"}'
               JOIN clubs club ON TRUE
               WHERE target.archived_at IS ${if (archived) "NOT NULL" else "NULL"} AND (:name = '' OR POSITION(LOWER(:name) IN LOWER(target.first_name || ' ' || target.last_name)) > 0
                   OR POSITION(LOWER(:name) IN LOWER(target.last_name || ' ' || target.first_name)) > 0)
               $afterSql
               ORDER BY target.last_name, target.first_name, target.id
               LIMIT :limit""",
            values,
        )).map {
            Summary(
                requireNotNull(it.get("id", UUID::class.java)),
                requireNotNull(it.get("first_name", String::class.java)),
                requireNotNull(it.get("last_name", String::class.java)),
                it.get("archived_at", OffsetDateTime::class.java),
                (it.get("teams", Array<String>::class.java) ?: emptyArray()).toList(),
            )
        }
        val members = rows.take(limit)
        val next = members.lastOrNull()?.takeIf { rows.size > limit }?.let {
            After(it.lastName, it.firstName, it.id)
        }
        return Page(members, next)
    }
}
