package org.openclub.api.teams

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import org.openclub.api.database.executeNamed
import org.openclub.api.database.fetchOneNamed
import org.openclub.api.members.ActorSql
import org.openclub.api.members.AgeSql
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.notifications.EventDetails
import org.openclub.api.notifications.Notifier
import org.openclub.api.rfc3339
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * Team trainings and events (OpenAPI 1.10.0, ADR-0008 addendum 13). Managing needs `MANAGE_TEAMS` for the event's
 * team, club-wide or team-scoped; seeing a team's schedule needs `VIEW_TEAMS` or `MANAGE_TEAMS` for it. Every
 * member also sees the events of their own teams and of their current minors' teams ([mine]). Each write checks the
 * actor's grant inside the same SQL statement. Events hold no personal data and are not audited.
 */
internal class TeamEvents(
    private val database: DSLContext,
    /** Queues email notifications in the same transaction (OpenAPI 1.19.0); off by default. */
    private val notifier: Notifier = Notifier.DISABLED,
) {
    enum class Kind { TRAINING, MATCH, OTHER }

    data class Input(
        val kind: Kind, val title: String, val startsAt: OffsetDateTime, val endsAt: OffsetDateTime,
        val location: String?, val notes: String?, val venueId: UUID? = null,
        /** Since 1.39.0: no answers after this; before the start, and for weekly copies the same time before each. */
        val answersUntil: OffsetDateTime? = null,
    )

    /** Another event already holding the venue at that time (1.30.0): its team, title and start. */
    data class Clash(val teamName: String, val title: String, val startsAt: OffsetDateTime)

    /** Set when [create] or [replace] refuses a double booking. */
    var clash: Clash? = null
        private set

    /** Someone an event in [mine] is for: the member themselves or one of their minors, with their answer. */
    data class For(
        val id: UUID, val firstName: String, val response: EventAttendance.Response?, val squad: Squad? = null,
        /** Since 1.39.0: the person's own note with the answer (or with the absence behind an implied No). */
        val note: String? = null,
    )

    /** A person's own squad status for a match with a saved squad (1.28.0); meeting details only when called. */
    data class Squad(val called: Boolean, val meetAt: String?, val meetingPoint: String?)

    data class Event(
        val id: UUID, val teamId: UUID, val teamName: String, val kind: Kind, val title: String,
        val startsAt: OffsetDateTime, val endsAt: OffsetDateTime, val location: String?, val notes: String?,
        val cancelled: Boolean, val counts: EventAttendance.Counts, val forMembers: List<For> = emptyList(),
        val venueId: UUID? = null, val venueName: String? = null, val answersUntil: OffsetDateTime? = null,
    )

    data class Page(val events: List<Event>, val truncated: Boolean)

    sealed interface Listing {
        data class Found(val page: Page, val canManage: Boolean) : Listing
        data object NotFound : Listing
        data object Denied : Listing
    }

    enum class Change { DONE, NOT_FOUND, DENIED, UNKNOWN_VENUE, VENUE_TAKEN }

    sealed interface Created {
        data class Done(val ids: List<UUID>) : Created
        data object NotFound : Created
        data object Denied : Created
        data object UnknownVenue : Created
        data class VenueTaken(val clash: Clash) : Created
    }

    fun holdsSomeTeamCapability(actor: UUID, vararg capabilities: Capability): Boolean = database.fetchOne(
        "SELECT ${ActorSql.holdsTeamCapability(null, *capabilities)}", actor)?.get(0, Boolean::class.java) == true

    fun isMember(actor: UUID): Boolean = database.fetchOne(
        "SELECT 1 FROM members me WHERE me.account_id = ? AND ${ActorSql.activeVerified("me")}", actor) != null

    fun listForTeam(actor: UUID, teamId: UUID, from: OffsetDateTime, to: OffsetDateTime): Listing {
        val access = database.fetchOne(
            """SELECT ${ActorSql.holdsTeamCapability("team.id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)} AS can_view,
                      ${ActorSql.holdsTeamCapability("team.id", Capability.MANAGE_TEAMS)} AS can_manage
               FROM teams team WHERE team.id = ?""", actor, actor, teamId)
        if (access == null) {
            // An unknown team is 404 only for a club-wide viewer; a team-scoped one cannot tell it from a foreign team.
            return if (holdsClubTeamCapability(actor)) Listing.NotFound else Listing.Denied
        }
        if (access.get("can_view", Boolean::class.java) != true) return Listing.Denied
        val rows = database.fetch(
            """SELECT e.id, e.team_id, team.name AS team_name, e.kind, e.title, e.starts_at, e.ends_at, e.location,
                      e.notes, e.cancelled, ${EventAttendance.COUNTS}, e.venue_id, e.answers_until,
                      (SELECT v.name FROM venues v WHERE v.id = e.venue_id) AS venue_name
               FROM team_events e JOIN teams team ON team.id = e.team_id
               WHERE e.team_id = ? AND e.ends_at > ?::timestamptz AND e.starts_at < ?::timestamptz
                 AND ${ActorSql.holdsTeamCapability("team.id", Capability.VIEW_TEAMS, Capability.MANAGE_TEAMS)}
               ORDER BY e.starts_at, e.id LIMIT ${LIMIT + 1}""", teamId, from.toString(), to.toString(), actor)
        return Listing.Found(page(rows.map { event(it) }), access.get("can_manage", Boolean::class.java) == true)
    }

    /**
     * One event of My schedule (OpenAPI 1.42.0): the same as in [mine], at any time; null when the actor's people are
     * not in its team (or it does not exist), so the caller cannot tell the two apart.
     */
    fun mineOne(actor: UUID, eventId: UUID): Event? = mine(actor, null, null, eventId)?.events?.firstOrNull()

    /** The events of the actor's own teams and of their current minors' teams, each with whom it is for. */
    fun mine(actor: UUID, from: OffsetDateTime?, to: OffsetDateTime?, eventId: UUID? = null): Page? {
        if (!isMember(actor)) return null
        // Either the time range or one event (1.42.0); the binds follow the condition chosen.
        val (where, binds) = if (eventId != null) "e.id = ?::uuid" to arrayOf<Any?>(eventId.toString())
            else "e.ends_at > ?::timestamptz AND e.starts_at < ?::timestamptz" to arrayOf<Any?>(from.toString(), to.toString())
        val rows = database.fetch(
            """WITH me AS (SELECT m.id, m.first_name FROM members m WHERE m.account_id = ? AND ${ActorSql.activeVerified("m")}),
                    people AS (
                      SELECT me.id, me.first_name FROM me
                      UNION
                      SELECT minor.id, minor.first_name
                      FROM me JOIN member_guardianships gs ON gs.guardian_member_id = me.id
                      JOIN members guardian ON guardian.id = gs.guardian_member_id
                      JOIN members minor ON minor.id = gs.minor_member_id
                      JOIN clubs c ON TRUE
                      WHERE ${AgeSql.adult("guardian")} AND minor.archived_at IS NULL AND ${AgeSql.minor("minor")})
               SELECT e.id, e.team_id, team.name AS team_name, e.kind, e.title, e.starts_at, e.ends_at, e.location,
                      e.notes, e.cancelled, ${EventAttendance.COUNTS}, e.venue_id, e.answers_until,
                      (SELECT v.name FROM venues v WHERE v.id = e.venue_id) AS venue_name,
                      json_agg(json_build_object('id', p.id, 'firstName', p.first_name,
                          'response', (SELECT ea.response FROM effective_attendance ea WHERE ea.event_id = e.id AND ea.member_id = p.id),
                          'note', (SELECT ea.note FROM effective_attendance ea WHERE ea.event_id = e.id AND ea.member_id = p.id),
                          'squad', (SELECT json_build_object('called', sm.member_id IS NOT NULL,
                                      'meetAt', CASE WHEN sm.member_id IS NOT NULL THEN es.meet_at END,
                                      'meetingPoint', CASE WHEN sm.member_id IS NOT NULL THEN es.meeting_point END)
                                    FROM event_squads es
                                    LEFT JOIN squad_members sm ON sm.event_id = es.event_id AND sm.member_id = p.id
                                    WHERE es.event_id = e.id AND e.kind = 'MATCH'))
                          ORDER BY p.first_name, p.id)::text AS for_members
               FROM team_events e
               JOIN teams team ON team.id = e.team_id
               JOIN member_team_assignments a ON a.team_id = e.team_id
               JOIN people p ON p.id = a.member_id
               WHERE $where
               GROUP BY e.id, team.name
               ORDER BY e.starts_at, e.id LIMIT ${LIMIT + 1}""", actor, *binds)
        return page(rows.map { row ->
            val forMembers = Json.parseToJsonElement(row.get("for_members", String::class.java)).jsonArray.map {
                val person = it.jsonObject
                val squad = (person["squad"] as? kotlinx.serialization.json.JsonObject)?.let { value ->
                    Squad(value.getValue("called").jsonPrimitive.content == "true",
                        value["meetAt"]?.jsonPrimitive?.contentOrNull?.let { at -> OffsetDateTime.parse(at).rfc3339() },
                        value["meetingPoint"]?.jsonPrimitive?.contentOrNull)
                }
                For(UUID.fromString(person.getValue("id").jsonPrimitive.content), person.getValue("firstName").jsonPrimitive.content,
                    person.getValue("response").jsonPrimitive.contentOrNull?.let(EventAttendance.Response::valueOf), squad,
                    person["note"]?.jsonPrimitive?.contentOrNull)
            }
            event(row).copy(forMembers = forMembers)
        })
    }

    /** [create] as one transaction with its notifications. */
    fun createAtomically(actor: UUID, teamId: UUID, input: Input, starts: List<OffsetDateTime>): Created =
        database.transactionResult { c -> TeamEvents(DSL.using(c), notifier).create(actor, teamId, input, starts) }

    /** [replace] as one transaction with its notifications, with the event holding the venue when that is why it failed. */
    fun replaceAtomically(actor: UUID, eventId: UUID, input: Input, cancelled: Boolean): Pair<Change, Clash?> =
        database.transactionResult { c ->
            val events = TeamEvents(DSL.using(c), notifier)
            events.replace(actor, eventId, input, cancelled) to events.clash
        }

    /** [delete] as one transaction with its notifications. */
    fun deleteAtomically(actor: UUID, eventId: UUID): Change =
        database.transactionResult { c -> TeamEvents(DSL.using(c), notifier).delete(actor, eventId) }

    /** Creates [starts] copies of [input] (the first and its weekly repeats) in one statement, or none. */
    fun create(actor: UUID, teamId: UUID, input: Input, starts: List<OffsetDateTime>): Created {
        val duration = Duration.between(input.startsAt, input.endsAt)
        if (input.venueId != null) {
            if (!venueExists(input.venueId)) return Created.UnknownVenue
            findClash(input.venueId, starts, duration, null)?.let { clash = it; return Created.VenueTaken(it) }
        }
        val ids = starts.map { UUID.randomUUID() }
        val lead = input.answersUntil?.let { Duration.between(it, input.startsAt) }
        // One statement: every copy is inserted exactly when the actor holds MANAGE_TEAMS for the team at that moment.
        val inserted = database.executeNamed(
            """INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at, location, notes, venue_id, answers_until)
               SELECT u.id::uuid, team.id, :kind, :title, u.starts::timestamptz, u.ends::timestamptz, :location, :notes, :venue::uuid,
                      u.starts::timestamptz - :lead::interval
               FROM unnest(:ids::text[], :starts::text[], :ends::text[]) AS u(id, starts, ends)
               JOIN teams team ON team.id = :team
               WHERE ${ActorSql.holdsTeamCapability("team.id", Capability.MANAGE_TEAMS, actor = ":actor")}""",
            "kind" to input.kind.name, "title" to input.title, "location" to input.location, "notes" to input.notes,
            "venue" to input.venueId?.toString(), "lead" to lead?.let { "${it.seconds} seconds" },
            "ids" to ids.map { it.toString() }.toTypedArray(), "starts" to starts.map { it.toString() }.toTypedArray(),
            "ends" to starts.map { it.plus(duration).toString() }.toTypedArray(), "team" to teamId, "actor" to actor)
        if (inserted == starts.size) return Created.Done(ids).also { notifier.eventsCreated(database, ids) }
        check(inserted == 0) { "Partial insert" }
        return if (teamExists(teamId)) Created.Denied else notFoundOrDenied(actor, Created.NotFound, Created.Denied)
    }

    fun replace(actor: UUID, eventId: UUID, input: Input, cancelled: Boolean): Change {
        if (input.venueId != null) {
            if (!venueExists(input.venueId)) return Change.UNKNOWN_VENUE
            if (!cancelled) findClash(input.venueId, listOf(input.startsAt), Duration.between(input.startsAt, input.endsAt), eventId)
                ?.let { clash = it; return Change.VENUE_TAKEN }
        }
        // The old row comes along so a notification says "changed" or "cancelled" only when something did change.
        val row = database.fetchOneNamed(
            """WITH old AS (SELECT * FROM team_events WHERE id = :event FOR NO KEY UPDATE)
               UPDATE team_events e SET kind = :kind, title = :title, starts_at = :startsAt::timestamptz, ends_at = :endsAt::timestamptz,
                   location = :location, notes = :notes, cancelled = :cancelled,
                   venue_id = :venue::uuid, answers_until = :answersUntil::timestamptz
               FROM old
               WHERE e.id = old.id AND ${ActorSql.holdsTeamCapability("e.team_id", Capability.MANAGE_TEAMS, actor = ":actor")}
               RETURNING (old.kind, old.title, old.starts_at, old.ends_at, old.location, old.notes, old.cancelled, old.venue_id, old.answers_until)
                         IS DISTINCT FROM (e.kind, e.title, e.starts_at, e.ends_at, e.location, e.notes, e.cancelled, e.venue_id, e.answers_until) AS changed,
                         old.cancelled AS was_cancelled""",
            "event" to eventId, "kind" to input.kind.name, "title" to input.title, "startsAt" to input.startsAt.toString(),
            "endsAt" to input.endsAt.toString(), "location" to input.location, "notes" to input.notes, "cancelled" to cancelled,
            "venue" to input.venueId?.toString(), "answersUntil" to input.answersUntil?.toString(), "actor" to actor) ?: return missing(eventId, actor)
        val wasCancelled = row.get("was_cancelled", Boolean::class.java)
        // Editing an event that stays cancelled tells nobody anything new.
        if (row.get("changed", Boolean::class.java) && !(cancelled && wasCancelled)) notifier.eventChanged(database, eventId, cancelled)
        return Change.DONE
    }

    fun delete(actor: UUID, eventId: UUID): Change {
        val deleted = database.fetchOne(
            """DELETE FROM team_events e USING teams t
               WHERE e.id = ? AND t.id = e.team_id AND ${ActorSql.holdsTeamCapability("e.team_id", Capability.MANAGE_TEAMS)}
               RETURNING e.team_id, t.name AS team_name, e.title, e.starts_at, e.ends_at, e.location, e.notes, e.cancelled""",
            eventId, actor) ?: return missing(eventId, actor)
        // A deleted event that was not already cancelled is reported as cancelled.
        if (!deleted.get("cancelled", Boolean::class.java)) notifier.eventCancelled(database, EventDetails.of(deleted))
        return Change.DONE
    }

    /** An unknown event is 404 only for a club-wide team holder; anyone else cannot tell it from a foreign one. */
    private fun missing(eventId: UUID, actor: UUID): Change = when {
        database.fetchOne("SELECT 1 FROM team_events WHERE id = ?", eventId) != null -> Change.DENIED
        else -> notFoundOrDenied(actor, Change.NOT_FOUND, Change.DENIED)
    }

    private fun venueExists(id: UUID) = database.fetchOne("SELECT 1 FROM venues WHERE id = ?", id) != null

    /**
     * The first event that is not cancelled and holds [venue] during one of the [starts] (each lasting [duration]),
     * other than [except]. The exclusion constraint of V40 still refuses a booking that slips in concurrently.
     */
    private fun findClash(venue: UUID, starts: List<OffsetDateTime>, duration: Duration, except: UUID?): Clash? = database.fetchOne(
        """SELECT t.name AS team_name, e.title, e.starts_at FROM team_events e JOIN teams t ON t.id = e.team_id
           JOIN unnest(?::text[]) AS u(starts) ON tstzrange(e.starts_at, e.ends_at) &&
                tstzrange(u.starts::timestamptz, u.starts::timestamptz + ?::interval)
           WHERE e.venue_id = ? AND NOT e.cancelled AND e.id IS DISTINCT FROM ?::uuid
           ORDER BY e.starts_at LIMIT 1""",
        starts.map { it.toString() }.toTypedArray(), "${duration.seconds} seconds", venue, except?.toString())?.let {
        Clash(it.get("team_name", String::class.java), it.get("title", String::class.java),
            it.get("starts_at", OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.UTC))
    }

    private fun teamExists(teamId: UUID) = database.fetchOne("SELECT 1 FROM teams WHERE id = ?", teamId) != null

    private fun holdsClubTeamCapability(actor: UUID): Boolean = ActorSql.seesEveryTeam(database, actor)

    private fun <T> notFoundOrDenied(actor: UUID, notFound: T, denied: T): T =
        if (holdsClubTeamCapability(actor)) notFound else denied

    private fun page(events: List<Event>) = Page(events.take(LIMIT), events.size > LIMIT)

    private fun event(row: Record) = Event(
        row.get("id", UUID::class.java), row.get("team_id", UUID::class.java), row.get("team_name", String::class.java),
        Kind.valueOf(row.get("kind", String::class.java)), row.get("title", String::class.java),
        row.get("starts_at", OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.UTC),
        row.get("ends_at", OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.UTC),
        row.get("location", String::class.java), row.get("notes", String::class.java),
        row.get("cancelled", Boolean::class.java),
        EventAttendance.Counts(row.get("yes_count", Int::class.java), row.get("no_count", Int::class.java),
            row.get("maybe_count", Int::class.java)),
        venueId = row.get("venue_id", UUID::class.java), venueName = row.get("venue_name", String::class.java),
        answersUntil = row.get("answers_until", OffsetDateTime::class.java)?.withOffsetSameInstant(ZoneOffset.UTC),
    )

    companion object {
        /** At most this many events per response; `truncated` says that a narrower range shows the rest. */
        const val LIMIT = 500
        const val MAX_COPIES = 52

        /**
         * The start of every copy [every] weeks apart (1.40.0; default weekly) from [start] up to and including the
         * local date [until] in [zone], keeping the local wall-clock time across daylight-saving changes. Null when
         * there would be more than [MAX_COPIES].
         */
        fun weeklyStarts(start: OffsetDateTime, until: LocalDate?, zone: ZoneId?, every: Long = 1): List<OffsetDateTime>? {
            if (until == null) return listOf(start)
            requireNotNull(zone)
            val local = start.atZoneSameInstant(zone)
            if (until < local.toLocalDate()) return null
            val starts = generateSequence(local) { it.plusWeeks(every) }
                .takeWhile { !it.toLocalDate().isAfter(until) }
                .take(MAX_COPIES + 1).map { it.toOffsetDateTime() }.toList()
            return starts.takeIf { it.size <= MAX_COPIES }
        }
    }
}

/**
 * Runs [block]; null when the database's double-booking rule refused it (SQLSTATE 23P01). That happens only when two
 * coaches book the same venue at the same moment, after both passed the clash check (security review 2026-11-26).
 */
internal suspend fun <T> venueRace(block: suspend () -> T): T? = try {
    block()
} catch (error: org.jooq.exception.DataAccessException) {
    if (error.sqlState() == "23P01") null else throw error
}
