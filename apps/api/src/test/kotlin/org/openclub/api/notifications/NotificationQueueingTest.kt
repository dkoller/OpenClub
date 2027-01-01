package org.openclub.api.notifications

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.openclub.api.support.sql
import org.openclub.api.teams.TeamEvents
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** Who gets a message when events, announcements and shifts are written (OpenAPI 1.19.0): the team, the guardians, only those who want it. */
internal class NotificationQueueingTest : NotificationsFixture() {
    @Test
    fun newEventsReachTheTeamAndGuardiansWhoWantThem() {
        val created = tx { TeamEvents(it, notifier).create(accounts.getValue("manager"), team, input("Notify training"), listOf(start, start.plusWeeks(1))) }
        assertTrue(created is TeamEvents.Created.Done)
        val mails = outbox()
        assertEquals(listOf("guardian", "player"), mails.map { it[0] },
            "not the member who turned it off, not one without a sign-in, not another team, not the manager outside the team")
        assertTrue(mails.all { it[1] == "NEW_EVENTS" })
        val guardian = mails.first { it[0] == "guardian" }
        assertTrue(guardian[2].endsWith("] New: Notify A ${team.toString().take(8)} – Notify training (2)"), guardian[2])
        assertTrue("Hall 3" in guardian[3] && "Bring water" in guardian[3] && origin in guardian[3])
        assertTrue(mails.first { it[0] == "player" }[2].contains("] Neu: "), "German by default")
        assertFalse(mails.any { "Kiddo" in it[3] || "player Notify" in it[3] }, "no members' names")
        tx { db -> TeamEvents(db).create(accounts.getValue("manager"), team, input("Notify silent"), listOf(start)) }
        assertEquals(2, outbox().size, "without a notifier nothing is queued")
        sql { it.execute("DELETE FROM team_events WHERE team_id = ?", team) }
    }

    @Test
    fun changesCancellationsAndDeletionsAreReportedOnce() {
        val id = (tx { TeamEvents(it, notifier).create(accounts.getValue("manager"), team, input("Notify match"), listOf(start)) }
            as TeamEvents.Created.Done).ids.single()
        sql { it.execute("DELETE FROM email_outbox WHERE member_id = ANY(?::uuid[])", memberOf.values.toTypedArray()) }
        fun replace(title: String, cancelled: Boolean) = tx { TeamEvents(it, notifier).replace(accounts.getValue("manager"), id, input(title), cancelled) }
        fun kinds() = outbox().filter { it[0] == "player" }.map { it[1] }

        replace("Notify match", false)
        assertEquals(emptyList<String>(), kinds(), "saving without a change sends nothing")
        replace("Notify match moved", false)
        assertEquals(listOf("EVENT_CHANGED"), kinds())
        replace("Notify match moved", true)
        replace("Notify match moved again", true)
        assertEquals(listOf("EVENT_CANCELLED", "EVENT_CHANGED"), kinds().sorted(), "editing a cancelled event stays silent")
        assertEquals(TeamEvents.Change.DENIED, tx { TeamEvents(it, notifier).replace(accounts.getValue("player"), id, input("x"), false) })
        assertEquals(2, kinds().size, "a refused change queues nothing")
        tx { TeamEvents(it, notifier).delete(accounts.getValue("manager"), id) }
        assertEquals(2, kinds().size, "deleting an already cancelled event stays silent")

        val other = (tx { TeamEvents(it, notifier).create(accounts.getValue("manager"), team, input("Notify friendly"), listOf(start)) }
            as TeamEvents.Created.Done).ids.single()
        sql { it.execute("DELETE FROM email_outbox WHERE member_id = ANY(?::uuid[])", memberOf.values.toTypedArray()) }
        tx { TeamEvents(it, notifier).delete(accounts.getValue("manager"), other) }
        val deletion = outbox()
        assertEquals(listOf("EVENT_CANCELLED"), deletion.filter { it[0] == "player" }.map { it[1] }, "a deletion is reported once")
        val cancelled = deletion.single { it[0] == "guardian" }
        assertEquals("EVENT_CANCELLED", cancelled[1])
        assertTrue("This event is cancelled." in cancelled[3] && "Notify friendly" in cancelled[2])
    }

    @Test
    fun clubWideAnnouncementsReachEveryoneWhoWantsThem() {
        val id = UUID.randomUUID()
        tx { db ->
            db.execute("INSERT INTO announcements (id, title, body, show_until) VALUES (?, 'Notify assembly', 'Friday 20:00', CURRENT_DATE + 10)", id)
            notifier.announcementPosted(db, id)
        }
        assertEquals(listOf("guardian", "manager", "outsider", "player"), outbox().map { it[0] })
        assertTrue(outbox().all { it[1] == "ANNOUNCEMENT" && "Friday 20:00" in it[3] })
    }

    @Test
    fun teamAnnouncementsReachTheTeamAndItsChildrensGuardians() {
        val id = UUID.randomUUID()
        tx { db ->
            db.execute("INSERT INTO announcements (id, team_id, title, body, show_until) VALUES (?, ?, 'Notify kit', 'New shirts', CURRENT_DATE + 10)", id, team)
            notifier.announcementPosted(db, id)
        }
        // Not the other team's outsider, not quiet (switched off), not unlinked (no sign-in), not the unassigned manager.
        assertEquals(listOf("guardian", "player"), outbox().map { it[0] })
        assertTrue(outbox().all { it[1] == "ANNOUNCEMENT" && "New shirts" in it[3] })
    }

    @Test
    fun shiftRemindersGoOnceToTheVolunteerOrTheChildsGuardian() {
        val event = UUID.randomUUID()
        val shift = UUID.randomUUID()
        val nearly = UUID.randomUUID()
        val later = UUID.randomUUID()
        val off = UUID.randomUUID()
        val soon = OffsetDateTime.now(ZoneOffset.UTC).plusHours(3).withNano(0)
        sql { db ->
            db.execute("""INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
                          VALUES (?, ?, 'MATCH', 'Notify cup', ?::timestamptz, ?::timestamptz)""", event, team, soon.toString(), soon.plusHours(3).toString())
            db.execute("""INSERT INTO event_shifts (id, event_id, title, starts_at, ends_at, needed)
                          VALUES (?, ?, 'Bar', ?::timestamptz, ?::timestamptz, 5)""", shift, event, soon.toString(), soon.plusHours(1).toString())
            for (member in listOf(kid, memberOf.getValue("player"), memberOf.getValue("quiet")))
                db.execute("INSERT INTO shift_volunteers (shift_id, member_id) VALUES (?, ?)", shift, member)
            // The player is reminded of a shift 23 hours ahead, not yet of one 25 hours ahead, never of a cancelled event's.
            for ((other, start, cancelled) in listOf(Triple(nearly, soon.plusHours(20), false), Triple(later, soon.plusHours(22), false), Triple(off, soon, true))) {
                val otherShift = UUID.randomUUID()
                db.execute("""INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at, cancelled)
                              VALUES (?, ?, 'MATCH', 'Notify cup', ?::timestamptz, ?::timestamptz, ?)""", other, team, start.toString(), start.plusHours(3).toString(), cancelled)
                db.execute("""INSERT INTO event_shifts (id, event_id, title, starts_at, ends_at, needed)
                              VALUES (?, ?, 'Bar', ?::timestamptz, ?::timestamptz, 5)""", otherShift, other, start.toString(), start.plusHours(1).toString())
                db.execute("INSERT INTO shift_volunteers (shift_id, member_id) VALUES (?, ?)", otherShift, memberOf.getValue("player"))
            }
        }
        try {
            assertTrue(tx { notifier.reminders.queueShiftReminders(it) } >= 4)
            val mails = outbox()
            assertEquals(listOf("guardian", "player", "player"), mails.map { it[0] }.sorted(),
                "the kid's guardian, and the player for 3 and 23 hours ahead; quiet turned reminders off; not 25 hours ahead, not cancelled")
            assertTrue(mails.first { it[0] == "guardian" }[3].startsWith("For: Kiddo\n"), "a guardian learns whom it is for")
            assertFalse("For:" in mails.first { it[0] == "player" }[3] || "Für:" in mails.first { it[0] == "player" }[3])
            tx { notifier.reminders.queueShiftReminders(it) }
            assertEquals(3, outbox().size, "once per sign-up")
        } finally {
            sql { it.execute("DELETE FROM team_events WHERE id = ANY(?::uuid[])", arrayOf(event, nearly, later, off)) }
        }
    }
}
