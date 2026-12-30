package org.openclub.api.fees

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
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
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
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import org.openclub.api.support.testApp
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/** Helper duty (OpenAPI 1.32.0): who owes shifts, what counts, and who sees the overview. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class HelperDutyHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val team = UUID.randomUUID()
    private val kid = UUID.randomUUID()
    private val sessions = FakeSessions(accounts, csrf)

    /** The season of a club whose season starts in [month]: as the server computes it, in Swiss dates. */
    private fun seasonFrom(month: Int): LocalDate {
        val today = LocalDate.now(ZoneId.of("Europe/Zurich"))
        return LocalDate.of(if (today.monthValue >= month) today.year else today.year - 1, month, 1)
    }

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        // A season month a little before today, so the season started at least a few days ago.
        val month = LocalDate.now(ZoneId.of("Europe/Zurich")).minusDays(40).monthValue
        val from = seasonFrom(month)
        sql { db ->
            db.execute("INSERT INTO clubs (id, name, slug, season_start_month) VALUES (?, 'Duty Club', ?, ?)", club, "duty-$club", month)
            db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Duty ${team.toString().take(8)}")
            // An account with no member record: signed in, but no count of its own.
            accounts["stranger"] = UUID.randomUUID().also { db.insertAccount(it, "duty-$it") }
            for (handle in listOf("treasurer", "player", "guardian", "outsider")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                db.insertAccount(account, "duty-$account")
                memberOf[handle] = UUID.randomUUID().also {
                    db.insertMember(it, handle.replaceFirstChar(Char::uppercase), "Duty", ADULT_BORN, accountId = account, email = "d@example.invalid", phone = "+41000000120")
                }
            }
            db.insertMember(kid, "Kiddo", "Duty", CHILD_BORN)
            for (member in listOf(memberOf.getValue("player"), kid)) db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, member)
            db.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", kid, memberOf.getValue("guardian"))
            db.execute("INSERT INTO club_capability_grants VALUES (?, 'MANAGE_FEES')", memberOf.getValue("treasurer"))
            val now = OffsetDateTime.now(ZoneOffset.UTC)
            val swiss = ZoneId.of("Europe/Zurich")
            val inSeason = from.plusDays(2).atTime(10, 0).atZone(swiss).toOffsetDateTime()
            // (event start, cancelled, volunteer): three count, the rest do not. The edges sit in Swiss time just inside
            // and just outside the season's first day, and just after now.
            val shifts = listOf(
                Triple(inSeason, false, memberOf.getValue("player")),
                Triple(from.atTime(0, 30).atZone(swiss).toOffsetDateTime(), false, memberOf.getValue("player")),
                Triple(from.minusDays(1).atTime(23, 30).atZone(swiss).toOffsetDateTime(), false, memberOf.getValue("player")),
                Triple(inSeason, false, kid),
                Triple(now.plusHours(1), false, memberOf.getValue("player")),
                Triple(now.plusDays(5), false, memberOf.getValue("player")),
                Triple(inSeason, true, memberOf.getValue("player")),
                Triple(from.minusDays(10).atTime(10, 0).atZone(ZoneId.of("Europe/Zurich")).toOffsetDateTime(), false, memberOf.getValue("player")),
            )
            for ((at, cancelled, volunteer) in shifts) {
                val event = UUID.randomUUID()
                val shift = UUID.randomUUID()
                db.execute("""INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at, cancelled)
                              VALUES (?, ?, 'MATCH', 'Duty match', ?::timestamptz, ?::timestamptz, ?)""",
                    event, team, at.toString(), at.plusHours(2).toString(), cancelled)
                db.execute("""INSERT INTO event_shifts (id, event_id, title, starts_at, ends_at, needed)
                              VALUES (?, ?, 'Bar', ?::timestamptz, ?::timestamptz, 2)""", shift, event, at.toString(), at.plusHours(2).toString())
                db.execute("INSERT INTO shift_volunteers (shift_id, member_id) VALUES (?, ?)", shift, volunteer)
            }
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.deleteTeams(team)
                tx.deleteMembers(memberOf.values + kid)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String?, body: String? = null): HttpResponse =
        client.request(path) {
            this.method = method
            if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            if (method != HttpMethod.Get) { header(HttpHeaders.Origin, origin); header("X-CSRF-Token", csrf) }
            if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
        }

    private suspend fun HttpResponse.json(): JsonObject {
        assertEquals(HttpStatusCode.OK, status, bodyAsText())
        return Json.parseToJsonElement(bodyAsText()).jsonObject
    }

    @Test
    @Order(1)
    fun onlyTreasurersSetTheQuota() = app {
        val month = sql { it.fetchValue("SELECT season_start_month FROM clubs WHERE id = ?", club) as Int }
        val body = """{"quota":3,"seasonStartMonth":$month}"""
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Put, "/api/v1/club/helper-duty", "player", body).status)
        for (bad in listOf("""{"quota":51,"seasonStartMonth":8}""", """{"quota":3,"seasonStartMonth":13}""",
                """{"quota":-1,"seasonStartMonth":8}""", """{"quota":3,"seasonStartMonth":0}""",
                """{"quota":"3","seasonStartMonth":8}""", """{"quota":3}""")) {
            assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Put, "/api/v1/club/helper-duty", "treasurer", bad).status, bad)
        }
        // Both ends of each range are saved, and a season starting this month starts on its first day.
        val today = LocalDate.now(ZoneId.of("Europe/Zurich"))
        for ((quota, start) in listOf(0 to 1, 50 to 12, 50 to today.monthValue)) {
            assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "/api/v1/club/helper-duty", "treasurer",
                """{"quota":$quota,"seasonStartMonth":$start}""").status)
            val saved = send(HttpMethod.Get, "/api/v1/helper-duty", "treasurer").json()
            assertEquals(quota to start, saved.getValue("quota").jsonPrimitive.int to saved.getValue("seasonStartMonth").jsonPrimitive.int)
        }
        val season = send(HttpMethod.Get, "/api/v1/helper-duty", "treasurer").json()
        val first = today.withDayOfMonth(1)
        assertEquals(first.toString() to first.plusYears(1).minusDays(1).toString(),
            season.getValue("seasonFrom").jsonPrimitive.content to season.getValue("seasonTo").jsonPrimitive.content)
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "/api/v1/club/helper-duty", "treasurer", body).status)
    }

    @Test
    @Order(2)
    fun theOverviewCountsStartedShiftsOfThisSeasonForParentsToo() = app {
        val overview = send(HttpMethod.Get, "/api/v1/helper-duty", "treasurer").json()
        assertEquals(3, overview.getValue("quota").jsonPrimitive.int)
        val rows = overview.getValue("items").jsonArray.map { it.jsonObject }
            .associate { it.getValue("displayName").jsonPrimitive.content to (it.getValue("done").jsonPrimitive.int to it.getValue("owed").jsonPrimitive.int) }
        assertEquals(mapOf("Player Duty" to (2 to 1), "Guardian Duty" to (1 to 2)), rows,
            "the outsider and the treasurer are in no team; the child is not liable; future, cancelled and earlier shifts do not count")
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/helper-duty", "player").status)
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/helper-duty", null).status)
    }

    @Test
    @Order(3)
    fun eachPersonSeesTheirOwnCount() = app {
        val mine = send(HttpMethod.Get, "/api/v1/me/helper-duty", "player").json()
        assertEquals(3, mine.getValue("quota").jsonPrimitive.int)
        assertEquals(2, mine.getValue("done").jsonPrimitive.int)
        assertEquals(setOf("quota", "done", "seasonFrom", "seasonTo"), mine.keys)
        val from = seasonFrom(sql { it.fetchValue("SELECT season_start_month FROM clubs WHERE id = ?", club) as Int })
        assertEquals(from.toString() to from.plusYears(1).minusDays(1).toString(),
            mine.getValue("seasonFrom").jsonPrimitive.content to mine.getValue("seasonTo").jsonPrimitive.content)
        assertEquals(1, send(HttpMethod.Get, "/api/v1/me/helper-duty", "guardian").json().getValue("done").jsonPrimitive.int)
        assertEquals(0, send(HttpMethod.Get, "/api/v1/me/helper-duty", "outsider").json().getValue("quota").jsonPrimitive.int,
            "no quota for someone in no team")
        assertTrue(send(HttpMethod.Get, "/api/v1/me/helper-duty", null).status == HttpStatusCode.Unauthorized)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/me/helper-duty", "stranger").status,
            "an account without a member record has no count")
    }

    @Test
    @Order(4)
    fun aChildWhoCameOfAgeNoLongerCountsForTheGuardian() = app {
        // A real birthday leaves the guardianship row in place; only a changed birth date ends it, so the trigger is off.
        fun kidBornOn(date: String, email: String?, phone: String?) = sql { tx ->
            tx.transaction { configuration ->
                val db = DSL.using(configuration)
                db.execute("ALTER TABLE members DISABLE TRIGGER members_end_guardianships")
                db.execute("UPDATE members SET date_of_birth = $date, email = ?, phone = ? WHERE id = ?", email, phone, kid)
                db.execute("ALTER TABLE members ENABLE TRIGGER members_end_guardianships")
            }
        }
        kidBornOn(ADULT_BORN, "kid@example.invalid", "+41000000121")
        try {
            assertEquals(1, sql { (it.fetchValue("SELECT count(*) FROM member_guardianships WHERE minor_member_id = ?", kid) as Number).toInt() },
                "the guardianship row stays, as on a real birthday")
            val mine = send(HttpMethod.Get, "/api/v1/me/helper-duty", "guardian").json()
            assertEquals(0 to 0, mine.getValue("quota").jsonPrimitive.int to mine.getValue("done").jsonPrimitive.int,
                "the grown-up child neither makes the guardian liable nor counts for them")
            val names = send(HttpMethod.Get, "/api/v1/helper-duty", "treasurer").json().getValue("items").jsonArray
                .map { it.jsonObject.getValue("displayName").jsonPrimitive.content }
            assertEquals(listOf("Kiddo Duty", "Player Duty"), names.sorted(), "the grown-up child is liable in their own right")
        } finally {
            kidBornOn(CHILD_BORN, null, null)
        }
    }
}
