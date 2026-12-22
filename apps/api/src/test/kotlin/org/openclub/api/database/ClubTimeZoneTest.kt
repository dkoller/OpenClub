package org.openclub.api.database

import kotlinx.coroutines.runBlocking
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.openclub.api.support.ADULT_BORN
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertMember
import java.util.UUID

/**
 * OPENCLUB_TIME_ZONE (since 2026-11-27 everywhere, not only emails and absences): the setting is read and checked, and
 * the database's day calculations follow it rather than a fixed Europe/Zurich.
 */
class ClubTimeZoneTest {
    @Test
    fun readsTheSettingWithEuropeZurichAsDefault() {
        assertEquals("Europe/Zurich", DatabaseRuntime.clubTimeZone(emptyMap()))
        assertEquals("Europe/Zurich", DatabaseRuntime.clubTimeZone(mapOf("OPENCLUB_TIME_ZONE" to " ")))
        assertEquals("America/New_York", DatabaseRuntime.clubTimeZone(mapOf("OPENCLUB_TIME_ZONE" to "America/New_York")))
        for (bad in listOf("UTC+1", "Europe/Nowhere", "Europe/Zurich; DROP")) {
            assertThrows(Exception::class.java, { DatabaseRuntime.clubTimeZone(mapOf("OPENCLUB_TIME_ZONE" to bad)) }, bad)
        }
    }

    /** Ages, end dates and retention use CURRENT_DATE: it must be the club's day, not the server's. */
    @Test
    fun todayIsTheClubsDayInSqlAndInKotlin() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        // 25 hours apart, so at any moment at least one of them has another date than the server.
        for (zone in listOf("Pacific/Kiritimati", "Pacific/Pago_Pago")) {
            requireNotNull(DatabaseRuntime.openIfConfigured(env + ("OPENCLUB_TIME_ZONE" to zone))).use { database ->
                val today = java.time.LocalDate.now(java.time.ZoneId.of(zone))
                assertEquals(today, runBlocking { database.onDatabaseThread { java.time.LocalDate.parse(it.fetchValue("SELECT CURRENT_DATE::text") as String) } }, zone)
                assertEquals(today, runBlocking { database.onDatabaseThread { it.clubToday() } }, zone)
                assertEquals(today, database.today(), zone)
            }
        }
    }

    /** An event at 23:30 UTC is the next day in Zurich but the same day in New York; an absence counts on its local day. */
    @Test
    fun anAbsenceCountsOnTheEventsDayInTheClubsTimeZone() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        val database = requireNotNull(DatabaseRuntime.openIfConfigured(env))
        val club = UUID.randomUUID()
        val team = UUID.randomUUID()
        val member = UUID.randomUUID()
        val event = UUID.randomUUID()
        try {
            runBlocking {
                database.onDatabaseThread { db ->
                    // Member fields are checked against the club's settings, so the club comes first.
                    db.insertClub(club, "Zone Club", "zone-$club")
                    db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Zone ${team.toString().take(8)}")
                    db.insertMember(member, "Zone", "Test", ADULT_BORN, email = "z@example.invalid", phone = "+41000000071")
                    db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, member)
                    db.execute("""INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
                                  VALUES (?, ?, 'TRAINING', 'Late', TIMESTAMPTZ '2030-06-10 23:30Z', TIMESTAMPTZ '2030-06-11 00:30Z')""", event, team)
                    // Absent on 11 June: the event's day in Zurich (01:30 on 11 June), not in New York (19:30 on 10 June).
                    db.execute("INSERT INTO member_absences (id, member_id, from_date, to_date) VALUES (?, ?, DATE '2030-06-11', DATE '2030-06-11')",
                        UUID.randomUUID(), member)
                    fun implied(zone: String): Int = db.transactionResult { c ->
                        val tx = DSL.using(c)
                        tx.execute("SELECT set_config('openclub.time_zone', ?, true)", zone)
                        // Kotlin reads the same setting (helper season, presence export).
                        assertEquals(zone, tx.clubZone().id)
                        (tx.fetchValue("SELECT count(*) FROM effective_attendance WHERE event_id = ? AND member_id = ?", event, member) as Number).toInt()
                    }
                    assertEquals(1, implied("Europe/Zurich"))
                    assertEquals(0, implied("America/New_York"))
                }
            }
        } finally {
            runBlocking {
                database.onDatabaseThread { db ->
                    db.deleteTeams(team)
                    db.deleteMembers(member)
                    db.deleteClub(club)
                }
            }
            database.close()
        }
    }
}
