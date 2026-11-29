package org.openclub.api.notifications

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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

/** Undelivered emails (OpenAPI 1.43.0): EDIT_MEMBERS only, the last 30 days, dismissing, and the 30-day cleanup. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EmailFailureHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val sessions = object : BrowserSessionOperations {
        override suspend fun read(handle: String?): ActiveSession? = accounts[handle]?.let { ActiveSession(it, csrf) }
        override suspend fun logout(handle: String?, csrfToken: String?) = LogoutResult.UNAUTHENTICATED
    }

    private fun <T> sql(block: (DSLContext) -> T): T = runBlocking { requireNotNull(database).onDatabaseThread(block) }

    @BeforeAll
    fun fixture() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        database = requireNotNull(DatabaseRuntime.openIfConfigured(env))
        sql { db ->
            db.execute("INSERT INTO clubs (id, name, slug) VALUES (?, 'Mail Failure Club', ?)", club, "mail-failure-$club")
            for (handle in listOf("editor", "member")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                db.execute("INSERT INTO accounts (id) VALUES (?)", account)
                db.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                              VALUES (?, ?, 'https://issuer.example.invalid', ?)""", UUID.randomUUID(), account, "mail-failure-$account")
                memberOf[handle] = UUID.randomUUID().also {
                    db.execute("""INSERT INTO members (id, account_id, first_name, last_name, date_of_birth, email, phone, role)
                                  VALUES (?, ?, ?, 'Mailer', DATE '1980-01-01', 'a@example.invalid', '+41000000000', ?)""",
                        it, account, handle, if (handle == "editor") "ADMIN" else "MEMBER")
                }
            }
            db.execute("INSERT INTO club_capability_grants VALUES (?, 'EDIT_MEMBERS')", memberOf.getValue("editor"))
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM email_outbox WHERE member_id = ANY(?::uuid[])", memberOf.values.toTypedArray())
                tx.execute("DELETE FROM club_capability_grants WHERE member_id = ANY(?::uuid[])", memberOf.values.toTypedArray())
                tx.execute("DELETE FROM members WHERE id = ANY(?::uuid[])", memberOf.values.toTypedArray())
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

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String?): HttpResponse =
        client.request(path) {
            this.method = method
            if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            if (method != HttpMethod.Get) { header(HttpHeaders.Origin, origin); header("X-CSRF-Token", csrf) }
        }

    private suspend fun HttpResponse.items(): List<JsonObject> {
        assertEquals(HttpStatusCode.OK, status, bodyAsText())
        return Json.parseToJsonElement(bodyAsText()).jsonObject.getValue("items").jsonArray.map { it.jsonObject }
    }

    /** A message given up [daysAgo] days ago, as MailWorker.settle leaves it. */
    private fun givenUp(subject: String, daysAgo: Int): UUID = UUID.randomUUID().also {
        sql { db ->
            db.execute("""INSERT INTO email_outbox (id, member_id, kind, subject, body, attempts, failed_at, created_at)
                          VALUES (?, ?, 'ANNOUNCEMENT', ?, '', ?, now() - make_interval(days => ?), now() - make_interval(days => ?))""",
                it, memberOf.getValue("member"), subject, MailWorker.MAX_ATTEMPTS, daysAgo, daysAgo)
        }
    }

    @Test
    fun editorsSeeAndDismissUndeliveredEmails() = app {
        val recent = givenUp("Failure recent", 1)
        givenUp("Failure old", 31)
        val pending = UUID.randomUUID()
        sql { it.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (?, ?, 'ANNOUNCEMENT', 'Failure pending', 'Text')", pending, memberOf.getValue("member")) }

        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/email-failures", "member").status)
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/email-failures", null).status)
        val list = send(HttpMethod.Get, "/api/v1/email-failures", "editor").items().filter { it.getValue("subject").jsonPrimitive.content.startsWith("Failure") }
        assertEquals(listOf("Failure recent"), list.map { it.getValue("subject").jsonPrimitive.content }, "neither the old nor the pending one")
        assertEquals(setOf("id", "memberId", "firstName", "lastName", "subject", "failedAt"), list.single().keys)
        assertEquals(memberOf.getValue("member").toString(), list.single().getValue("memberId").jsonPrimitive.content)

        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Delete, "/api/v1/email-failures/$recent", "member").status)
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Delete, "/api/v1/email-failures/nope", "editor").status)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Delete, "/api/v1/email-failures/$pending", "editor").status, "not given up")
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, "/api/v1/email-failures/$recent", "editor").status)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Delete, "/api/v1/email-failures/$recent", "editor").status, "dismissed already")
        assertTrue(send(HttpMethod.Get, "/api/v1/email-failures", "editor").items().none { it.getValue("subject").jsonPrimitive.content.startsWith("Failure") })

        // Given-up messages stay 30 days (not 2), then the cleanup removes them.
        val kept = givenUp("Failure kept", 5)
        sql { MailWorker.cleanup(it) }
        val left = sql { db -> db.fetch("SELECT id FROM email_outbox WHERE member_id = ?", memberOf.getValue("member")).map { it.get(0, UUID::class.java) } }
        assertTrue(kept in left && recent in left, "kept for 30 days")
        assertEquals(3, left.size, "the 31-day-old one is gone; the pending one stays")
    }
}
