package org.openclub.api

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.support.ADULT_BORN
import org.openclub.api.support.CHILD_BORN
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import org.openclub.api.support.testApp
import java.util.UUID

/**
 * The constitution's privacy principle across every read that names people (specs 006, 007, 010, 017): a minor
 * appears as first name and surname initial, and never with their full surname, email, phone or birth date, on the
 * answer list, the attendance statistics, helper shifts, rides, the match squad, recorded presence and the public list.
 * One minor takes part in all of them, so a new read that forgets the rule shows up here.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PrivacyInvariantsHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val team = UUID.randomUUID()
    private val event = UUID.randomUUID()
    private val shift = UUID.randomUUID()
    private val ride = UUID.randomUUID()
    private val minor = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val sessions = FakeSessions(accounts, csrf)
    private lateinit var minorBorn: String

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        database.sql { tx ->
            tx.insertClub(club, "Privacy Club", "privacy-$club")
            tx.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Privacy team ${team.toString().take(8)}")
            for ((index, handle) in listOf("manager", "viewer", "teammate", "guardian").withIndex()) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                tx.insertAccount(account, "privacy-$account")
                memberOf[handle] = UUID.randomUUID().also {
                    tx.insertMember(it, handle, "Grownup", ADULT_BORN, accountId = account,
                        email = "$handle@example.invalid", phone = "+4179000001$index")
                }
            }
            tx.insertMember(minor, "Mina", "Minorson", CHILD_BORN, email = "mina@example.invalid", phone = "+41790000077")
            minorBorn = tx.fetchValue("SELECT date_of_birth::text FROM members WHERE id = ?", minor) as String
            tx.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')", team, memberOf.getValue("manager"))
            tx.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'VIEW_TEAMS')", team, memberOf.getValue("viewer"))
            tx.execute("INSERT INTO member_team_assignments VALUES (?, ?), (?, ?)", team, memberOf.getValue("teammate"), team, minor)
            tx.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", minor, memberOf.getValue("guardian"))
            // A match that started an hour ago, so presence can be recorded; the minor takes part in everything.
            tx.execute("""INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
                          VALUES (?, ?, 'MATCH', 'Privacy match', now() - INTERVAL '1 hour', now() + INTERVAL '1 hour')""", event, team)
            tx.execute("INSERT INTO event_attendance (event_id, member_id, response) VALUES (?, ?, 'YES')", event, minor)
            tx.execute("""INSERT INTO event_shifts (id, event_id, title, starts_at, ends_at, needed)
                          VALUES (?, ?, 'Kiosk', now() - INTERVAL '1 hour', now(), 2)""", shift, event)
            tx.execute("INSERT INTO shift_volunteers (shift_id, member_id) VALUES (?, ?)", shift, minor)
            tx.execute("""INSERT INTO event_rides (id, event_id, driver_member_id, direction, seats, meeting_point, departs_at)
                          VALUES (?, ?, ?, 'THERE', 3, 'Station', now() - INTERVAL '2 hours')""", ride, event, memberOf.getValue("teammate"))
            tx.execute("INSERT INTO ride_passengers (ride_id, member_id, booked_by) VALUES (?, ?, ?)", ride, minor, memberOf.getValue("guardian"))
            tx.execute("INSERT INTO event_squads (event_id) VALUES (?)", event)
            tx.execute("INSERT INTO squad_members (event_id, member_id) VALUES (?, ?)", event, minor)
            tx.execute("INSERT INTO event_presence (event_id, member_id, role) VALUES (?, ?, 'PARTICIPANT')", event, minor)
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        db.sql { tx ->
            tx.deleteTeams(team)
            tx.execute("DELETE FROM audit_events WHERE target_member_id = ANY(?::uuid[])", (memberOf.values + minor).toTypedArray())
            tx.deleteMembers(memberOf.values + minor)
            tx.deleteAccounts(accounts.values)
            tx.deleteClub(club)
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.read(path: String, handle: String?): String {
        val response = client.get(path) { if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle") }
        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.OK, response.status, "$path as $handle: $body")
        return body
    }

    @Test
    fun aMinorAppearsByFirstNameAndInitialOnEveryReadThatNamesPeople() = app {
        val reads = listOf(
            "/api/v1/events/$event/attendance" to "viewer",
            "/api/v1/teams/$team/attendance-statistics" to "viewer",
            "/api/v1/events/$event/shifts" to "teammate",
            "/api/v1/events/$event/rides" to "teammate",
            "/api/v1/events/$event/squad" to "manager",
            "/api/v1/events/$event/presence" to "manager",
            "/api/v1/public/members" to null,
        )
        val failures = mutableListOf<String>()
        for ((path, handle) in reads) {
            val body = read(path, handle)
            if ("Mina M." !in body) failures += "$path as $handle does not name the minor as 'Mina M.'"
            for (secret in listOf("Minorson", "mina@example.invalid", "+41790000077", minorBorn)) {
                if (secret in body) failures += "$path as $handle reveals '$secret'"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
    }

    @Test
    fun aMinorsContactsReachOnlyTheirGuardianAmongTheseReaders() = app {
        // Contacts only for explicitly granted roles (ADR-0007): of these readers only the guardian reads the minor's
        // contacts (the child's page under My children); the team's viewer, a teammate and the driver do not, not even through the rides.
        val guardian = read("/api/v1/me/dependents/$minor", "guardian")
        assertTrue("mina@example.invalid" in guardian && "+41790000077" in guardian, "the guardian reads the child's contacts")
        val failures = mutableListOf<String>()
        for ((path, handle) in listOf(
            "/api/v1/events/$event/rides" to "teammate",
            "/api/v1/events/$event/attendance" to "viewer",
            "/api/v1/me/events/$event" to "teammate",
        )) {
            val body = read(path, handle)
            for (secret in listOf("mina@example.invalid", "+41790000077")) {
                if (secret in body) failures += "$path as $handle reveals '$secret'"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
    }
}
