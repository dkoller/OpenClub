package org.openclub.api.teams

import org.jooq.DSLContext
import org.openclub.api.database.fetchNamed
import org.openclub.api.database.fetchOneNamed
import org.openclub.api.members.ActorSql
import org.openclub.api.members.AgeSql
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.time.LocalDate
import java.util.UUID

/**
 * Attendance for team events (OpenAPI 1.11.0, ADR-0008 addendum 14). A member answers for themselves, a guardian for
 * their current minor, only for events of a team that member is assigned to and only until the event starts (and not
 * for a cancelled event). Who may answer is decided inside the same statement as the change. Holders of `VIEW_TEAMS`
 * or `MANAGE_TEAMS` for the team see every answer, by public display name only (adults' full names, minors' first name
 * and surname initial), never IDs, birth dates or contacts, each with its note (1.39.0, also the note of an absence
 * behind an implied No). Everyone else sees only totals. After an event's answer deadline (1.39.0) nobody can answer,
 * change or clear an answer.
 */
internal class EventAttendance(private val database: DSLContext) {
    enum class Response { YES, NO, MAYBE }

    /** [DEADLINE]: the event's answer deadline has passed (1.39.0); [CLOSED]: it started or is cancelled. */
    enum class Change { DONE, CLOSED, DEADLINE, DENIED }

    data class Answer(val displayName: String, val response: Response?, val note: String? = null)

    data class Counts(val yes: Int, val no: Int, val maybe: Int)

    sealed interface Listing {
        data class Found(val answers: List<Answer>, val counts: Counts) : Listing
        data object NotFound : Listing
        data object Denied : Listing
    }

    /**
     * The events and target member the actor may answer for (one row per event), with whether answering is closed.
     * [events] picks the events: `e.id = :event` (one) or `e.id = ANY(:events::uuid[])` (several, 1.44.0). Binds
     * `:actor` (account), `:member` (target) and the event or events.
     */
    private fun allowed(events: String = "e.id = :event") = """
        WITH me AS (SELECT m.id FROM members m WHERE m.account_id = :actor AND ${ActorSql.activeVerified("m")}),
             allowed AS (
               SELECT e.id AS event_id, target.id AS member_id, (e.cancelled OR e.starts_at <= now()) AS closed,
                      COALESCE(e.answers_until <= now(), FALSE) AS deadline
               FROM team_events e
               JOIN member_team_assignments a ON a.team_id = e.team_id
               JOIN members target ON target.id = a.member_id AND target.archived_at IS NULL
               JOIN me ON TRUE
               JOIN clubs c ON TRUE
               WHERE a.member_id = :member AND $events
                 AND (target.id = me.id OR EXISTS (
                       SELECT 1 FROM member_guardianships gs JOIN members guardian ON guardian.id = gs.guardian_member_id
                       WHERE gs.minor_member_id = target.id AND gs.guardian_member_id = me.id
                         AND ${AgeSql.adult("guardian")} AND ${AgeSql.minor("target")}))
               -- Locks the assignment: a concurrent unassign either waits for this answer (and its trigger then
               -- removes it) or commits first (and this answer is refused).
               FOR SHARE OF a)"""

    /**
     * Saves the answer. [setNote] false keeps a stored note (1.39.0: a body without `note`); true replaces it with
     * [note] (null removes it).
     */
    fun answer(actor: UUID, eventId: UUID, memberId: UUID, response: Response, setNote: Boolean = false, note: String? = null): Change {
        val changed = database.fetchNamed(
            """${allowed()}
               INSERT INTO event_attendance (event_id, member_id, response, note)
               SELECT event_id, member_id, :response, :note FROM allowed WHERE NOT closed AND NOT deadline
               ON CONFLICT (event_id, member_id) DO UPDATE SET response = EXCLUDED.response, answered_at = now(),
                   note = CASE WHEN :setNote THEN EXCLUDED.note ELSE event_attendance.note END
               RETURNING 1""",
            "actor" to actor, "member" to memberId, "event" to eventId, "response" to response.name, "note" to note,
            "setNote" to setNote).isNotEmpty()
        return if (changed) Change.DONE else classify(actor, eventId, memberId)
    }

    fun clear(actor: UUID, eventId: UUID, memberId: UUID): Change {
        val cleared = database.fetchNamed(
            """${allowed()}
               DELETE FROM event_attendance ea USING allowed
               WHERE ea.event_id = allowed.event_id AND ea.member_id = allowed.member_id AND NOT allowed.closed AND NOT allowed.deadline
               RETURNING 1""", "actor" to actor, "member" to memberId, "event" to eventId).isNotEmpty()
        // Clearing an answer that does not exist is still a success for someone allowed to answer.
        return if (cleared) Change.DONE else classify(actor, eventId, memberId)
    }

    /** What [answerOpen] did: how many of the listed events got the answer and how many were left as they were. */
    data class Filled(val answered: Int, val skipped: Int)

    /**
     * "Yes to all" (OpenAPI 1.44.0, ADR-0008 addendum 48): gives [response] for [memberId] to each of [eventIds] the
     * actor may answer for that is still open and has no answer yet, neither a stored one nor the No of an absence. An
     * existing answer or note is never changed. Null when the actor may answer for none of the events for this member
     * (one 403, as for a single answer); events of other teams, closed ones and answered ones count as skipped.
     */
    fun answerOpen(actor: UUID, memberId: UUID, eventIds: Set<UUID>, response: Response): Filled? {
        val row = database.fetchOneNamed(
            """${allowed("e.id = ANY(:events::uuid[])")},
               filled AS (
                 INSERT INTO event_attendance (event_id, member_id, response)
                 SELECT allowed.event_id, allowed.member_id, :response FROM allowed
                 WHERE NOT allowed.closed AND NOT allowed.deadline
                   AND NOT EXISTS (SELECT 1 FROM effective_attendance ea
                                   WHERE ea.event_id = allowed.event_id AND ea.member_id = allowed.member_id)
                 ON CONFLICT (event_id, member_id) DO NOTHING
                 RETURNING 1)
               SELECT (SELECT count(*) FROM allowed) AS allowed, (SELECT count(*) FROM filled) AS answered""",
            "actor" to actor, "member" to memberId, "events" to eventIds.map(UUID::toString).toTypedArray(),
            "response" to response.name,
        ) ?: return null
        val allowedCount = (row.get("allowed") as Number).toInt()
        if (allowedCount == 0) return null
        val answered = (row.get("answered") as Number).toInt()
        return Filled(answered, eventIds.size - answered)
    }

    private fun classify(actor: UUID, eventId: UUID, memberId: UUID): Change {
        val row = database.fetchOneNamed("${allowed()} SELECT closed, deadline FROM allowed",
            "actor" to actor, "member" to memberId, "event" to eventId) ?: return Change.DENIED
        return when {
            row.get(0, Boolean::class.java) == true -> Change.CLOSED
            row.get(1, Boolean::class.java) == true -> Change.DEADLINE
            else -> Change.DONE
        }
    }

    fun list(actor: UUID, eventId: UUID): Listing {
        val access = database.fetchOne(
            "SELECT ${ActorSql.holdsTeamCapability("e.team_id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)} FROM team_events e WHERE e.id = ?",
            actor, eventId) ?: return if (ActorSql.seesEveryTeam(database, actor)) Listing.NotFound else Listing.Denied
        if (access.get(0, Boolean::class.java) != true) return Listing.Denied
        val answers = database.fetch(
            """SELECT CASE WHEN ${AgeSql.minor("m")}
                           THEN m.first_name || ' ' || left(m.last_name, 1) || '.'
                           ELSE m.first_name || ' ' || m.last_name END AS display_name,
                      ea.response, ea.note
               FROM team_events e
               JOIN member_team_assignments a ON a.team_id = e.team_id
               JOIN members m ON m.id = a.member_id AND m.archived_at IS NULL
               JOIN clubs c ON TRUE
               LEFT JOIN effective_attendance ea ON ea.event_id = e.id AND ea.member_id = m.id
               WHERE e.id = ? AND ${ActorSql.holdsTeamCapability("e.team_id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)}
               ORDER BY display_name, m.id""", eventId, actor).map {
            Answer(it.get("display_name", String::class.java), it.get("response", String::class.java)?.let(Response::valueOf),
                it.get("note", String::class.java))
        }
        return Listing.Found(answers, Counts(
            answers.count { it.response == Response.YES }, answers.count { it.response == Response.NO },
            answers.count { it.response == Response.MAYBE }))
    }

    data class Row(val displayName: String, val yes: Int, val no: Int, val maybe: Int, val noAnswer: Int)

    sealed interface Statistics {
        data class Found(val held: Int, val rows: List<Row>) : Statistics
        data object NotFound : Statistics
        data object Denied : Statistics
    }

    /**
     * Attendance statistics (OpenAPI 1.18.0, ADR-0008 addendum 22) for holders of `VIEW_TEAMS` or `MANAGE_TEAMS` for
     * the team: for each active team member, by public display name, how they answered the team's events that took
     * place in [from]..[to] (club dates since 1.47.2, as the J+S export; started, not cancelled). Assignments carry no dates, so a member who joined
     * later counts the earlier events as unanswered. Uses only stored answers; not audited.
     */
    fun statistics(actor: UUID, teamId: UUID, from: LocalDate, to: LocalDate): Statistics {
        val access = database.fetchOne(
            "SELECT ${ActorSql.holdsTeamCapability("t.id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)} FROM teams t WHERE t.id = ?",
            actor, teamId) ?: return if (ActorSql.seesEveryTeam(database, actor)) Statistics.NotFound else Statistics.Denied
        if (access.get(0, Boolean::class.java) != true) return Statistics.Denied
        val held = (database.fetchValue(
            """SELECT count(*) FROM team_events e WHERE e.team_id = ? AND NOT e.cancelled AND e.starts_at <= now()
                 AND e.starts_at >= (?::date)::timestamp AT TIME ZONE club_time_zone()
                 AND e.starts_at < ((?::date) + 1)::timestamp AT TIME ZONE club_time_zone()""",
            teamId, from.toString(), to.toString()) as Number).toInt()
        val rows = database.fetchNamed(
            """WITH held AS (
                 SELECT e.id FROM team_events e WHERE e.team_id = :team AND NOT e.cancelled AND e.starts_at <= now()
                   AND e.starts_at >= (:from::date)::timestamp AT TIME ZONE club_time_zone()
                   AND e.starts_at < ((:to::date) + 1)::timestamp AT TIME ZONE club_time_zone())
               SELECT CASE WHEN ${AgeSql.minor("m")}
                           THEN m.first_name || ' ' || left(m.last_name, 1) || '.'
                           ELSE m.first_name || ' ' || m.last_name END AS display_name,
                      count(ea.response) FILTER (WHERE ea.response = 'YES') AS yes_count,
                      count(ea.response) FILTER (WHERE ea.response = 'NO') AS no_count,
                      count(ea.response) FILTER (WHERE ea.response = 'MAYBE') AS maybe_count,
                      count(ea.response) AS answered
               FROM member_team_assignments a
               JOIN members m ON m.id = a.member_id AND m.archived_at IS NULL
               JOIN clubs c ON TRUE
               LEFT JOIN effective_attendance ea ON ea.member_id = m.id AND ea.event_id IN (SELECT id FROM held)
               WHERE a.team_id = :team AND ${ActorSql.holdsTeamCapability("a.team_id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS, actor = ":actor")}
               GROUP BY m.id, display_name
               ORDER BY display_name, m.id""",
            "team" to teamId, "from" to from.toString(), "to" to to.toString(), "actor" to actor).map {
            val answered = it.get("answered", Int::class.java)
            Row(it.get("display_name", String::class.java), it.get("yes_count", Int::class.java),
                it.get("no_count", Int::class.java), it.get("maybe_count", Int::class.java), held - answered)
        }
        return Statistics.Found(held, rows)
    }

    companion object {
        /** SQL columns `yes_count`, `no_count`, `maybe_count` for the event aliased `e`. Binds nothing. */
        const val COUNTS = """
            (SELECT count(*) FROM effective_attendance ea JOIN member_team_assignments ta ON ta.team_id = e.team_id AND ta.member_id = ea.member_id
             WHERE ea.event_id = e.id AND ea.response = 'YES') AS yes_count,
            (SELECT count(*) FROM effective_attendance ea JOIN member_team_assignments ta ON ta.team_id = e.team_id AND ta.member_id = ea.member_id
             WHERE ea.event_id = e.id AND ea.response = 'NO') AS no_count,
            (SELECT count(*) FROM effective_attendance ea JOIN member_team_assignments ta ON ta.team_id = e.team_id AND ta.member_id = ea.member_id
             WHERE ea.event_id = e.id AND ea.response = 'MAYBE') AS maybe_count"""
    }
}
