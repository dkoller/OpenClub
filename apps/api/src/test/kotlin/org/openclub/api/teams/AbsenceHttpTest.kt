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
import kotlinx.serialization.json.int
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
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Absences (OpenAPI 1.20.0): who enters them, the date rules, and the NO they imply where nobody answered. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AbsenceHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val team = UUID.randomUUID()
    private val kid = UUID.randomUUID()
    private val today = LocalDate.now(ZoneId.of("Europe/Zurich"))
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { db ->
            db.insertClub(club, "Absence Club", "absence-$club")
            db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Absence ${team.toString().take(8)}")
            // player plays; guardian has the kid in the team; coach views the team; other is a member; stranger none.
            for (handle in listOf("player", "guardian", "coach", "other", "stranger")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                db.insertAccount(account, "absence-$account")
                if (handle == "stranger") continue
                memberOf[handle] = UUID.randomUUID().also {
                    db.insertMember(it, handle, "Absence", ADULT_BORN, accountId = account, email = "a@example.invalid", phone = "+41000000060")
                }
            }
            db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, memberOf.getValue("player"))
            db.insertMember(kid, "Kiddo", "Absence", CHILD_BORN)
            db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, kid)
            db.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", kid, memberOf.getValue("guardian"))
            db.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'VIEW_TEAMS')", team, memberOf.getValue("coach"))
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

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String?, body: String? = null,
        withCsrf: String? = csrf): HttpResponse = client.request(path) {
        this.method = method
        if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
        if (method != HttpMethod.Get) { header(HttpHeaders.Origin, origin); if (withCsrf != null) header("X-CSRF-Token", withCsrf) }
        if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
    }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject
    private fun absence(member: UUID, from: LocalDate, to: LocalDate) = """{"memberId":"$member","from":"$from","to":"$to"}"""

    private suspend fun ApplicationTestBuilder.create(handle: String, member: UUID, from: LocalDate, to: LocalDate): String {
        val response = send(HttpMethod.Post, "/api/v1/me/absences", handle, absence(member, from, to))
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return response.json().getValue("id").jsonPrimitive.content
    }

    @Test
    fun membersAndGuardiansEnterAndDeleteAbsencesWithinTheRules() = app {
        val player = memberOf.getValue("player")
        val id = create("player", player, today.plusDays(3), today.plusDays(10))
        val kidAbsence = create("guardian", kid, today, today)
        val listing = send(HttpMethod.Get, "/api/v1/me/absences", "guardian").json()
        assertEquals(setOf(kid.toString(), memberOf.getValue("guardian").toString()),
            listing.getValue("people").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet())
        val item = listing.getValue("items").jsonArray.single().jsonObject
        assertEquals(setOf("id", "memberId", "firstName", "from", "to", "note"), item.keys)
        assertEquals("Kiddo", item.getValue("firstName").jsonPrimitive.content)
        assertTrue(send(HttpMethod.Get, "/api/v1/me/absences", "player").json().getValue("items").jsonArray.single()
            .jsonObject.getValue("id").jsonPrimitive.content == id, "each sees only their own people's absences")

        val failures = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) failures += "$label: expected $status but was ${response.status}"
        }
        val path = "/api/v1/me/absences"
        // The optional note: at most 100 characters, shown back to the person it concerns.
        val note = "n".repeat(100)
        val noted = send(HttpMethod.Post, path, "player",
            """{"memberId":"$player","from":"${today.plusDays(30)}","to":"${today.plusDays(31)}","note":"$note"}""")
        assertEquals(HttpStatusCode.Created, noted.status, noted.bodyAsText())
        val notedId = noted.json().getValue("id").jsonPrimitive.content
        assertEquals(note, send(HttpMethod.Get, path, "player").json().getValue("items").jsonArray.map { it.jsonObject }
            .single { it.getValue("id").jsonPrimitive.content == notedId }.getValue("note").jsonPrimitive.content)
        expect("note over 100 characters", send(HttpMethod.Post, path, "player",
            """{"memberId":"$player","from":"$today","to":"$today","note":"${"n".repeat(101)}"}"""), HttpStatusCode.BadRequest)
        expect("no session", send(HttpMethod.Get, path, null), HttpStatusCode.Unauthorized)
        expect("no member", send(HttpMethod.Get, path, "stranger"), HttpStatusCode.Forbidden)
        expect("no CSRF", send(HttpMethod.Post, path, "player", absence(player, today, today), withCsrf = null), HttpStatusCode.Forbidden)
        expect("for someone else", send(HttpMethod.Post, path, "other", absence(player, today, today)), HttpStatusCode.Forbidden)
        expect("coach for a player", send(HttpMethod.Post, path, "coach", absence(kid, today, today)), HttpStatusCode.Forbidden)
        expect("in the past", send(HttpMethod.Post, path, "player", absence(player, today.minusDays(1), today)), HttpStatusCode.BadRequest)
        expect("reversed", send(HttpMethod.Post, path, "player", absence(player, today.plusDays(2), today.plusDays(1))), HttpStatusCode.BadRequest)
        expect("over a year", send(HttpMethod.Post, path, "player", absence(player, today, today.plusDays(366))), HttpStatusCode.BadRequest)
        expect("too far ahead", send(HttpMethod.Post, path, "player", absence(player, today.plusDays(700), today.plusDays(740))), HttpStatusCode.BadRequest)
        expect("one day past two years", send(HttpMethod.Post, path, "player", absence(player, today.plusDays(400), today.plusDays(731))), HttpStatusCode.BadRequest)
        expect("bad date", send(HttpMethod.Post, path, "player", """{"memberId":"$player","from":"2026-02-30","to":"2026-03-01"}"""), HttpStatusCode.BadRequest)
        expect("extra key", send(HttpMethod.Post, path, "player", """{"memberId":"$player","from":"$today","to":"$today","reason":"ill"}"""), HttpStatusCode.BadRequest)
        expect("delete someone else's", send(HttpMethod.Delete, "/api/v1/absences/$kidAbsence", "player"), HttpStatusCode.Forbidden)
        expect("delete unknown", send(HttpMethod.Delete, "/api/v1/absences/${UUID.randomUUID()}", "player"), HttpStatusCode.Forbidden)
        expect("delete bad id", send(HttpMethod.Delete, "/api/v1/absences/nope", "player"), HttpStatusCode.BadRequest)
        expect("guardian deletes", send(HttpMethod.Delete, "/api/v1/absences/$kidAbsence", "guardian"), HttpStatusCode.NoContent)
        expect("player deletes", send(HttpMethod.Delete, "/api/v1/absences/$id", "player"), HttpStatusCode.NoContent)
        expect("player deletes the noted one", send(HttpMethod.Delete, "/api/v1/absences/$notedId", "player"), HttpStatusCode.NoContent)
        // At most 20 current or future absences per person (Absences.MAX_OPEN); a past one does not count.
        val other = memberOf.getValue("other")
        sql { db ->
            db.execute("""INSERT INTO member_absences (id, member_id, from_date, to_date)
                          SELECT gen_random_uuid(), ?, ?::date + n, ?::date + n FROM generate_series(1, 20) n""", other, today.toString(), today.toString())
            db.execute("INSERT INTO member_absences (id, member_id, from_date, to_date) VALUES (gen_random_uuid(), ?, ?::date, ?::date)",
                other, today.minusDays(5).toString(), today.minusDays(5).toString())
        }
        expect("a 21st open absence", send(HttpMethod.Post, path, "other", absence(other, today, today)), HttpStatusCode.BadRequest)
        sql { it.execute("DELETE FROM member_absences WHERE member_id = ? AND from_date = ?::date + 20", other, today.toString()) }
        expect("the 20th again", send(HttpMethod.Post, path, "other", absence(other, today, today)), HttpStatusCode.Created)
        sql { it.execute("DELETE FROM member_absences WHERE member_id = ?", other) }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
        assertEquals(0, sql { (it.fetchValue("SELECT count(*) FROM member_absences WHERE member_id IN (?, ?)", player, kid) as Number).toInt() })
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
    fun anAbsenceMayLastAFullYearAndEndTwoYearsAhead() = app {
        val player = memberOf.getValue("player")
        val path = "/api/v1/me/absences"
        val failures = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) failures += "$label: expected $status but was ${response.status}"
        }
        // Just inside both limits: a last day 365 days after the first, and a last day 730 days after today.
        for ((label, body) in listOf("a full year" to absence(player, today, today.plusDays(365)),
                "two years ahead" to absence(player, today.plusDays(400), today.plusDays(730)))) {
            val inside = send(HttpMethod.Post, path, "player", body)
            expect(label, inside, HttpStatusCode.Created)
            if (inside.status == HttpStatusCode.Created) expect("delete $label",
                send(HttpMethod.Delete, "/api/v1/absences/${inside.json().getValue("id").jsonPrimitive.content}", "player"), HttpStatusCode.NoContent)
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
    }

    @Test
    fun aGuardianActsOnlyForACurrentMinor() = app {
        val guardian = memberOf.getValue("guardian")
        val kidAbsence = create("guardian", kid, today.plusDays(5), today.plusDays(5))
        kidBornOn(ADULT_BORN, "kid@example.invalid", "+41000000049")
        try {
            assertEquals(1, sql { (it.fetchValue("SELECT count(*) FROM member_guardianships WHERE minor_member_id = ?", kid) as Number).toInt() },
                "the row stays, as after a birthday")
            val listing = send(HttpMethod.Get, "/api/v1/me/absences", "guardian").json()
            assertEquals(setOf(guardian.toString()),
                listing.getValue("people").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet(),
                "a child who came of age is no longer the guardian's to act for")
            assertTrue(listing.getValue("items").jsonArray.isEmpty(), "nor are their absences shown")
            assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/me/absences", "guardian", absence(kid, today, today)).status)
            assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Delete, "/api/v1/absences/$kidAbsence", "guardian").status)
        } finally {
            kidBornOn(CHILD_BORN)
            sql { it.execute("DELETE FROM member_absences WHERE member_id = ?", kid) }
        }
    }

    @Test
    fun anAbsenceAnswersNoWhereNobodyAnsweredAndAnExplicitAnswerWins() = app {
        val player = memberOf.getValue("player")
        val day = today.plusDays(20)
        val starts = day.atTime(18, 0).atZone(ZoneId.of("Europe/Zurich")).toOffsetDateTime()
        val inside = UUID.randomUUID()
        val answered = UUID.randomUUID()
        val outside = UUID.randomUUID()
        sql { db ->
            for ((id, at) in listOf(inside to starts, answered to starts.plusHours(1), outside to starts.plusDays(5)))
                db.execute("""INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
                              VALUES (?, ?, 'TRAINING', 'Absence', ?::timestamptz, ?::timestamptz)""", id, team, at.toString(), at.plusHours(1).toString())
            db.execute("INSERT INTO event_attendance (event_id, member_id, response) VALUES (?, ?, 'YES')", answered, player)
        }
        try {
            val absenceId = create("player", player, day, day.plusDays(1))
            fun response(event: UUID) = sql {
                it.fetchValue("SELECT response FROM effective_attendance WHERE event_id = ? AND member_id = ?", event, player)?.toString()
            }
            assertEquals("NO", response(inside))
            assertEquals("YES", response(answered), "an explicit answer wins")
            assertNull(response(outside))
            assertNull(sql { it.fetchValue("SELECT response FROM effective_attendance WHERE event_id = ? AND member_id = ?", inside, kid) },
                "only the absent member")
            val answers = send(HttpMethod.Get, "/api/v1/events/$inside/attendance", "coach").json()
            assertEquals(1, answers.getValue("counts").jsonObject.getValue("no").jsonPrimitive.int, "coaches see a plain No")
            assertEquals("NO", answers.getValue("items").jsonArray.map { it.jsonObject }
                .single { it.getValue("displayName").jsonPrimitive.content == "player Absence" }.getValue("response").jsonPrimitive.content)
            assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, "/api/v1/absences/$absenceId", "player").status)
            assertNull(response(inside), "deleting the absence removes the implied No")
        } finally {
            sql { it.execute("DELETE FROM team_events WHERE id IN (?, ?, ?)", inside, answered, outside) }
        }
    }
}
