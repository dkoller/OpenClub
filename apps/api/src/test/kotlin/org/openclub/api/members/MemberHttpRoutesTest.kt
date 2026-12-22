package org.openclub.api.members

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jooq.DSLContext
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
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertIdentity
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import org.openclub.api.support.testApp
import java.util.UUID

/**
 * The member routes as a signed-in administrator uses them (OpenAPI 1.x): the order in which a request is refused,
 * what a created or listed member shows, renaming and the public list, archiving, and the live revocation of a grant
 * or an identity. Each test makes its own members, so the order they run in does not matter; the two revocation
 * tests use an actor of their own, because they take the actor's rights away.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MemberHttpRoutesTest {
    private var database: DatabaseRuntime? = null
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val club = UUID.randomUUID()
    private val accounts = mutableMapOf<String, UUID>()
    private val members = mutableMapOf<String, UUID>()
    private val made = mutableListOf<UUID>()
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { db ->
            db.insertClub(club, "Synthetic", "admin-$club")
            // admin: the actor of most tests. other: signed in, no member rights. writer and reader: actors that the
            // two revocation tests take rights from.
            for ((handle, role) in listOf("admin" to "ADMIN", "other" to "MEMBER", "writer" to "ADMIN", "reader" to "ADMIN")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                db.insertAccount(account)
                members[handle] = UUID.randomUUID().also {
                    db.insertMember(it, handle.replaceFirstChar(Char::uppercase), if (handle == "admin") "Admin" else "Person", ADULT_BORN,
                        accountId = account, email = "$handle@example.invalid", phone = "+41000000000", role = role)
                }
                if (handle != "other") db.insertIdentity(account, "member-http-$account")
            }
            for (handle in listOf("admin", "writer", "reader")) {
                db.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, 'VIEW_MEMBER_DIRECTORY'), (?, 'EDIT_MEMBERS')",
                    members.getValue(handle), members.getValue(handle))
            }
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        sql {
            it.deleteMembers(made)
            it.deleteMembers(members.values)
            it.deleteAccounts(accounts.values)
            it.deleteClub(club)
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.send(
        method: HttpMethod, path: String, handle: String? = null, body: String? = null,
        withCsrf: Boolean = true, fromOrigin: String = origin,
    ): HttpResponse = client.request(path) {
        this.method = method
        if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
        if (method != HttpMethod.Get) {
            header(HttpHeaders.Origin, fromOrigin)
            if (withCsrf) header("X-CSRF-Token", csrf)
        }
        if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
    }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

    /** Creates a member through the route as [handle] and remembers it for cleanup. */
    private suspend fun ApplicationTestBuilder.create(firstName: String, lastName: String, handle: String = "admin"): UUID {
        val response = send(HttpMethod.Post, "/api/v1/members", handle, """{"firstName":"$firstName","lastName":"$lastName","dateOfBirth":"2013-01-01"}""")
        assertEquals(HttpStatusCode.Created, response.status, response.bodyAsText())
        return UUID.fromString(response.json().getValue("id").jsonPrimitive.content).also { made += it }
    }

    @Test
    fun aRequestIsRefusedForSessionThenRightThenOriginAndCsrfThenBody() = app {
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/members").status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/members", "other").status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/members", "admin", "{}", withCsrf = false).status)
        assertEquals(HttpStatusCode.Forbidden,
            send(HttpMethod.Post, "/api/v1/members", "admin", "{}", fromOrigin = "https://attacker.example.invalid").status)
        assertEquals(HttpStatusCode.BadRequest,
            send(HttpMethod.Post, "/api/v1/members", "admin", """{"firstName":"Nina","lastName":"Example"}""").status)
    }

    @Test
    fun anAdultNeedsBothEmailAndPhone() = app {
        // Decision 122: one of the two is not enough.
        val email = ""","email":"ada@example.invalid" """
        val phone = ""","phone":"+41790000009" """
        fun adult(contacts: String) = """{"firstName":"Ada","lastName":"Both","dateOfBirth":"1990-01-01"$contacts}"""
        for (contacts in listOf("", email, phone)) {
            assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, "/api/v1/members", "admin", adult(contacts)).status, contacts)
        }
        val created = send(HttpMethod.Post, "/api/v1/members", "admin", adult(email + phone))
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        made += UUID.fromString(created.json().getValue("id").jsonPrimitive.content)
    }

    @Test
    fun aClubMayRequirePlayerGenderWhileItStaysOptionalForOthersAndOutOfTheDirectory() = app {
        sql { it.execute("UPDATE clubs SET gender_required_for_players = TRUE WHERE id = ?", club) }
        try {
            assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, "/api/v1/members", "admin",
                """{"firstName":"Faye","lastName":"Synthetic","dateOfBirth":"2014-01-01","isPlayer":true}""").status)
            val created = send(HttpMethod.Post, "/api/v1/members", "admin",
                """{"firstName":"Faye","lastName":"Synthetic","dateOfBirth":"2014-01-01","isPlayer":true,"gender":"Synthetic test value"}""")
            assertEquals(HttpStatusCode.Created, created.status)
            val player = UUID.fromString(created.json().getValue("id").jsonPrimitive.content).also { made += it }
            val list = send(HttpMethod.Get, "/api/v1/members?q=Faye", "admin")
            assertEquals(HttpStatusCode.OK, list.status)
            assertFalse(list.bodyAsText().contains("Synthetic test value"))
            assertEquals(true, sql { it.fetchOne("SELECT is_player FROM members WHERE id = ?", player)?.get(0, Boolean::class.java) })
        } finally {
            sql { it.execute("UPDATE clubs SET gender_required_for_players = FALSE WHERE id = ?", club) }
        }
    }

    @Test
    fun aCreatedMemberIsListedAndReadByNameOnlyAndInputErrorsAreUniform() = app {
        val create = send(HttpMethod.Post, "/api/v1/members", "admin", """{"firstName":"Nina","lastName":"Private","dateOfBirth":"2013-01-01"}""")
        assertEquals(HttpStatusCode.Created, create.status)
        val createdBody = create.json()
        // OpenAPI MemberReference: never echo birth date or adult/minor contacts.
        assertEquals(setOf("id"), createdBody.keys)
        val id = UUID.fromString(createdBody.getValue("id").jsonPrimitive.content).also { made += it }
        assertEquals("/api/v1/members/$id", create.headers[HttpHeaders.Location])

        val list = send(HttpMethod.Get, "/api/v1/members?q=Nina", "admin")
        assertEquals(HttpStatusCode.OK, list.status)
        val page = list.json()
        // The unpaginated M1 response must match MemberPage without private fields.
        assertEquals(setOf("items"), page.keys)
        val items = page.getValue("items").jsonArray
        assertEquals(1, items.size)
        assertEquals(setOf("id", "firstName", "lastName", "teams"), items.first().jsonObject.keys)
        assertEquals(id.toString(), items.first().jsonObject.getValue("id").jsonPrimitive.content)
        assertFalse(list.bodyAsText().contains("2013-01-01"))

        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/members/$id", "other").status)
        val summary = send(HttpMethod.Get, "/api/v1/members/$id", "admin").also { assertEquals(HttpStatusCode.OK, it.status) }.json()
        assertEquals(setOf("id", "firstName", "lastName"), summary.keys)
        assertEquals("Private", summary.getValue("lastName").jsonPrimitive.content)

        // The documented optional empty filter is a valid unfiltered read.
        assertEquals(HttpStatusCode.OK, send(HttpMethod.Get, "/api/v1/members?q=", "admin").status)
        // Invalid UUIDs fail input validation; valid-but-unknown IDs stay 404.
        val malformed = send(HttpMethod.Get, "/api/v1/members/not-a-uuid", "admin")
        assertEquals(HttpStatusCode.BadRequest, malformed.status)
        val invalid = malformed.json()
        assertEquals(setOf("code", "message"), invalid.keys)
        assertEquals("invalid", invalid.getValue("code").jsonPrimitive.content)
        assertEquals("Request rejected", invalid.getValue("message").jsonPrimitive.content)
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Get, "/api/v1/members/${UUID.randomUUID()}", "admin").status)
        // Every kind of input error gets the very same answer, so none reveals which rule failed.
        val answers = listOf(
            """{"firstName":"Nina","lastName":"Private","dateOfBirth":"2013-13-01"}""",
            """{"firstName":"Nina","dateOfBirth":"2013-01-01"}""",
            """{"firstName":"Nina","lastName":"Private","dateOfBirth":"2013-01-01","secret":true}""",
            """{"firstName":7,"lastName":"Private","dateOfBirth":"2013-01-01"}""",
            "not json",
        ).map { body -> send(HttpMethod.Post, "/api/v1/members", "admin", body).let { it.status to it.json() } }
        assertEquals(setOf(HttpStatusCode.BadRequest to invalid), answers.toSet())
    }

    @Test
    fun aRenamedMemberShowsOnlyAnInitialInThePublicList() = app {
        val id = create("Nora", "Private")
        assertEquals(HttpStatusCode.NoContent,
            send(HttpMethod.Patch, "/api/v1/members/$id", "admin", """{"firstName":"Nora","lastName":"Renamed"}""").status)
        val public = send(HttpMethod.Get, "/api/v1/public/members")
        assertEquals(HttpStatusCode.OK, public.status)
        val entries = Json.parseToJsonElement(public.bodyAsText()).jsonArray
        assertTrue(entries.isNotEmpty())
        assertTrue(entries.all { it.jsonObject.keys == setOf("displayName") })
        assertTrue(public.bodyAsText().contains("Nora R."))
        assertFalse(public.bodyAsText().contains("Renamed"))
        assertFalse(public.bodyAsText().contains(id.toString()))
        // The club's name for visitors: the name only, never cached (1.35.0).
        val profile = send(HttpMethod.Get, "/api/v1/public/club")
        assertEquals(HttpStatusCode.OK, profile.status)
        assertEquals("""{"name":"Synthetic","brandColor":null,"accentColor":null,"headingStyle":"standard","buttonShape":"standard","logoVersion":null}""",
            profile.bodyAsText())
        assertEquals("no-store", profile.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun anArchivedMemberLeavesTheListsAndNobodyCanArchiveThemselvesOrTwice() = app {
        val id = create("Nell", "Private")
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Post, "/api/v1/members/$id/archive", "admin").status)
        assertFalse(send(HttpMethod.Get, "/api/v1/public/members").bodyAsText().contains("Nell"))
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Get, "/api/v1/members/$id", "admin").status)
        // Gone from the directory too, not only from the public list.
        val directory = send(HttpMethod.Get, "/api/v1/members?q=Nell", "admin")
        assertEquals(HttpStatusCode.OK, directory.status)
        assertFalse(directory.bodyAsText().contains(id.toString()))
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Post, "/api/v1/members/$id/archive", "admin").status)
        assertEquals(HttpStatusCode.Conflict, send(HttpMethod.Post, "/api/v1/members/${members.getValue("admin")}/archive", "admin").status)
    }

    @Test
    fun aLiveSessionLosesARevokedWriteGrantKeepsReadingAndWritesAgainOnceItIsRestored() = app {
        // A live session must not retain a revoked write capability. Revocation must leave the independent directory
        // read grant usable, and restoring the write grant must allow that same session to write again.
        val writer = members.getValue("writer")
        sql { it.execute("DELETE FROM club_capability_grants WHERE member_id = ? AND capability = 'EDIT_MEMBERS'", writer) }
        assertEquals(HttpStatusCode.OK, send(HttpMethod.Get, "/api/v1/members?q=Synthetic", "writer").status)
        assertEquals(HttpStatusCode.Forbidden,
            send(HttpMethod.Patch, "/api/v1/members/$writer", "writer", """{"firstName":"ShouldNotChange","lastName":"Person"}""").status)
        assertEquals("Writer", sql { it.fetchOne("SELECT first_name FROM members WHERE id = ?", writer)?.get(0, String::class.java) })
        sql { it.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, 'EDIT_MEMBERS')", writer) }
        assertEquals(HttpStatusCode.NoContent,
            send(HttpMethod.Patch, "/api/v1/members/$writer", "writer", """{"firstName":"Writer","lastName":"Person"}""").status)
    }

    @Test
    fun aRevokedDirectoryGrantOrIdentityDeniesEverySubsequentRequest() = app {
        val reader = members.getValue("reader")
        // Revoking the directory grant immediately denies subsequent requests.
        sql { it.execute("DELETE FROM club_capability_grants WHERE member_id = ? AND capability = 'VIEW_MEMBER_DIRECTORY'", reader) }
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/members", "reader").status)
        // With the grant back but the identity gone, nothing works, reads and writes alike.
        val target = UUID.randomUUID().also { made += it }
        sql {
            it.insertMember(target, "Revocation", "Target", "DATE '2014-01-01'")
            it.execute("INSERT INTO club_capability_grants VALUES (?, 'VIEW_MEMBER_DIRECTORY')", reader)
            it.execute("DELETE FROM account_identities WHERE account_id = ?", accounts.getValue("reader"))
        }
        val list = send(HttpMethod.Get, "/api/v1/members", "reader")
        assertEquals(HttpStatusCode.Forbidden, list.status)
        assertFalse(list.bodyAsText().contains("Synthetic"))
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Get, "/api/v1/members/$reader", "reader").status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/members", "reader",
            """{"firstName":"Denied","lastName":"Unverified","dateOfBirth":"2013-01-01"}""").status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/members/$target/archive", "reader").status)
        assertNull(sql { it.fetchValue("SELECT archived_at FROM members WHERE id = ?", target) })
        assertEquals(HttpStatusCode.Forbidden,
            send(HttpMethod.Patch, "/api/v1/members/$reader", "reader", """{"firstName":"Denied","lastName":"IdentityRevoked"}""").status)
        assertEquals(0, sql { it.fetchValue("SELECT COUNT(*) FROM members WHERE first_name = 'Denied'")?.toString()?.toInt() })
    }
}
