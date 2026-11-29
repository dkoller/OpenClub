package org.openclub.api.auth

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
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.checkContract
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.module
import java.util.UUID

/** A person's own sign-ins (OpenAPI 1.43.0): the list, ending one and ending all others, never someone else's. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class SignInHttpTest {
    private var database: DatabaseRuntime? = null
    private val origin = "http://localhost:5173"
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val anna = UUID.randomUUID()
    private val ben = UUID.randomUUID()

    private fun <T> sql(block: (DSLContext) -> T): T = runBlocking { requireNotNull(database).onDatabaseThread(block) }

    @BeforeAll
    fun fixture() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        database = requireNotNull(DatabaseRuntime.openIfConfigured(env))
        sql { db ->
            for (account in listOf(anna, ben)) {
                // Accounts without a member record: sign-ins belong to the account.
                db.execute("INSERT INTO accounts (id) VALUES (?)", account)
                db.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                              VALUES (?, ?, 'https://issuer.example.invalid', ?)""", UUID.randomUUID(), account, "signin-$account")
            }
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking { db.onDatabaseThread { it.execute("DELETE FROM accounts WHERE id IN (?, ?)", anna, ben) } }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val db = requireNotNull(database)
        application { checkContract(); module(sessions = PostgresBrowserSessions(db), cookiePolicy = cookies, publicOrigin = origin, database = db) }
        block()
    }

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, session: IssuedSession?, csrf: String? = session?.csrfToken): HttpResponse =
        client.request(path) {
            this.method = method
            if (session != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=${session.handle}")
            if (method != HttpMethod.Get) { header(HttpHeaders.Origin, origin); if (csrf != null) header("X-CSRF-Token", csrf) }
        }

    private suspend fun HttpResponse.items(): List<JsonObject> {
        assertEquals(HttpStatusCode.OK, status, bodyAsText())
        return Json.parseToJsonElement(bodyAsText()).jsonObject.getValue("items").jsonArray.map { it.jsonObject }
    }

    @Test
    fun deviceNamesComeOnlyFromTheFixedLists() {
        assertEquals("Firefox on Windows", AuthSessions.Device.label(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0"))
        assertEquals("Chrome on Android", AuthSessions.Device.label(
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"))
        assertEquals("Safari on iPhone", AuthSessions.Device.label(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1"))
        assertEquals("Edge on Windows", AuthSessions.Device.label("Mozilla/5.0 (Windows NT 10.0) Chrome/131.0 Safari/537.36 Edg/131.0"))
        assertNull(AuthSessions.Device.label("curl/8.5 <script>"))
        assertNull(AuthSessions.Device.label(null))
    }

    @Test
    fun aPersonSeesAndEndsOnlyTheirOwnSignIns() = app {
        val phone = sql { AuthSessions(it).create(anna, "Chrome on Android") }
        val laptop = sql { AuthSessions(it).create(anna, "Firefox on Windows") }
        val tablet = sql { AuthSessions(it).create(anna, null) }
        val other = sql { AuthSessions(it).create(ben, "Safari on Mac") }

        val list = send(HttpMethod.Get, "/api/v1/me/sessions", phone).items()
        assertEquals(3, list.size)
        assertTrue(list.first().getValue("current").jsonPrimitive.boolean, "the current one first")
        assertEquals("Chrome on Android", list.first().getValue("device").jsonPrimitive.content)
        assertEquals(setOf("id", "current", "device", "signedInAt", "lastUsedAt", "endsAt"), list.first().keys)
        val laptopId = list.single { it.getValue("device").jsonPrimitive.content == "Firefox on Windows" }.getValue("id").jsonPrimitive.content
        val currentId = list.first().getValue("id").jsonPrimitive.content
        val bensId = send(HttpMethod.Get, "/api/v1/me/sessions", other).items().single().getValue("id").jsonPrimitive.content

        // Writes need the CSRF token; a malformed ID is 400; someone else's, the current one and an unknown one are 404.
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Delete, "/api/v1/me/sessions/$laptopId", phone, csrf = null).status)
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Delete, "/api/v1/me/sessions/not-a-uuid", phone).status)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Delete, "/api/v1/me/sessions/$bensId", phone).status)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Delete, "/api/v1/me/sessions/$currentId", phone).status)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Delete, "/api/v1/me/sessions/${UUID.randomUUID()}", phone).status)

        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, "/api/v1/me/sessions/$laptopId", phone).status)
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/me/sessions", laptop).status, "the laptop is signed out")
        assertEquals(2, send(HttpMethod.Get, "/api/v1/me/sessions", phone).items().size)

        val ended = send(HttpMethod.Post, "/api/v1/me/sessions/sign-out-others", phone)
        assertEquals(HttpStatusCode.OK, ended.status)
        assertEquals(1, Json.parseToJsonElement(ended.bodyAsText()).jsonObject.getValue("ended").jsonPrimitive.int)
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/me/sessions", tablet).status)
        assertEquals(1, send(HttpMethod.Get, "/api/v1/me/sessions", phone).items().size, "this device stays signed in")
        assertEquals(1, send(HttpMethod.Get, "/api/v1/me/sessions", other).items().size, "Ben's sign-in is untouched")
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/me/sessions", null).status)
    }
}
