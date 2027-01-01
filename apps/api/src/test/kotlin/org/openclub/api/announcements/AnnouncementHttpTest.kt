package org.openclub.api.announcements

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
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
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import org.openclub.api.support.testApp
import java.util.UUID

/** Announcements (OpenAPI 1.14.0): who posts where, and who sees what. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnnouncementHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val teamA = UUID.randomUUID()
    private val teamB = UUID.randomUUID()
    private val kid = UUID.randomUUID()
    private val tag = "Ann" + UUID.randomUUID().toString().take(6)
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { tx ->
            tx.insertClub(club, "Announcement HTTP Club", "announcement-http-$club")
            tx.execute("INSERT INTO teams (id, name) VALUES (?, ?), (?, ?)", teamA, "$tag A", teamB, "$tag B")
            for (handle in listOf("board", "coach", "player", "guardian", "plain", "stranger")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                tx.insertAccount(account, "ann-$account")
                if (handle == "stranger") continue
                memberOf[handle] = UUID.randomUUID().also {
                    tx.insertMember(it, handle, tag, ADULT_BORN, accountId = account, email = "n@example.invalid", phone = "+41000000050")
                }
            }
            tx.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, 'POST_ANNOUNCEMENTS')", memberOf.getValue("board"))
            tx.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')", teamA, memberOf.getValue("coach"))
            tx.execute("INSERT INTO member_team_assignments VALUES (?, ?)", teamA, memberOf.getValue("player"))
            tx.insertMember(kid, "Kiddo", tag, "DATE '2016-02-03'")
            tx.execute("INSERT INTO member_team_assignments VALUES (?, ?)", teamB, kid)
            tx.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", kid, memberOf.getValue("guardian"))
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM announcements WHERE title LIKE ?", "$tag%")
                tx.deleteTeams(teamA, teamB)
                tx.execute("DELETE FROM members WHERE last_name = ?", tag)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.send(
        method: HttpMethod, path: String, handle: String?, body: String? = null,
        withOrigin: String? = origin, withCsrf: String? = csrf,
    ): HttpResponse = client.request(path) {
        this.method = method
        if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
        if (method != HttpMethod.Get) {
            if (withOrigin != null) header(HttpHeaders.Origin, withOrigin)
            if (withCsrf != null) header("X-CSRF-Token", withCsrf)
        }
        if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
    }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

    private class Check { val failures = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) failures += "$label: expected $status but was ${response.status}"
            if (response.headers[HttpHeaders.CacheControl] != "no-store") failures += "$label: missing no-store"
        }
        fun done() = assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
    }

    private fun post(team: UUID?, title: String, extra: String = "") =
        """{"teamId":${team?.let { "\"$it\"" } ?: "null"},"title":"$tag $title","body":"Line one\nLine two"$extra}"""

    private suspend fun ApplicationTestBuilder.create(handle: String, team: UUID?, title: String): String {
        val response = send(HttpMethod.Post, "/api/v1/announcements", handle, post(team, title))
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return response.json().getValue("id").jsonPrimitive.content
    }

    private suspend fun ApplicationTestBuilder.titles(handle: String) =
        send(HttpMethod.Get, "/api/v1/me/announcements", handle).json().getValue("items").jsonArray
            .map { it.jsonObject.getValue("title").jsonPrimitive.content }.filter { it.startsWith(tag) }.map { it.removePrefix("$tag ") }

    @Test
    fun theBoardPostsClubWideCoachesTheirTeamAndEveryoneSeesTheirOwn() = app {
        sql { it.execute("DELETE FROM announcements WHERE title LIKE ?", "$tag%") }
        val check = Check()
        check.expect("no session", send(HttpMethod.Post, "/api/v1/announcements", null, post(null, "x")), HttpStatusCode.Unauthorized)
        check.expect("wrong origin", send(HttpMethod.Post, "/api/v1/announcements", "board", post(null, "x"), withOrigin = "https://evil.example.invalid"), HttpStatusCode.Forbidden)
        check.expect("player, bad body", send(HttpMethod.Post, "/api/v1/announcements", "player", "[]"), HttpStatusCode.Forbidden)
        for ((label, body) in listOf(
            "no teamId key" to """{"title":"$tag x","body":"y"}""",
            "blank title" to """{"teamId":null,"title":"  ","body":"y"}""",
            "blank text" to """{"teamId":null,"title":"$tag x","body":" \n "}""",
            "long body" to """{"teamId":null,"title":"$tag x","body":"${"y".repeat(5001)}"}""",
            "past date" to post(null, "x", ""","showUntil":"2000-01-01""""),
            "yesterday" to post(null, "x", ""","showUntil":"${java.time.LocalDate.now().minusDays(1)}""""),
            "too far" to post(null, "x", ""","showUntil":"${java.time.LocalDate.now().plusYears(2)}""""),
            "a year and a day" to post(null, "x", ""","showUntil":"${java.time.LocalDate.now().plusYears(1).plusDays(1)}""""),
            "201-character title" to """{"teamId":null,"title":"${"t".repeat(201)}","body":"y"}""",
            "extra key" to post(null, "x", ""","pinned":true"""),
        )) check.expect(label, send(HttpMethod.Post, "/api/v1/announcements", "board", body), HttpStatusCode.BadRequest)
        check.expect("coach club-wide", send(HttpMethod.Post, "/api/v1/announcements", "coach", post(null, "x")), HttpStatusCode.Forbidden)
        check.expect("coach other team", send(HttpMethod.Post, "/api/v1/announcements", "coach", post(teamB, "x")), HttpStatusCode.Forbidden)
        check.expect("board for a team", send(HttpMethod.Post, "/api/v1/announcements", "board", post(teamA, "x")), HttpStatusCode.Forbidden)
        // A team-scoped coach cannot tell an unknown team from a foreign one.
        check.expect("unknown team", send(HttpMethod.Post, "/api/v1/announcements", "coach", post(UUID.randomUUID(), "x")), HttpStatusCode.Forbidden)
        check.done()
        assertEquals(0, sql { (it.fetchValue("SELECT COUNT(*) FROM announcements WHERE title LIKE ?", "$tag%") as Number).toInt() })

        val long = send(HttpMethod.Post, "/api/v1/announcements", "board",
            """{"teamId":null,"title":"$tag Long","body":"${"ä".repeat(5000)}\n"}""")
        assertEquals(HttpStatusCode.Created, long.status, "5,000 characters with umlauts fit")
        sql { it.execute("DELETE FROM announcements WHERE title = ?", "$tag Long") }
        // Just inside each limit: a 200-character title, 5,000 characters of text, shown until today or a year ahead.
        for ((label, body) in listOf(
            "200-character title" to """{"teamId":null,"title":"${"t".repeat(200)}","body":"y"}""",
            "5,000 characters" to """{"teamId":null,"title":"$tag Edge","body":"${"y".repeat(5000)}"}""",
            "until today" to post(null, "Edge", ""","showUntil":"${java.time.LocalDate.now()}""""),
            "until a year ahead" to post(null, "Edge", ""","showUntil":"${java.time.LocalDate.now().plusYears(1)}""""),
        )) {
            val edge = send(HttpMethod.Post, "/api/v1/announcements", "board", body)
            assertEquals(HttpStatusCode.Created, edge.status, label)
            val created = edge.json().getValue("id").jsonPrimitive.content
            sql { it.execute("DELETE FROM announcements WHERE id = ?::uuid", created) }
        }
        val clubWide = create("board", null, "Club")
        val teamPost = create("coach", teamA, "Team A")
        sql { it.execute("INSERT INTO announcements (id, team_id, title, body, show_until) VALUES (?, ?, ?, 'x', current_date)", UUID.randomUUID(), teamB, "$tag Team B") }
        sql { it.execute("INSERT INTO announcements (id, team_id, title, body, show_until) VALUES (?, NULL, ?, 'x', current_date - 1)", UUID.randomUUID(), "$tag Expired") }

        assertEquals(setOf("Club", "Team A"), titles("player").toSet())
        assertEquals(setOf("Club", "Team B"), titles("guardian").toSet(), "a guardian sees the child's team")
        assertEquals(setOf("Club"), titles("plain").toSet())
        assertEquals(setOf("Club", "Team A"), titles("coach").toSet(), "a coach sees the team they manage")
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/me/announcements", "stranger").status)

        val coachView = send(HttpMethod.Get, "/api/v1/me/announcements", "coach").json()
        val manageable = coachView.getValue("items").jsonArray.map { it.jsonObject }.associate {
            it.getValue("title").jsonPrimitive.content.removePrefix("$tag ") to it.getValue("canManage").jsonPrimitive.content.toBoolean() }
        assertEquals(mapOf("Club" to false, "Team A" to true), manageable.filterKeys { it in setOf("Club", "Team A") })
        assertEquals(listOf(teamA.toString()), coachView.getValue("audiences").jsonArray.map { it.jsonObject.getValue("teamId").jsonPrimitive.content })
        assertEquals(JsonNull, send(HttpMethod.Get, "/api/v1/me/announcements", "board").json()
            .getValue("audiences").jsonArray.single().jsonObject.getValue("teamId"))
        assertEquals(0, send(HttpMethod.Get, "/api/v1/me/announcements", "player").json().getValue("audiences").jsonArray.size)
        val item = send(HttpMethod.Get, "/api/v1/me/announcements", "player").json().getValue("items").jsonArray.map { it.jsonObject }
            .single { it.getValue("id").jsonPrimitive.content == teamPost }
        assertEquals(setOf("id", "teamId", "teamName", "title", "body", "showUntil", "createdAt", "canManage"), item.keys)
        assertEquals("Line one\nLine two", item.getValue("body").jsonPrimitive.content)
        // Posted without a date, it is shown for 60 days.
        assertEquals(java.time.LocalDate.now().plusDays(60).toString(), item.getValue("showUntil").jsonPrimitive.content)

        val edit = """{"title":"$tag Team A edited","body":"New"}"""
        val check2 = Check()
        check2.expect("coach edits club post", send(HttpMethod.Put, "/api/v1/announcements/$clubWide", "coach", edit), HttpStatusCode.Forbidden)
        check2.expect("board edits team post", send(HttpMethod.Put, "/api/v1/announcements/$teamPost", "board", edit), HttpStatusCode.Forbidden)
        check2.expect("unknown, team-scoped", send(HttpMethod.Put, "/api/v1/announcements/${UUID.randomUUID()}", "coach", edit), HttpStatusCode.Forbidden)
        check2.expect("unknown, club-wide", send(HttpMethod.Put, "/api/v1/announcements/${UUID.randomUUID()}", "board", edit), HttpStatusCode.NotFound)
        check2.expect("bad id", send(HttpMethod.Delete, "/api/v1/announcements/x", "coach"), HttpStatusCode.BadRequest)
        check2.expect("coach edits own team", send(HttpMethod.Put, "/api/v1/announcements/$teamPost", "coach", edit), HttpStatusCode.NoContent)
        check2.expect("board deletes club post", send(HttpMethod.Delete, "/api/v1/announcements/$clubWide", "board"), HttpStatusCode.NoContent)
        check2.expect("deleted again", send(HttpMethod.Delete, "/api/v1/announcements/$clubWide", "board"), HttpStatusCode.NotFound)
        check2.done()
        assertEquals(setOf("Team A edited"), titles("player").toSet())

        // A revoked grant takes effect at once.
        sql { it.execute("DELETE FROM team_capability_grants WHERE member_id = ?", memberOf.getValue("coach")) }
        try {
            assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Delete, "/api/v1/announcements/$teamPost", "coach").status)
        } finally {
            sql { it.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')", teamA, memberOf.getValue("coach")) }
        }
    }

    @Test
    fun atMostTheHundredNewestAreListed() = app {
        // 101 club-wide posts, newer than anything else in the database: the 100 newest are listed, the oldest is not.
        sql { db -> for (n in 0..100) db.execute(
            """INSERT INTO announcements (id, title, body, show_until, created_at)
               VALUES (?, ?, 'x', current_date, now() + make_interval(days => 1, secs => ?))""", UUID.randomUUID(), "$tag Many $n", n) }
        try {
            val listed = titles("plain")
            assertEquals(100, listed.size)
            assertFalse("Many 0" in listed, "the oldest of 101 is cut off")
            assertTrue("Many 1" in listed && "Many 100" in listed, "the 100th newest is still listed")
        } finally {
            sql { it.execute("DELETE FROM announcements WHERE title LIKE ?", "$tag Many %") }
        }
    }

    /** Moves the kid's birth date with the birth-date trigger off, as on a real birthday: the guardianship row stays. */
    private fun kidBornOn(date: String, email: String? = null, phone: String? = null) = sql { tx ->
        tx.transaction { configuration ->
            val db = DSL.using(configuration)
            db.execute("ALTER TABLE members DISABLE TRIGGER members_end_guardianships")
            // An adult needs contacts; the restored minor gets back the none it was created with.
            db.execute("UPDATE members SET date_of_birth = $date, email = ?, phone = ? WHERE id = ?", email, phone, kid)
            db.execute("ALTER TABLE members ENABLE TRIGGER members_end_guardianships")
        }
    }

    @Test
    fun aGuardianSeesAChildsTeamOnlyWhileTheChildIsAMinor() = app {
        sql { it.execute("INSERT INTO announcements (id, team_id, title, body, show_until) VALUES (?, ?, ?, 'x', current_date)", UUID.randomUUID(), teamB, "$tag Kids") }
        try {
            assertTrue("Kids" in titles("guardian"), "the child's team, while the child is a minor")
            kidBornOn(ADULT_BORN, "kid@example.invalid", "+41000000051")
            assertEquals(1, sql { (it.fetchValue("SELECT count(*) FROM member_guardianships WHERE minor_member_id = ?", kid) as Number).toInt() },
                "the row stays, as after a birthday")
            assertFalse("Kids" in titles("guardian"), "a child who came of age no longer brings their team's announcements")
        } finally {
            kidBornOn("DATE '2016-02-03'")
            sql { it.execute("DELETE FROM announcements WHERE title = ?", "$tag Kids") }
        }
    }

    @Test
    fun theTitleHasNoControlCharactersAndTheTextOnlyLineBreaksAndTabs() = app {
        val check = Check()
        for ((label, body) in listOf(
            "tab in the title" to """{"teamId":null,"title":"$tag a\tb","body":"y"}""",
            "line break in the title" to """{"teamId":null,"title":"$tag a\nb","body":"y"}""",
            "bell in the text" to """{"teamId":null,"title":"$tag x","body":"a\u0007b"}""",
            "lone CR in the text" to """{"teamId":null,"title":"$tag x","body":"a\rb"}""",
        )) check.expect(label, send(HttpMethod.Post, "/api/v1/announcements", "board", body), HttpStatusCode.BadRequest)
        check.done()
        val ok = send(HttpMethod.Post, "/api/v1/announcements", "board", """{"teamId":null,"title":"$tag Tabs","body":"a\tb\r\nc"}""")
        assertEquals(HttpStatusCode.Created, ok.status, ok.bodyAsText())
        try {
            assertEquals("a\tb\nc", sql { it.fetchValue("SELECT body FROM announcements WHERE title = ?", "$tag Tabs") },
                "tabs and line breaks stay, CR LF becomes LF")
        } finally {
            sql { it.execute("DELETE FROM announcements WHERE title = ?", "$tag Tabs") }
        }
    }
}
