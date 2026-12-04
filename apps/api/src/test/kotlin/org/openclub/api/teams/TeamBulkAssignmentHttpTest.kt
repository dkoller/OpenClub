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
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.auth.LogoutResult
import org.openclub.api.checkContract
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.module
import java.util.UUID

/** OpenAPI 1.46.0 (decision 95): the season move, many members into a team at once, optionally out of another. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TeamBulkAssignmentHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val tag = UUID.randomUUID().toString().take(8)
    private val older = UUID.randomUUID()
    private val younger = UUID.randomUUID()
    private val players = List(3) { UUID.randomUUID() }
    private val archived = UUID.randomUUID()
    private val sessions = object : BrowserSessionOperations {
        override suspend fun read(handle: String?): ActiveSession? = accounts[handle]?.let { ActiveSession(it, csrf) }
        override suspend fun logout(handle: String?, csrfToken: String?) = LogoutResult.UNAUTHENTICATED
    }

    private fun <T> sql(block: (DSLContext) -> T): T = runBlocking { requireNotNull(database).onDatabaseThread(block) }
    private fun inTeam(team: UUID, member: UUID): Boolean = sql { db ->
        db.fetchOne("SELECT 1 FROM member_team_assignments WHERE team_id = ? AND member_id = ?", team, member) != null
    }

    @BeforeAll
    fun fixture() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        database = requireNotNull(DatabaseRuntime.openIfConfigured(env))
        sql { tx ->
            tx.execute("INSERT INTO clubs (id, name, slug) VALUES (?, 'Season Club', ?)", club, "season-$club")
            tx.execute("INSERT INTO teams (id, name) VALUES (?, ?), (?, ?)", older, "U13 $tag", younger, "U11 $tag")
            for (handle in listOf("coach", "half", "none")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                tx.execute("INSERT INTO accounts (id) VALUES (?)", account)
                tx.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                              VALUES (?, ?, 'https://issuer.example.invalid', ?)""", UUID.randomUUID(), account, "season-$account")
                val member = UUID.randomUUID()
                tx.execute("""INSERT INTO members (id, account_id, first_name, last_name, date_of_birth, email, phone)
                              VALUES (?, ?, ?, ?, DATE '1980-01-01', 's@example.invalid', '+41000000060')""", member, account, handle, tag)
                when (handle) {
                    "coach" -> listOf(older, younger).forEach {
                        tx.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')", it, member)
                    }
                    "half" -> tx.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')", older, member)
                }
            }
            players.forEachIndexed { index, id ->
                tx.execute("INSERT INTO members (id, first_name, last_name, date_of_birth) VALUES (?, ?, ?, DATE '2014-01-01')", id, "P$index", tag)
                tx.execute("INSERT INTO member_team_assignments (team_id, member_id) VALUES (?, ?)", younger, id)
            }
            tx.execute("INSERT INTO members (id, first_name, last_name, date_of_birth, archived_at) VALUES (?, 'Gone', ?, DATE '2014-01-01', now())",
                archived, tag)
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM teams WHERE id IN (?, ?)", older, younger)
                tx.execute("DELETE FROM members WHERE last_name = ?", tag)
                tx.execute("DELETE FROM accounts WHERE id = ANY(?::uuid[])", accounts.values.toTypedArray())
                tx.execute("DELETE FROM clubs WHERE id = ?", club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { checkContract(); module(sessions = sessions, cookiePolicy = cookies, publicOrigin = origin, database = requireNotNull(database)) }
        block()
    }

    private suspend fun ApplicationTestBuilder.bulk(handle: String, team: UUID, body: String): HttpResponse =
        client.request("/api/v1/teams/$team/bulk-assignments") {
            method = HttpMethod.Post
            header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            header(HttpHeaders.Origin, origin)
            header("X-CSRF-Token", csrf)
            header(HttpHeaders.ContentType, "application/json")
            setBody(body)
        }

    private fun ids(vararg members: UUID) = members.joinToString(",", "[", "]") { "\"$it\"" }

    @Test
    fun aCoachMovesATeamIntoTheNextAndOnlyWhereTheyManageBoth() = app {
        assertEquals(HttpStatusCode.Forbidden, bulk("none", older, "not json").status, "403 before the body is read")
        for (bad in listOf("""{"memberIds":[],"fromTeamId":null}""", """{"memberIds":${ids(players[0], players[0])},"fromTeamId":null}""",
                """{"memberIds":${ids(players[0])}}""", """{"memberIds":${ids(players[0])},"fromTeamId":"$older"}""",
                """{"memberIds":["x"],"fromTeamId":null}""",
                """{"memberIds":${ids(*Array(201) { UUID.randomUUID() })},"fromTeamId":null}""")) {
            assertEquals(HttpStatusCode.BadRequest, bulk("coach", older, bad).status, bad.take(60))
        }
        // Moving needs MANAGE_TEAMS on both teams; an unknown team is the same 403.
        val move = """{"memberIds":${ids(players[0], players[1], archived, UUID.randomUUID())},"fromTeamId":"$younger"}"""
        assertEquals(HttpStatusCode.Forbidden, bulk("half", older, move).status)
        assertEquals(HttpStatusCode.Forbidden, bulk("coach", UUID.randomUUID(), move).status)
        assertEquals(true, inTeam(younger, players[0]), "a refusal changes nothing")

        val moved = bulk("coach", older, move)
        assertEquals(HttpStatusCode.OK, moved.status, moved.bodyAsText())
        assertEquals("""{"added":2,"alreadyIn":0,"removed":2,"skipped":2}""", moved.bodyAsText())
        assertEquals(listOf(true, true, false, false), listOf(inTeam(older, players[0]), inTeam(older, players[1]),
            inTeam(younger, players[0]), inTeam(younger, players[1])))
        assertEquals(false, inTeam(older, archived))
        // A coach of this team only cannot take a member of a team they do not run (decision 102): skipped.
        val add = """{"memberIds":${ids(players[0], players[2])},"fromTeamId":null}"""
        assertEquals("""{"added":0,"alreadyIn":1,"removed":0,"skipped":1}""", bulk("half", older, add).bodyAsText())
        assertEquals(listOf(false, true), listOf(inTeam(older, players[2]), inTeam(younger, players[2])))
        // Running both, adding keeps the other team; those already in are counted.
        assertEquals("""{"added":1,"alreadyIn":1,"removed":0,"skipped":0}""", bulk("coach", older, add).bodyAsText())
        assertEquals(listOf(true, true), listOf(inTeam(older, players[2]), inTeam(younger, players[2])))
    }
}
