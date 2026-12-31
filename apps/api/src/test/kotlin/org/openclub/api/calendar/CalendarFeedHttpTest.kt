package org.openclub.api.calendar

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.*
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

/** Calendar feeds (OpenAPI 1.17.0): one secret link per member, shown once, ending with revocation, archive or unlink. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CalendarFeedHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val team = UUID.randomUUID()
    private val otherTeam = UUID.randomUUID()
    private val kid = UUID.randomUUID()
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)
    private fun count(query: String, vararg args: Any): Int = sql { (it.fetchValue(query, *args) as Number).toInt() }

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { tx ->
            tx.insertClub(club, "Calendar HTTP Club", "calendar-http-$club")
            tx.execute("INSERT INTO teams (id, name) VALUES (?, ?), (?, ?)",
                team, "Calendar A ${team.toString().take(8)}", otherTeam, "Calendar B ${otherTeam.toString().take(8)}")
            // "player" plays in A; "guardian" has a child in B; "other" has no team; "stranger" has no member record.
            for (handle in listOf("player", "guardian", "other", "stranger")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                tx.insertAccount(account, "calendar-$account")
                if (handle == "stranger") continue
                memberOf[handle] = UUID.randomUUID().also {
                    tx.insertMember(it, handle, "Calendar", ADULT_BORN, accountId = account, email = "c@example.invalid", phone = "+41000000040")
                }
            }
            tx.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, memberOf.getValue("player"))
            tx.insertMember(kid, "Kiddo", "Calendar", CHILD_BORN)
            tx.execute("INSERT INTO member_team_assignments VALUES (?, ?)", otherTeam, kid)
            tx.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", kid, memberOf.getValue("guardian"))
            fun event(teamId: UUID, title: String, offset: String, notes: String?) = tx.execute(
                """INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at, notes)
                   VALUES (?, ?, 'TRAINING', ?, now() + ?::interval, now() + ?::interval + INTERVAL '90 minutes', ?)""",
                UUID.randomUUID(), teamId, title, offset, offset, notes)
            event(team, "Next week", "7 days", "Bring shoes")
            event(team, "Last month", "-60 days", null) // before the four-week window
            event(team, "Next year", "400 days", null) // after the six-month window
            // Just inside and just outside both ends of the window (28 days back, 183 ahead), so a wrong window fails.
            event(team, "Edge past in", "-27 days", null)
            event(team, "Edge past out", "-29 days", null)
            event(team, "Edge future in", "182 days", null)
            event(team, "Edge future out", "184 days", null)
            event(otherTeam, "Kids cup", "10 days", null)
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.deleteTeams(team, otherTeam)
                tx.deleteMembers(memberOf.values + kid)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String?, withCsrf: String? = csrf): HttpResponse =
        client.request(path) {
            this.method = method
            if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            if (method != HttpMethod.Get) {
                header(HttpHeaders.Origin, origin)
                if (withCsrf != null) header("X-CSRF-Token", withCsrf)
            }
        }

    private suspend fun ApplicationTestBuilder.create(handle: String): String {
        val response = send(HttpMethod.Post, "/api/v1/me/calendar-feed", handle)
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        val url = Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("url").jsonPrimitive.content
        assertTrue(url.startsWith("$origin/api/v1/calendar/"))
        return url.removePrefix(origin)
    }

    @Test
    fun aMemberCreatesAFeedWithTheirOwnAndTheirChildrensEvents() = app {
        val path = create("player")
        val secret = path.substringAfterLast('/')
        assertEquals(CalendarFeeds.digest(secret),
            sql { it.fetchValue("SELECT secret_hash FROM calendar_feeds WHERE member_id = ?", memberOf.getValue("player")) },
            "only the hash is stored")
        val status = Json.parseToJsonElement(send(HttpMethod.Get, "/api/v1/me/calendar-feed", "player").bodyAsText()).jsonObject
        assertTrue(status.getValue("active").jsonPrimitive.boolean)
        assertFalse(secret in status.toString(), "the link is shown only once")

        val feed = send(HttpMethod.Get, path, null)
        assertEquals(HttpStatusCode.OK, feed.status)
        assertTrue(feed.headers[HttpHeaders.ContentType]!!.startsWith("text/calendar"))
        assertEquals("private, no-store", feed.headers[HttpHeaders.CacheControl])
        val text = feed.bodyAsText()
        assertTrue("SUMMARY:Calendar A ${team.toString().take(8)}: Next week" in text)
        assertTrue("DESCRIPTION:Bring shoes" in text, "notes are included (owner decision)")
        assertFalse("Last month" in text || "Next year" in text, "only four weeks back to six months ahead")
        assertTrue("Edge past in" in text && "Edge future in" in text, "the whole window is in the feed")
        assertFalse("Edge past out" in text || "Edge future out" in text, "nothing beyond 28 days back or 183 ahead")
        assertFalse("Kids cup" in text, "another team's event is not in the player's feed")
        assertFalse("Calendar" in text.lines().filter { it.startsWith("DESCRIPTION") || it.startsWith("LOCATION") }.joinToString())

        val guardianFeed = send(HttpMethod.Get, create("guardian"), null).bodyAsText()
        assertTrue("Kids cup" in guardianFeed && "Next week" !in guardianFeed, "a guardian's feed has their child's events")
        assertFalse("Kiddo" in guardianFeed, "no names")
        val empty = send(HttpMethod.Get, create("other"), null).bodyAsText()
        assertFalse("BEGIN:VEVENT" in empty, "a member without a team gets an empty calendar")
    }

    @Test
    fun aChildWhoCameOfAgeLeavesTheGuardiansFeed() = app {
        val path = create("guardian")
        assertTrue("Kids cup" in send(HttpMethod.Get, path, null).bodyAsText(), "the child's event, while a minor")
        // As after a birthday: the guardianship row stays, but the child is no longer a minor (trigger off, as in
        // AbsenceHttpTest.kidBornOn); an adult needs contacts.
        fun kidBornOn(date: String, email: String?, phone: String?) = sql { tx ->
            tx.transaction { configuration ->
                val db = DSL.using(configuration)
                db.execute("ALTER TABLE members DISABLE TRIGGER members_end_guardianships")
                db.execute("UPDATE members SET date_of_birth = $date, email = ?, phone = ? WHERE id = ?", email, phone, kid)
                db.execute("ALTER TABLE members ENABLE TRIGGER members_end_guardianships")
            }
        }
        kidBornOn(ADULT_BORN, "kiddo@example.invalid", "+41000000041")
        try {
            assertEquals(1, count("SELECT count(*) FROM member_guardianships WHERE minor_member_id = ?", kid), "the row stays")
            assertFalse("Kids cup" in send(HttpMethod.Get, path, null).bodyAsText(), "a grown-up child's events leave the feed")
        } finally {
            kidBornOn(CHILD_BORN, null, null)
        }
    }

    @Test
    fun aFeedEndsWhenReplacedRevokedArchivedOrUnlinked() = app {
        val first = create("player")
        val second = create("player")
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Get, first, null).status, "a new link replaces the old one")
        assertEquals(HttpStatusCode.OK, send(HttpMethod.Get, second, null).status)
        assertEquals(1, count("SELECT COUNT(*) FROM calendar_feeds WHERE member_id = ?", memberOf.getValue("player")))

        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, "/api/v1/me/calendar-feed", "player").status)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Get, second, null).status)
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, "/api/v1/me/calendar-feed", "player").status, "revoking again")

        // Losing the verified identity stops the feed at once; the link itself goes when the login link changes.
        val third = create("player")
        val identities = sql { it.fetch("DELETE FROM account_identities WHERE account_id = ? RETURNING id, issuer, subject", accounts.getValue("player")) }
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Get, third, null).status)
        sql { tx -> identities.forEach {
            tx.execute("INSERT INTO account_identities (id, account_id, issuer, subject) VALUES (?, ?, ?, ?)",
                it.get(0), accounts.getValue("player"), it.get(1), it.get(2))
        } }
        assertEquals(HttpStatusCode.OK, send(HttpMethod.Get, third, null).status)
        sql { it.execute("UPDATE members SET account_id = NULL WHERE id = ?", memberOf.getValue("player")) }
        sql { it.execute("UPDATE members SET account_id = ? WHERE id = ?", accounts.getValue("player"), memberOf.getValue("player")) }
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Get, third, null).status, "unlinking deletes the feed for good")
        assertEquals(0, count("SELECT COUNT(*) FROM calendar_feeds WHERE member_id = ?", memberOf.getValue("player")))

        // Archiving (which needs the member out of every team and unlinked) ends the feed, and reactivating and
        // relinking does not revive it; the member is restored afterwards for the other tests.
        val fourth = create("player")
        val player = memberOf.getValue("player")
        val teams = sql { tx ->
            val left = tx.fetch("DELETE FROM member_team_assignments WHERE member_id = ? RETURNING team_id", player).map { it.get(0) }
            tx.execute("UPDATE members SET archived_at = now(), account_id = NULL WHERE id = ?", player)
            left
        }
        assertEquals(0, count("SELECT COUNT(*) FROM calendar_feeds WHERE member_id = ?", player), "archiving ends the feed")
        sql { tx ->
            tx.execute("UPDATE members SET archived_at = NULL, account_id = ? WHERE id = ?", accounts.getValue("player"), player)
            teams.forEach { tx.execute("INSERT INTO member_team_assignments (team_id, member_id) VALUES (?, ?)", it, player) }
        }
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Get, fourth, null).status, "reactivation does not revive it")
    }

    @Test
    fun refusalsRevealNothing() = app {
        val check = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) check += "$label: expected $status but was ${response.status}"
        }
        expect("status without session", send(HttpMethod.Get, "/api/v1/me/calendar-feed", null), HttpStatusCode.Unauthorized)
        expect("status without member", send(HttpMethod.Get, "/api/v1/me/calendar-feed", "stranger"), HttpStatusCode.Forbidden)
        expect("create without CSRF", send(HttpMethod.Post, "/api/v1/me/calendar-feed", "other", withCsrf = null), HttpStatusCode.Forbidden)
        expect("create without member", send(HttpMethod.Post, "/api/v1/me/calendar-feed", "stranger"), HttpStatusCode.Forbidden)
        expect("revoke without member", send(HttpMethod.Delete, "/api/v1/me/calendar-feed", "stranger"), HttpStatusCode.Forbidden)
        expect("unknown secret", send(HttpMethod.Get, "/api/v1/calendar/${CalendarFeeds.newSecret()}", null), HttpStatusCode.NotFound)
        expect("malformed secret", send(HttpMethod.Get, "/api/v1/calendar/short", null), HttpStatusCode.NotFound)
        expect("hash instead of secret", send(HttpMethod.Get, "/api/v1/calendar/${"a".repeat(64)}", null), HttpStatusCode.NotFound)
        assertTrue(check.isEmpty(), check.joinToString("\n", "\n"))
        val unknown = send(HttpMethod.Get, "/api/v1/calendar/${CalendarFeeds.newSecret()}", null)
        assertEquals("""{"code":"not_found"}""", unknown.bodyAsText())
        assertEquals("private, no-store", unknown.headers[HttpHeaders.CacheControl])
    }
}
