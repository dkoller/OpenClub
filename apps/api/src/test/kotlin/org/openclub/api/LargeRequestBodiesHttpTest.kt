package org.openclub.api

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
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
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import org.openclub.api.support.testApp
import java.io.File
import java.util.UUID

/** The routes that take more than the default 4 KiB (019 FR-007, decision 127), each at its exact limit. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LargeRequestBodiesHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val member = UUID.randomUUID()
    private val account = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val sessions = FakeSessions(mutableMapOf("manager" to account), csrf)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        database.sql { db ->
            db.insertClub(club, "Body Club", "body-$club")
            db.insertAccount(account, "body-$account")
            db.insertMember(member, "Body", "Manager", ADULT_BORN, accountId = account, email = "b@example.invalid", phone = "+41000000071")
            for (capability in listOf("MANAGE_TEAMS", "POST_ANNOUNCEMENTS", "MANAGE_FEES")) {
                db.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, ?)", member, capability)
            }
        }
    }

    @AfterAll
    fun cleanup() {
        if (database == null) return
        database.sql { db -> db.deleteMembers(member); db.deleteAccounts(account); db.deleteClub(club) }
        database?.close()
        database = null
    }

    /** [body] is valid JSON; trailing spaces bring it to exactly [bytes]. */
    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, body: String, bytes: Int): HttpResponse =
        client.request(path) {
            this.method = method
            header(HttpHeaders.Cookie, "${cookies.sessionName}=manager")
            header(HttpHeaders.Origin, origin)
            header("X-CSRF-Token", csrf)
            header(HttpHeaders.ContentType, "application/json")
            setBody(body.padEnd(bytes))
        }

    @Test
    fun eachLargerLimitAcceptsItsLastByteAndRefusesOneMore() = testApp(sessions, cookies, origin, database, block = {
        // Every target is unknown, so a body that is read and valid answers 404 (403 for a team move) and one that is too
        // long 400.
        val id = UUID.randomUUID()
        val event = """"kind":"MATCH","title":"Large","startsAt":"2030-01-05T10:00:00Z","endsAt":"2030-01-05T12:00:00Z""""
        val post = HttpMethod.Post
        val put = HttpMethod.Put
        val routes = listOf(
            Route(post, "/api/v1/teams/$id/events", "{$event}", 16),
            Route(put, "/api/v1/events/$id", "{$event,\"cancelled\":false}", 16),
            Route(post, "/api/v1/teams/$id/bulk-assignments", """{"memberIds":["$member"],"fromTeamId":null}""", 16, HttpStatusCode.Forbidden),
            Route(put, "/api/v1/events/$id/presence", """{"present":[]}""", 24),
            Route(put, "/api/v1/events/$id/squad", """{"memberIds":[],"meetAt":null,"meetingPoint":null}""", 24),
            Route(post, "/api/v1/announcements", """{"teamId":"$id","title":"Large","body":"Text"}""", 32),
            Route(put, "/api/v1/announcements/$id", """{"title":"Large","body":"Text"}""", 32),
            Route(post, "/api/v1/events/$id/messages", """{"audience":"ALL","subject":"Large","body":"Text"}""", 32),
            Route(post, "/api/v1/fee-periods/$id/payments", """{"payments":[{"reference":"RF18","paidOn":"2030-01-05"}]}""", 64),
        )
        val answers = routes.map { route ->
            val limit = route.kib * 1024
            Triple("${route.method.value} ${route.path}", send(route.method, route.path, route.body, limit).status,
                send(route.method, route.path, route.body, limit + 1).status)
        }
        assertEquals(routes.map { Triple("${it.method.value} ${it.path}", it.unknown, HttpStatusCode.BadRequest) }, answers)
    })

    @Test
    fun noOtherRouteRaisesTheLimit() {
        // Within the call, over several lines too: maxBytes by name, a constant ending in _BODY, or a plain number.
        val raised = Regex("""receiveJsonObject\((?:[^()]|\([^()]*\))*?(maxBytes|_BODY|,\s*\d)""")
        assertTrue(raised.containsMatchIn("receiveJsonObject(\n    setOf(\"a\"),\n    emptySet(),\n    8 * 1024)"))
        val found = File("src/main/kotlin/org/openclub/api").walkTopDown().filter { it.extension == "kt" && it.name != "JsonRequestBodies.kt" }
            .sumOf { raised.findAll(it.readText()).count() }
        assertEquals(9, found, "a new larger limit needs an owner decision, 019 FR-007 and a line in the test above")
    }

    private class Route(val method: HttpMethod, val path: String, val body: String, val kib: Int,
        val unknown: HttpStatusCode = HttpStatusCode.NotFound)
}
