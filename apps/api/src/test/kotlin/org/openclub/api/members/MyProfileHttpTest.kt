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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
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
import org.openclub.api.support.CHILD_BORN
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertIdentity
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import org.openclub.api.support.testApp
import java.util.UUID

/** My profile (OpenAPI 1.9.0): a member reads their own record and changes only their own email and phone. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MyProfileHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val team = UUID.randomUUID()
    private val otherTeam = UUID.randomUUID()
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)
    private fun count(query: String, vararg args: Any): Int = sql { (it.fetchValue(query, *args) as Number).toInt() }
    private fun version(handle: String): String =
        "\"" + (sql { it.fetchValue("SELECT row_version FROM members WHERE id = ?", memberOf.getValue(handle)) } as Number) + "\""

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { tx ->
            tx.insertClub(club, "Profile HTTP Club", "profile-http-$club")
            // "me" and "other" are verified members; "stranger" has a verified login but no member record;
            // "unverified" is a member whose login lost its identity.
            for (handle in listOf("me", "other", "stranger", "unverified")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                tx.insertAccount(account)
                if (handle != "unverified") tx.insertIdentity(account, "profile-$account")
                if (handle == "stranger") continue
                memberOf[handle] = UUID.randomUUID().also {
                    tx.execute(
                        """INSERT INTO members (id, account_id, first_name, last_name, date_of_birth, email, phone, gender, is_player)
                           VALUES (?, ?, ?, 'Profile', DATE '1985-05-06', ?, '+41000000010', 'diverse', TRUE)""",
                        it, account, handle, "$handle@example.invalid")
                }
            }
            tx.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Profile test ${team.toString().take(8)}")
            tx.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, memberOf.getValue("me"))
            // Another member's team must not show in "me"'s record.
            tx.execute("INSERT INTO teams (id, name) VALUES (?, ?)", otherTeam, "Profile other ${otherTeam.toString().take(8)}")
            tx.execute("INSERT INTO member_team_assignments VALUES (?, ?)", otherTeam, memberOf.getValue("other"))
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM audit_events WHERE target_member_id = ANY(?::uuid[])", memberOf.values.toTypedArray())
                tx.deleteMembers(memberOf.values)
                tx.deleteTeams(team, otherTeam)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.read(handle: String?): HttpResponse = client.request("/api/v1/me/profile") {
        method = HttpMethod.Get
        if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
    }

    private suspend fun ApplicationTestBuilder.change(
        handle: String?, body: String, ifMatch: String? = null, withOrigin: String? = origin, withCsrf: String? = csrf,
    ): HttpResponse = client.request("/api/v1/me/profile/contacts") {
        method = HttpMethod.Put
        if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
        if (withOrigin != null) header(HttpHeaders.Origin, withOrigin)
        if (withCsrf != null) header("X-CSRF-Token", withCsrf)
        if (ifMatch != null) header(HttpHeaders.IfMatch, ifMatch)
        header(HttpHeaders.ContentType, "application/json"); setBody(body)
    }

    private class Check { val failures = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) failures += "$label: expected $status but was ${response.status}"
            if (response.headers[HttpHeaders.CacheControl] != "no-store") failures += "$label: missing no-store"
        }
        fun done() = assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
    }

    private val contacts = """{"email":"me.new@example.invalid","phone":"+41000000011"}"""

    @Test
    fun aMemberReadsExactlyTheirOwnRecord() = app {
        val response = read("me")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        assertEquals(version("me"), response.headers[HttpHeaders.ETag])
        val body = Json.parseToJsonElement(response.bodyAsText()).jsonObject
        assertEquals(setOf("id", "firstName", "lastName", "dateOfBirth", "email", "phone", "gender", "isPlayer", "role", "teams", "listedPublicly", "jsPersonNumber"), body.keys)
        assertEquals(memberOf.getValue("me").toString(), body.getValue("id").jsonPrimitive.content)
        assertEquals("1985-05-06", body.getValue("dateOfBirth").jsonPrimitive.content)
        // Another test may have changed the name or contacts: compare with the stored row.
        val stored = sql { it.fetchOne("SELECT first_name, last_name, email, phone FROM members WHERE id = ?", memberOf.getValue("me"))!! }
        val (email, phone) = stored.get(2, String::class.java) to stored.get(3, String::class.java)
        assertEquals(stored.get(0, String::class.java), body.getValue("firstName").jsonPrimitive.content)
        assertEquals(stored.get(1, String::class.java), body.getValue("lastName").jsonPrimitive.content)
        assertEquals(email, body.getValue("email").jsonPrimitive.content)
        assertEquals(phone, body.getValue("phone").jsonPrimitive.content)
        assertEquals(true, body.getValue("isPlayer").jsonPrimitive.boolean)
        assertEquals(JsonNull, body.getValue("jsPersonNumber"))
        assertEquals("diverse", body.getValue("gender").jsonPrimitive.content)
        assertEquals("MEMBER", body.getValue("role").jsonPrimitive.content)
        val teams = body.getValue("teams").jsonArray.map { it.jsonObject }
        assertEquals(listOf(team.toString()), teams.map { it.getValue("id").jsonPrimitive.content })
        // Reading one's own record is not audited.
        assertEquals(0, count("SELECT COUNT(*) FROM audit_events WHERE target_member_id = ?", memberOf.getValue("me")))

        val check = Check()
        check.expect("no session", read(null), HttpStatusCode.Unauthorized)
        check.expect("login without member record", read("stranger"), HttpStatusCode.Forbidden)
        check.expect("member without verified identity", read("unverified"), HttpStatusCode.Forbidden)
        check.done()
    }

    @Test
    fun aMemberChangesOnlyTheirOwnContactsAtTheVersionTheyRead() = app {
        val me = memberOf.getValue("me")
        val read = read("me").headers[HttpHeaders.ETag]!!
        val check = Check()
        // Session, then Origin and CSRF, then membership: all before the body is looked at.
        check.expect("no session", change(null, contacts, read), HttpStatusCode.Unauthorized)
        check.expect("wrong origin", change("me", contacts, read, withOrigin = "https://evil.example.invalid"), HttpStatusCode.Forbidden)
        check.expect("no CSRF", change("me", contacts, read, withCsrf = null), HttpStatusCode.Forbidden)
        check.expect("no member record", change("stranger", "[]"), HttpStatusCode.Forbidden)
        check.expect("unverified member", change("unverified", "[]"), HttpStatusCode.Forbidden)
        // Then the body: only email and phone, in valid form.
        check.expect("other field", change("me", """{"firstName":"Changed"}""", read), HttpStatusCode.BadRequest)
        check.expect("role", change("me", """{"email":"a@example.invalid","role":"ADMIN"}""", read), HttpStatusCode.BadRequest)
        check.expect("bad email", change("me", """{"email":"not-an-email","phone":"+41000000011"}""", read), HttpStatusCode.BadRequest)
        // Then the version, then the club's rules (an adult keeps both email and phone).
        check.expect("no If-Match", change("me", contacts), HttpStatusCode.PreconditionRequired)
        check.expect("malformed If-Match", change("me", contacts, "*"), HttpStatusCode.PreconditionFailed)
        check.expect("other version", change("me", contacts, "\"999\""), HttpStatusCode.PreconditionFailed)
        check.expect("adult without phone", change("me", """{"email":"me@example.invalid"}""", read), HttpStatusCode.BadRequest)
        check.done()
        assertEquals("me@example.invalid", sql { it.fetchValue("SELECT email FROM members WHERE id = ?", me) })
        assertEquals(read, version("me"), "no refusal changed the record")
        assertEquals(0, count("SELECT COUNT(*) FROM audit_events WHERE event_type = 'SELF_CONTACTS_UPDATED' AND target_member_id = ?", me))

        val saved = change("me", contacts, read)
        assertEquals(HttpStatusCode.NoContent, saved.status)
        assertEquals(version("me"), saved.headers[HttpHeaders.ETag])
        val row = sql { it.fetchOne("SELECT first_name, email, phone, gender, is_player, role FROM members WHERE id = ?", me)!! }
        assertEquals(listOf("me", "me.new@example.invalid", "+41000000011", "diverse", true, "MEMBER"), row.intoList())
        assertEquals(1, count("""SELECT COUNT(*) FROM audit_events WHERE event_type = 'SELF_CONTACTS_UPDATED'
                                 AND actor_account_id = ? AND target_member_id = ?""", accounts.getValue("me"), me))
        assertEquals(memberOf.getValue("other").let { sql { db -> db.fetchValue("SELECT email FROM members WHERE id = ?", it) } },
            "other@example.invalid", "nobody else's record changes")

        // The version read before the change is now stale, and so is the new one after an editor's change.
        assertEquals(HttpStatusCode.PreconditionFailed, change("me", contacts, read).status)
        val next = saved.headers[HttpHeaders.ETag]!!
        sql { it.execute("UPDATE members SET last_name = 'Edited' WHERE id = ?", me) }
        assertEquals(HttpStatusCode.PreconditionFailed, change("me", contacts, next).status)
        assertEquals(1, count("SELECT COUNT(*) FROM audit_events WHERE event_type = 'SELF_CONTACTS_UPDATED' AND target_member_id = ?", me))
    }

    private suspend fun ApplicationTestBuilder.listing(
        handle: String?, path: String, body: String, ifMatch: String?, withCsrf: String? = csrf,
    ): HttpResponse = client.request(path) {
        method = HttpMethod.Put
        if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
        header(HttpHeaders.Origin, origin)
        if (withCsrf != null) header("X-CSRF-Token", withCsrf)
        if (ifMatch != null) header(HttpHeaders.IfMatch, ifMatch)
        header(HttpHeaders.ContentType, "application/json"); setBody(body)
    }

    private suspend fun ApplicationTestBuilder.publicNames(): List<String> =
        Json.parseToJsonElement(client.request("/api/v1/public/members").bodyAsText()).jsonArray
            .map { it.jsonObject.getValue("displayName").jsonPrimitive.content }

    @Test
    fun aMemberOrAnEditorTakesANameOffThePublicList() = app {
        // OpenAPI 1.15.0, controller decision C5. "other" hides themself; as an editor, "other" also hides a minor
        // who cannot sign in. Never "me", whose audit trail another test expects to be empty.
        val other = memberOf.getValue("other")
        val minor = UUID.randomUUID().also { memberOf["listing-minor"] = it }
        sql { it.insertMember(minor, "Listingminor", "Child", CHILD_BORN) }
        val self = "/api/v1/me/profile/public-listing"
        val forMinor = "/api/v1/members/$minor/public-listing"
        val hide = """{"listedPublicly":false}"""
        try {
            assertTrue("other Profile" in publicNames() && "Listingminor C." in publicNames(), "listed by default")
            assertTrue(Json.parseToJsonElement(read("other").bodyAsText()).jsonObject.getValue("listedPublicly").jsonPrimitive.boolean)

            val check = Check()
            check.expect("no session", listing(null, self, hide, version("other")), HttpStatusCode.Unauthorized)
            check.expect("no CSRF", listing("other", self, hide, version("other"), withCsrf = null), HttpStatusCode.Forbidden)
            check.expect("no member record", listing("stranger", self, hide, "\"1\""), HttpStatusCode.Forbidden)
            check.expect("a string is not a boolean", listing("other", self, """{"listedPublicly":"false"}""", version("other")), HttpStatusCode.BadRequest)
            check.expect("extra key", listing("other", self, """{"listedPublicly":false,"email":null}""", version("other")), HttpStatusCode.BadRequest)
            check.expect("no If-Match", listing("other", self, hide, null), HttpStatusCode.PreconditionRequired)
            check.expect("stale If-Match", listing("other", self, hide, "\"999999\""), HttpStatusCode.PreconditionFailed)
            check.expect("not an editor", listing("other", forMinor, hide, version("listing-minor")), HttpStatusCode.Forbidden)
            check.done()
            assertEquals(0, count("SELECT COUNT(*) FROM audit_events WHERE event_type = 'PUBLIC_LISTING_CHANGED' AND target_member_id = ANY(?::uuid[])",
                arrayOf(other, minor)), "a refusal changes nothing")

            val hidden = listing("other", self, hide, version("other"))
            assertEquals(HttpStatusCode.NoContent, hidden.status)
            assertEquals(version("other"), hidden.headers[HttpHeaders.ETag])
            assertFalse("other Profile" in publicNames(), "a hidden member is not on the public list")
            assertFalse(Json.parseToJsonElement(read("other").bodyAsText()).jsonObject.getValue("listedPublicly").jsonPrimitive.boolean)

            sql { it.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, 'EDIT_MEMBERS')", other) }
            check.expect("editor, stale", listing("other", forMinor, hide, "\"999999\""), HttpStatusCode.PreconditionFailed)
            check.expect("editor, unknown member", listing("other", "/api/v1/members/${UUID.randomUUID()}/public-listing", hide, "\"1\""), HttpStatusCode.NotFound)
            check.expect("editor", listing("other", forMinor, hide, version("listing-minor")), HttpStatusCode.NoContent)
            check.done()
            assertFalse("Listingminor C." in publicNames())
            assertEquals(HttpStatusCode.NoContent,
                listing("other", forMinor, """{"listedPublicly":true}""", version("listing-minor")).status)
            assertTrue("Listingminor C." in publicNames(), "the editor can list the member again")
            assertEquals(1, count("SELECT COUNT(*) FROM audit_events WHERE event_type = 'PUBLIC_LISTING_CHANGED' AND target_member_id = ? AND actor_account_id = ?",
                other, accounts.getValue("other")))
            assertEquals(2, count("SELECT COUNT(*) FROM audit_events WHERE event_type = 'PUBLIC_LISTING_CHANGED' AND target_member_id = ?", minor))
        } finally {
            sql {
                it.execute("DELETE FROM club_capability_grants WHERE member_id = ?", other)
                it.execute("UPDATE members SET listed_publicly = TRUE WHERE id = ?", other)
            }
        }
    }
}
