package org.openclub.api.teams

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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import org.openclub.api.support.testApp
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * "Yes to all" (OpenAPI 1.44.0, ADR-0008 addendum 48): one answer for the listed open events without an answer, for
 * oneself or one's minor; existing answers, notes and absences stay, and nobody answers for anyone else.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AnswerAllHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val team = UUID.randomUUID()
    private val otherTeam = UUID.randomUUID()
    private val zurich = ZoneId.of("Europe/Zurich")
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { db ->
            db.insertClub(club, "All Club", "all-$club")
            db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "All ${team.toString().take(8)}")
            db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", otherTeam, "Other ${otherTeam.toString().take(8)}")
            // player and mate play; child is parent's minor in the team; coach manages both teams; outsider has no team.
            val born = mapOf("child" to LocalDate.now(zurich).minusYears(10))
            for (handle in listOf("player", "mate", "parent", "child", "coach", "outsider")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                db.insertAccount(account, "all-$account")
                memberOf[handle] = UUID.randomUUID().also {
                    db.execute("""INSERT INTO members (id, account_id, first_name, last_name, date_of_birth, email, phone)
                                  VALUES (?, ?, ?, 'All', ?::date, 'a@example.invalid', '+41000000062')""",
                        it, account, handle, (born[handle] ?: LocalDate.of(1980, 1, 1)).toString())
                }
            }
            for (handle in listOf("player", "mate", "child")) db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, memberOf.getValue(handle))
            db.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", memberOf.getValue("child"), memberOf.getValue("parent"))
            for (t in listOf(team, otherTeam)) db.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')", t, memberOf.getValue("coach"))
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.deleteTeams(team, otherTeam)
                tx.execute("DELETE FROM members WHERE id = ANY(?::uuid[])", memberOf.values.map { it.toString() }.toTypedArray())
                tx.execute("DELETE FROM accounts WHERE id = ANY(?::uuid[])", accounts.values.map { it.toString() }.toTypedArray())
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String, body: String? = null): HttpResponse =
        client.request(path) {
            this.method = method
            header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            if (method != HttpMethod.Get) { header(HttpHeaders.Origin, origin); header("X-CSRF-Token", csrf) }
            if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
        }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

    private fun at(days: Long, hour: Int = 18): OffsetDateTime =
        LocalDate.now(zurich).plusDays(days).atTime(hour, 0).atZone(zurich).toOffsetDateTime().withOffsetSameInstant(ZoneOffset.UTC)

    private suspend fun ApplicationTestBuilder.training(days: Long, of: UUID = team, extra: String = ""): String {
        val body = """{"kind":"TRAINING","title":"All training","startsAt":"${at(days)}","endsAt":"${at(days, 20)}"$extra}"""
        val response = send(HttpMethod.Post, "/api/v1/teams/$of/events", "coach", body)
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return response.json().getValue("ids").jsonArray.first().jsonPrimitive.content
    }

    private suspend fun ApplicationTestBuilder.all(handle: String, member: String, events: List<String>, response: String = "YES") =
        send(HttpMethod.Post, "/api/v1/attendance/bulk", handle,
            """{"memberId":"${memberOf.getValue(member)}","response":"$response","eventIds":[${events.joinToString(",") { "\"$it\"" }}]}""")

    /** Each listed answer by display name, with its note, as the coach sees it. */
    private suspend fun ApplicationTestBuilder.answer(event: String, name: String): Pair<String?, String?> {
        val item = send(HttpMethod.Get, "/api/v1/events/$event/attendance", "coach").json().getValue("items").jsonArray
            .map { it.jsonObject }.single { it.getValue("displayName").jsonPrimitive.content == name }
        return (item["response"] as? JsonPrimitive)?.contentOrNull to (item["note"] as? JsonPrimitive)?.contentOrNull
    }

    @Test
    fun yesToAllFillsOnlyOpenEventsWithoutAnAnswer() = app {
        val open1 = training(3)
        val open2 = training(4)
        val answered = training(5)
        val absent = training(6)
        val passed = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(5).truncatedTo(ChronoUnit.SECONDS)
        val closed = training(7, extra = ""","answersUntil":"$passed"""")
        val foreign = training(3, of = otherTeam)
        // Started yesterday, and cancelled: neither is filled.
        val started = training(-1)
        val cancelled = training(9)
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "/api/v1/events/$cancelled", "coach",
            """{"kind":"TRAINING","title":"All training","startsAt":"${at(9)}","endsAt":"${at(9, 20)}","cancelled":true}""").status)
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "/api/v1/events/$answered/attendance/${memberOf.getValue("player")}", "player",
            """{"response":"NO","note":"exam"}""").status)
        sql { it.execute("INSERT INTO member_absences (id, member_id, from_date, to_date) VALUES (?, ?, ?::date, ?::date)",
            UUID.randomUUID(), memberOf.getValue("player"), LocalDate.now(zurich).plusDays(6).toString(), LocalDate.now(zurich).plusDays(6).toString()) }

        val result = all("player", "player", listOf(open1, open2, answered, absent, closed, foreign, started, cancelled))
        assertEquals(HttpStatusCode.OK, result.status, result.bodyAsText())
        assertEquals(2, result.json().getValue("answered").jsonPrimitive.int)
        assertEquals(6, result.json().getValue("skipped").jsonPrimitive.int)
        assertEquals(null, answer(started, "player All").first, "a started event is not filled")
        assertEquals(null, answer(cancelled, "player All").first, "a cancelled event is not filled")
        assertEquals("YES" to null, answer(open1, "player All"))
        assertEquals("YES" to null, answer(open2, "player All"))
        assertEquals("NO" to "exam", answer(answered, "player All"), "an existing answer and its note stay")
        assertEquals("NO", answer(absent, "player All").first, "the absence still says No")
        assertEquals(null, answer(closed, "player All").first, "after the deadline nobody answers")
        assertEquals(null, answer(open1, "mate All").first, "only the given member")

        // Again: nothing left to fill.
        assertEquals(0, all("player", "player", listOf(open1, open2)).json().getValue("answered").jsonPrimitive.int)

        // A guardian for their minor (first name and initial); not for another adult; never for someone outside.
        val forChild = all("parent", "child", listOf(open1, open2), "MAYBE")
        assertEquals(HttpStatusCode.OK, forChild.status, forChild.bodyAsText())
        assertEquals(2, forChild.json().getValue("answered").jsonPrimitive.int)
        assertEquals("MAYBE", answer(open1, "child A.").first)
        assertEquals(HttpStatusCode.Forbidden, all("parent", "mate", listOf(open1)).status)
        assertEquals(HttpStatusCode.Forbidden, all("player", "mate", listOf(open1)).status)
        assertEquals(HttpStatusCode.Forbidden, all("outsider", "outsider", listOf(open1)).status)
        assertEquals(HttpStatusCode.Forbidden, all("coach", "mate", listOf(open1)).status, "a coach does not answer for players")
        assertEquals(HttpStatusCode.Forbidden, all("player", "player", listOf(UUID.randomUUID().toString())).status)
        assertEquals(null, answer(open1, "mate All").first)
    }

    @Test
    fun aMalformedRequestIsRefused() = app {
        val event = training(8)
        val player = memberOf.getValue("player")
        for (body in listOf(
            """{"memberId":"$player","response":"YES","eventIds":[]}""",
            """{"memberId":"$player","response":"YES","eventIds":["$event","$event"]}""",
            """{"memberId":"$player","response":"SURE","eventIds":["$event"]}""",
            """{"memberId":"nope","response":"YES","eventIds":["$event"]}""",
            """{"memberId":"$player","response":"YES","eventIds":["nope"]}""",
            """{"memberId":"$player","response":"YES","eventIds":[1]}""",
            """{"memberId":"$player","response":"YES","eventIds":"$event"}""",
            """{"memberId":"$player","response":"YES"}""",
            """{"memberId":"$player","response":"YES","eventIds":["$event"],"note":"x"}""",
            """{"memberId":"$player","response":"YES","eventIds":[${(1..61).joinToString(",") { "\"${UUID.randomUUID()}\"" }}]}""",
        )) assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, "/api/v1/attendance/bulk", "player", body).status, body)
        val noCsrf = client.request("/api/v1/attendance/bulk") {
            method = HttpMethod.Post
            header(HttpHeaders.Cookie, "${cookies.sessionName}=player"); header(HttpHeaders.Origin, origin)
            header(HttpHeaders.ContentType, "application/json"); setBody("""{"memberId":"$player","response":"YES","eventIds":["$event"]}""")
        }
        assertEquals(HttpStatusCode.Forbidden, noCsrf.status)
        // 60 events is within the cap: the unknown IDs are refused as unknown (403), not as too many (400).
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/attendance/bulk", "player",
            """{"memberId":"$player","response":"YES","eventIds":[${(1..60).joinToString(",") { "\"${UUID.randomUUID()}\"" }}]}""").status)
        assertEquals(null, answer(event, "player All").first)
    }
}
