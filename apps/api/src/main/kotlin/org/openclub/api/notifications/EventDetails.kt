package org.openclub.api.notifications

import org.jooq.DSLContext
import org.jooq.Record
import java.time.OffsetDateTime
import java.util.UUID

/** What an email says about one event; kept for deleted events too. */
internal data class EventDetails(
    val teamId: UUID, val teamName: String, val title: String, val startsAt: OffsetDateTime,
    val endsAt: OffsetDateTime, val location: String?, val notes: String?,
) {
    companion object {
        /** From a row with `team_id`, `team_name` and the event's own columns. */
        fun of(row: Record) = EventDetails(
            row.get("team_id", UUID::class.java), row.get("team_name", String::class.java), row.get("title", String::class.java),
            row.get("starts_at", OffsetDateTime::class.java), row.get("ends_at", OffsetDateTime::class.java),
            row.get("location", String::class.java), row.get("notes", String::class.java),
        )

        fun find(db: DSLContext, id: UUID): EventDetails? = find(db, listOf(id)).firstOrNull()

        /** The events with these [ids], the earliest first. */
        fun find(db: DSLContext, ids: List<UUID>): List<EventDetails> = db.fetch(
            """SELECT e.team_id, t.name AS team_name, e.title, e.starts_at, e.ends_at, e.location, e.notes
               FROM team_events e JOIN teams t ON t.id = e.team_id
               WHERE e.id = ANY(?::uuid[]) ORDER BY e.starts_at, e.id""", ids.toTypedArray()).map(::of)
    }
}
