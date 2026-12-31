package org.openclub.api.join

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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.support.ADULT_BORN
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
import java.time.LocalDate
import java.util.UUID

/**
 * Join requests (OpenAPI 1.22.0): the switch, the public form with its abuse limits, and accepting or declining.
 * Every test starts with the form closed and no requests from this class.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JoinRequestHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val team = UUID.randomUUID()
    private val created = mutableListOf<UUID>()
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)
    private fun count(query: String, vararg args: Any): Int = sql { (it.fetchValue(query, *args) as Number).toInt() }

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { db ->
            db.insertClub(club, "Join Club", "join-$club")
            db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Join ${team.toString().take(8)}")
            for (handle in listOf("editor", "plain")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                db.insertAccount(account, "join-$account")
                memberOf[handle] = UUID.randomUUID().also {
                    db.insertMember(it, handle, "Join", ADULT_BORN, accountId = account, email = "j@example.invalid", phone = "+41000000080")
                }
            }
            db.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, 'EDIT_MEMBERS')", memberOf.getValue("editor"))
        }
    }

    @BeforeEach
    fun reset() {
        if (database == null) return
        sql { db ->
            db.execute("DELETE FROM join_requests WHERE email LIKE '%@join.example.invalid'")
            db.execute("UPDATE clubs SET join_requests_open = FALSE")
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM join_requests WHERE email LIKE '%@join.example.invalid'")
                tx.deleteTeams(team)
                tx.deleteMembers(memberOf.values + created)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String?, body: String? = null,
        withCsrf: String? = csrf, withOrigin: String? = origin, forwardedFor: String? = null): HttpResponse = client.request(path) {
        this.method = method
        if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
        if (method != HttpMethod.Get) { if (withOrigin != null) header(HttpHeaders.Origin, withOrigin); if (withCsrf != null) header("X-CSRF-Token", withCsrf) }
        if (forwardedFor != null) header(HttpHeaders.XForwardedFor, forwardedFor)
        if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
    }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

    private fun adult(name: String = "Ada", website: String = "", accepted: Boolean = true, extra: String = "") =
        """{"kind":"SELF","firstName":"$name","lastName":"Applicant","dateOfBirth":"1990-05-01","email":"${name.lowercase()}@join.example.invalid",
            "phone":"+41 79 000 00 00","teamId":"$team","message":"I play goalkeeper","acceptedPrivacyNotice":$accepted,"website":"$website"$extra}"""

    private val childBirth = LocalDate.now().minusYears(9)
    private fun child() = """{"kind":"CHILD","firstName":"Kiddo","lastName":"Applicant","dateOfBirth":"$childBirth",
        "email":"parent@join.example.invalid","phone":"+41 79 000 00 01","parentFirstName":"Pat","parentLastName":"Applicant",
        "parentDateOfBirth":"1980-01-01","acceptedPrivacyNotice":true,"website":""}"""

    private suspend fun ApplicationTestBuilder.open() =
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "/api/v1/club/join-requests/settings", "editor", """{"open":true}""").status)

    @Test
    fun theFormIsClosedUntilAnEditorOpensIt() = app {
        // A new club starts closed: the column's own default, not only this test's reset.
        assertEquals("false", sql { it.fetchValue("SELECT column_default FROM information_schema.columns WHERE table_name = 'clubs' AND column_name = 'join_requests_open'") }?.toString()?.lowercase())
        assertFalse(send(HttpMethod.Get, "/api/v1/public/join-requests", null).json().getValue("open").jsonPrimitive.boolean)
        assertTrue(send(HttpMethod.Get, "/api/v1/public/join-requests", null).json().getValue("teams").jsonArray.isEmpty(), "no teams while closed")
        assertEquals(HttpStatusCode.Conflict, send(HttpMethod.Post, "/api/v1/public/join-requests", null, adult()).status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Put, "/api/v1/club/join-requests/settings", "plain", """{"open":true}""").status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/club/join-requests/settings", "plain").status)
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/club/join-requests/settings", null).status)
        assertEquals(HttpStatusCode.Forbidden,
            send(HttpMethod.Put, "/api/v1/club/join-requests/settings", "editor", """{"open":true}""", withCsrf = null).status)
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Put, "/api/v1/club/join-requests/settings", "editor", """{"open":"yes"}""").status)
        open()
        assertTrue(send(HttpMethod.Get, "/api/v1/club/join-requests/settings", "editor").json().getValue("open").jsonPrimitive.boolean)
        val form = send(HttpMethod.Get, "/api/v1/public/join-requests", null).json()
        assertTrue(form.getValue("open").jsonPrimitive.boolean)
        assertTrue(form.getValue("teams").jsonArray.any { it.jsonObject.getValue("id").jsonPrimitive.content == team.toString() })
    }

    @Test
    fun thePublicFormValidatesAndLimitsWithoutRevealingAnything() = app {
        open()
        val path = "/api/v1/public/join-requests"
        val failures = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) failures += "$label: expected $status but was ${response.status}"
        }
        expect("no Origin", send(HttpMethod.Post, path, null, adult(), withOrigin = null, forwardedFor = "198.51.100.1"), HttpStatusCode.Forbidden)
        expect("other Origin", send(HttpMethod.Post, path, null, adult(), withOrigin = "https://evil.example", forwardedFor = "198.51.100.1"), HttpStatusCode.Forbidden)
        for ((label, body) in listOf("privacy notice not accepted" to adult(accepted = false),
            "child too old" to child().replace("$childBirth", "1990-01-01"),
            "adult too young" to adult().replace("1990-05-01", "$childBirth"),
            "parent missing" to child().replace(""","parentFirstName":"Pat","parentLastName":"Applicant"""", ""),
            "parent for an adult" to adult(extra = ""","parentFirstName":"Pat","parentLastName":"X""""),
            "parent birth date for an adult" to adult(extra = ""","parentDateOfBirth":"1980-01-01""""),
            "parent birth date not a date" to child().replace("1980-01-01", "1.1.1980"),
            // 1.52.0 (decision 118): a child's application names the parent's birth date.
            "parent birth date missing for a child" to child().replace(""""parentDateOfBirth":"1980-01-01",""", ""),
            "unknown key" to adult(extra = ""","ip":"1.2.3.4""""), "bad email" to adult().replace("ada@join", "ada join"),
            "unknown team" to adult().replace("$team", "${UUID.randomUUID()}"))) {
            expect(label, send(HttpMethod.Post, path, null, body, forwardedFor = "198.51.100.${label.length}"), HttpStatusCode.BadRequest)
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
        assertEquals(0, count("SELECT count(*) FROM join_requests WHERE email LIKE '%@join.example.invalid'"), "nothing invalid is stored")

        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, path, null, adult(website = "http://spam"), forwardedFor = "203.0.113.9").status)
        assertEquals(0, count("SELECT count(*) FROM join_requests WHERE email LIKE '%@join.example.invalid'"), "the honeypot drops it silently")
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, path, null, adult(), forwardedFor = "203.0.113.9").status)
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, path, null, adult(), forwardedFor = "203.0.113.9").status, "a repeat reveals nothing")
        assertEquals(1, count("SELECT count(*) FROM join_requests WHERE email = 'ada@join.example.invalid'"), "but is stored once")
        repeat(2) { // the fourth and fifth from this address are still answered
            assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, path, null, adult(), forwardedFor = "203.0.113.9").status, "within 5 an hour")
        }
        assertEquals(HttpStatusCode.TooManyRequests, send(HttpMethod.Post, path, null, adult("Bea"), forwardedFor = "203.0.113.9").status)
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, path, null, adult("Bea"), forwardedFor = "10.0.0.1, 203.0.113.10").status,
            "the limit is per client address (the last forwarded entry)")
        assertEquals(0, count("SELECT count(*) FROM information_schema.columns WHERE table_name = 'join_requests' AND column_name ILIKE '%ip%'"),
            "no address is stored")

        // Applying with an existing member's email gets exactly the answer a stranger gets.
        val editor = memberOf.getValue("editor")
        val before = sql { it.fetchValue("SELECT email FROM members WHERE id = ?", editor) }
        sql { it.execute("UPDATE members SET email = 'dora@join.example.invalid' WHERE id = ?", editor) }
        try {
                val member = send(HttpMethod.Post, path, null, adult("Dora"), forwardedFor = "203.0.113.21")
                val stranger = send(HttpMethod.Post, path, null, adult("Edda"), forwardedFor = "203.0.113.22")
                assertEquals(HttpStatusCode.Accepted, member.status)
                assertEquals(stranger.status to stranger.bodyAsText(), member.status to member.bodyAsText(), "an existing member's email is not revealed")
        } finally {
            sql { it.execute("UPDATE members SET email = ? WHERE id = ?", before, editor) }
        }
    }

    @Test
    fun editorsAcceptOrDeclineRequests() = app {
        open()
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, "/api/v1/public/join-requests", null, adult("Cleo")).status)
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, "/api/v1/public/join-requests", null, child()).status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/join-requests", "plain").status)
        val items = send(HttpMethod.Get, "/api/v1/join-requests", "editor").json().getValue("items").jsonArray.map { it.jsonObject }
            .filter { it.getValue("email").jsonPrimitive.content.endsWith("@join.example.invalid") }
        assertEquals(2, items.size)
        val adultRequest = items.single { it.getValue("kind").jsonPrimitive.content == "SELF" }
        val childRequest = items.single { it.getValue("kind").jsonPrimitive.content == "CHILD" }
        assertEquals(setOf("id", "createdAt", "kind", "firstName", "lastName", "dateOfBirth", "email", "phone", "parentFirstName",
            "parentLastName", "parentDateOfBirth", "teamName", "message", "parent"), adultRequest.keys)
        assertEquals(kotlinx.serialization.json.JsonNull, adultRequest.getValue("parent"), "no parent preview for an adult")
        assertEquals("Pat", childRequest.getValue("parentFirstName").jsonPrimitive.content)

        val adultId = adultRequest.getValue("id").jsonPrimitive.content
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/join-requests/$adultId/accept", "plain").status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/join-requests/$adultId/accept", "editor", withCsrf = null).status)
        val accepted = send(HttpMethod.Post, "/api/v1/join-requests/$adultId/accept", "editor")
        assertEquals(HttpStatusCode.Created, accepted.status, accepted.bodyAsText())
        val member = UUID.fromString(accepted.json().getValue("memberId").jsonPrimitive.content).also { created += it }
        assertEquals("cleo@join.example.invalid", sql { it.fetchValue("SELECT email FROM members WHERE id = ?", member) })
        assertEquals(1, count("SELECT count(*) FROM member_team_assignments WHERE team_id = ? AND member_id = ?", team, member), "the wished team")
        assertEquals(1, count("SELECT count(*) FROM audit_events WHERE event_type = 'MEMBER_CREATED' AND target_member_id = ?", member))
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Post, "/api/v1/join-requests/$adultId/accept", "editor").status, "the request is gone")

        val childId = childRequest.getValue("id").jsonPrimitive.content
        val acceptedChild = send(HttpMethod.Post, "/api/v1/join-requests/$childId/accept", "editor").json()
        val kid = UUID.fromString(acceptedChild.getValue("memberId").jsonPrimitive.content).also { created += it }
        val parent = UUID.fromString(acceptedChild.getValue("parentMemberId").jsonPrimitive.content).also { created += it }
        assertNull(sql { it.fetchValue("SELECT email FROM members WHERE id = ?", kid) }, "a child gets no contacts; the parent's stay out")
        assertEquals("parent@join.example.invalid", sql { it.fetchValue("SELECT email FROM members WHERE id = ?", parent) },
            "the parent is created from the application")

        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, "/api/v1/public/join-requests", null, adult("Dora")).status)
        val dora = sql { it.fetchValue("SELECT id FROM join_requests WHERE email = 'dora@join.example.invalid'").toString() }
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Delete, "/api/v1/join-requests/$dora", "plain").status)
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, "/api/v1/join-requests/$dora", "editor").status)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Delete, "/api/v1/join-requests/$dora", "editor").status)
    }

    @Test
    fun aChildIsAcceptedOnlyWithAKnownParent() = app {
        // 1.52.0 (decision 118). The editor and the plain member share j@example.invalid: the parent is ambiguous.
        open()
        val members = count("SELECT count(*) FROM members")
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, "/api/v1/public/join-requests", null,
            child().replace("parent@join.example.invalid", "j@example.invalid")).status)
        val shared = sql { it.fetchValue("SELECT id FROM join_requests WHERE email = 'j@example.invalid'").toString() }
        val old = UUID.randomUUID()
        try {
        val ambiguous = send(HttpMethod.Post, "/api/v1/join-requests/$shared/accept", "editor")
        assertEquals(HttpStatusCode.Conflict, ambiguous.status)
        assertEquals("parent_ambiguous", ambiguous.json().getValue("code").jsonPrimitive.content)
        // A request sent before 1.52.0, without the parent's birth date and with an address no member has.
        sql { it.execute("""INSERT INTO join_requests (id, kind, first_name, last_name, date_of_birth, email, phone,
                                parent_first_name, parent_last_name) VALUES (?, 'CHILD', 'Olda', 'Applicant', ?::date,
                                'old@join.example.invalid', '+41790000003', 'Otto', 'Applicant')""", old, childBirth.toString()) }
        val missing = send(HttpMethod.Post, "/api/v1/join-requests/$old/accept", "editor")
        assertEquals(HttpStatusCode.Conflict, missing.status)
        assertEquals("parent_missing", missing.json().getValue("code").jsonPrimitive.content)
        assertEquals(members, count("SELECT count(*) FROM members"), "nothing is created")
        assertEquals(2, count("SELECT count(*) FROM join_requests WHERE id IN (?::uuid, ?)", shared, old), "both requests stay to be declined")
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/join-requests/$old/accept", "plain").status, "editors only")
        } finally {
            // j@example.invalid is outside the class's cleanup pattern, so these go here even when an assertion fails.
            sql { it.execute("DELETE FROM join_requests WHERE id IN (?::uuid, ?)", shared, old) }
        }
    }

    @Test
    fun atMost200ApplicationsAreOpenAtOnce() = app {
        open()
        val path = "/api/v1/public/join-requests"
        val others = count("SELECT count(*) FROM join_requests")
        sql { db ->
            db.execute(
                """INSERT INTO join_requests (id, kind, first_name, last_name, date_of_birth, email, phone)
                   SELECT gen_random_uuid(), 'SELF', 'Queued', 'Applicant', DATE '1990-01-01', 'queued' || n || '@join.example.invalid', '+41790000004'
                   FROM generate_series(1, ?) n""", JoinRequests.MAX_OPEN - 1 - others)
        }
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, path, null, adult(), forwardedFor = "198.51.100.20").status, "the 200th is taken")
        val full = send(HttpMethod.Post, path, null, adult("Bea"), forwardedFor = "198.51.100.21")
        assertEquals(HttpStatusCode.Conflict, full.status, "the 201st is refused")
        assertEquals("full", full.json().getValue("code").jsonPrimitive.content)
        assertEquals(JoinRequests.MAX_OPEN, count("SELECT count(*) FROM join_requests"))
    }

    @Test
    fun anAcceptanceADatabaseRuleRefusesCreatesNothing() = app {
        // A child who came of age before the editor accepts: an adult member needs contacts, so the database refuses.
        open()
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, "/api/v1/public/join-requests", null, child()).status)
        val id = sql { it.fetchValue("SELECT id FROM join_requests WHERE email = 'parent@join.example.invalid'").toString() }
        sql { it.execute("UPDATE join_requests SET date_of_birth = DATE '1990-01-01' WHERE id = ?::uuid", id) }
        val members = count("SELECT count(*) FROM members")
        val refused = send(HttpMethod.Post, "/api/v1/join-requests/$id/accept", "editor")
        assertEquals(HttpStatusCode.Conflict, refused.status)
        assertEquals("rejected", refused.json().getValue("code").jsonPrimitive.content)
        assertEquals(members, count("SELECT count(*) FROM members"), "neither the child nor the parent is created")
        assertEquals(1, count("SELECT count(*) FROM join_requests WHERE id = ?::uuid", id), "the request stays to be added by hand or declined")
    }

    @Test
    fun theMessageAndTheAdultAgeHoldToTheLimit() = app {
        open()
        val path = "/api/v1/public/join-requests"
        val failures = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) failures += "$label: expected $status but was ${response.status}"
        }
        // A message of 500 characters (a newline allowed) is kept; 501, or another control character, is refused.
        val longest = "m".repeat(250) + "\\n" + "m".repeat(249)
        assertEquals(HttpStatusCode.Accepted, send(HttpMethod.Post, path, null, adult("Mia").replace("I play goalkeeper", longest), forwardedFor = "203.0.113.31").status)
        assertEquals(500, count("SELECT length(message) FROM join_requests WHERE email = 'mia@join.example.invalid'"), "500 characters are kept")
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, path, null, adult("Max").replace("I play goalkeeper", "m".repeat(501)), forwardedFor = "203.0.113.32").status)
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, path, null, adult("Mel").replace("I play goalkeeper", "a\\u0007b"), forwardedFor = "203.0.113.33").status)

        // The club's adult age to the day: an adult is born on or before the edge, a child after it, a parent on or before it.
        val edge = LocalDate.parse(sql { it.fetchValue("SELECT (CURRENT_DATE - make_interval(years => adult_age_years))::date::text FROM clubs LIMIT 1") } as String)
        val dayAfter = edge.plusDays(1)
        for ((index, case) in listOf(
            Triple("adult on the day", adult("Edge").replace("1990-05-01", "$edge"), HttpStatusCode.Accepted),
            Triple("adult a day too young", adult("Erin").replace("1990-05-01", "$dayAfter"), HttpStatusCode.BadRequest),
            Triple("child a day under", child().replace("Kiddo", "Under").replace("$childBirth", "$dayAfter"), HttpStatusCode.Accepted),
            Triple("child on the day", child().replace("Kiddo", "Grown").replace("$childBirth", "$edge"), HttpStatusCode.BadRequest),
            Triple("parent on the day", child().replace("Kiddo", "Peer").replace("1980-01-01", "$edge"), HttpStatusCode.Accepted),
            Triple("parent a day too young", child().replace("Kiddo", "Pip").replace("1980-01-01", "$dayAfter"), HttpStatusCode.BadRequest)).withIndex()) {
            val (label, body, status) = case
            expect(label, send(HttpMethod.Post, path, null, body, forwardedFor = "203.0.113.${40 + index}"), status)
        }
        assertEquals(setOf("Edge", "Under", "Peer"), sql { db ->
            db.fetch("SELECT first_name FROM join_requests WHERE first_name IN ('Edge', 'Erin', 'Under', 'Grown', 'Peer', 'Pip')").map { it.get(0, String::class.java) }.toSet() },
            "only the applications inside the adult age are stored")
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
    }

    @Test
    fun theLimiterForgetsAfterTheWindow() {
        val limiter = JoinRequestLimiter(limit = 2, windowMillis = 1000)
        assertTrue(limiter.allow("a", 0)); assertTrue(limiter.allow("a", 10)); assertFalse(limiter.allow("a", 20))
        assertTrue(limiter.allow("b", 20), "per address")
        assertTrue(limiter.allow("a", 1011), "after the window")
        // The default: five per address in one hour.
        val hourly = JoinRequestLimiter()
        repeat(5) { assertTrue(hourly.allow("c", it.toLong()), "submission ${it + 1}") }
        assertFalse(hourly.allow("c", 3_600_000), "a sixth within the hour")
        assertTrue(hourly.allow("c", 3_600_001), "once the first is an hour old")
    }

    @Test
    fun theLimiterRefusesLongKeysAndStaysBoundedWhenFlooded() {
        val limiter = JoinRequestLimiter(limit = 1, windowMillis = 3_600_000)
        assertFalse(limiter.allow("x".repeat(65), 0), "not an address")
        assertTrue(JoinRequestLimiter(limit = 1).allow("x".repeat(64), 0), "64 characters are still a key")
        assertTrue(limiter.allow("known", 0))
        repeat(49_999) { assertTrue(limiter.allow("flood-$it", 1)) }
        assertFalse(limiter.allow("one-too-many", 2), "full: new keys are refused")
        assertFalse(limiter.allow("known", 3), "a known key still counts")
    }
}
