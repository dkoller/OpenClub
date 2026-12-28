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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.checkContract
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.module
import org.openclub.api.notifications.MailConfig
import org.openclub.api.notifications.MailWorker
import org.openclub.api.notifications.Notifier
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import java.util.UUID

/**
 * OpenAPI 1.45.0 (decisions 90-92): invitations by email, singly and in bulk; an invitation that makes the invitee a
 * guardian on acceptance; a child's join request that creates and invites the parent.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class InvitationJourneyHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val members = mutableListOf<UUID>()
    private val notifier = Notifier(requireNotNull(MailConfig.fromEnvironment(mapOf(
        "OPENCLUB_SMTP_HOST" to "mail.example.invalid", "OPENCLUB_SMTP_USERNAME" to "u", "OPENCLUB_SMTP_PASSWORD" to "p",
        "OPENCLUB_SMTP_FROM" to "club@example.invalid"))), origin)
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { tx ->
            tx.insertClub(club, "Journey Club", "journey-$club")
            for (handle in listOf("editor", "plain", "parent", "linked-parent")) account(tx, handle)
            val editor = member(tx, "Edi", "Tor", "1980-01-01", "editor@journey.example.invalid", accounts.getValue("editor"), "ADMIN")
            member(tx, "Plain", "Member", "1981-01-01", "plain@journey.example.invalid", accounts.getValue("plain"))
            member(tx, "Linda", "Linked", "1982-01-01", "linked@journey.example.invalid", accounts.getValue("linked-parent"))
            tx.execute("INSERT INTO club_capability_grants VALUES (?, 'EDIT_MEMBERS')", editor)
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                val ids = tx.fetch("SELECT id FROM members WHERE email LIKE '%@journey.example.invalid' OR last_name = 'Journeykid'")
                    .map { it.get(0, UUID::class.java) } + members
                tx.execute("DELETE FROM join_requests WHERE email LIKE '%@journey.example.invalid'")
                tx.execute("DELETE FROM email_outbox WHERE member_id = ANY(?::uuid[])", ids.toTypedArray())
                tx.execute("DELETE FROM audit_events WHERE target_member_id = ANY(?::uuid[])", ids.toTypedArray())
                tx.deleteMembers(ids)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun account(tx: DSLContext, handle: String) = UUID.randomUUID().also { account ->
        accounts[handle] = account
        tx.insertAccount(account, "journey-$account")
    }

    private fun member(
        tx: DSLContext, first: String, last: String, born: String, email: String?, account: UUID? = null, role: String = "MEMBER",
    ) = UUID.randomUUID().also {
        members += it
        tx.execute("""INSERT INTO members (id, account_id, first_name, last_name, date_of_birth, email, phone, role)
                      VALUES (?, ?, ?, ?, ?::date, ?, ?, ?)""", it, account, first, last, born, email,
            if (email == null) null else "+41000000000", role)
    }

    private fun child(first: String) = sql { member(it, first, "Journeykid", "2016-05-05", null) }

    private fun app(withMail: Boolean = true, block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { checkContract()
            module(sessions = sessions, cookiePolicy = cookies, publicOrigin = origin, database = requireNotNull(database),
                notifier = if (withMail) notifier else Notifier.DISABLED)
        }
        block()
    }

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String, body: String? = null): HttpResponse =
        client.request(path) {
            this.method = method
            header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            header(HttpHeaders.Origin, origin)
            header("X-CSRF-Token", csrf)
            if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
        }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

    private fun invitationMails(member: UUID): List<String> = sql { db ->
        db.fetch("SELECT body FROM email_outbox WHERE member_id = ? AND kind = 'INVITATION' ORDER BY created_at", member)
            .map { it.get(0, String::class.java) }
    }

    @Test
    fun aRevokedInvitationsWaitingEmailIsNotSent() = app {
        // Independent review 2026-12-04: revoking takes the unsent email with it, so a corrected address gets no dead link.
        val invitee = sql { member(it, "Rhea", "Revoked", "1985-05-05", "rhea@journey.example.invalid") }
        val path = "/api/v1/members/$invitee/invitation"
        assertEquals(HttpStatusCode.Created, send(HttpMethod.Post, path, "editor", """{"sendEmail":true}""").status)
        assertEquals(1, invitationMails(invitee).size)
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, path, "editor").status)
        assertEquals(emptyList<String>(), invitationMails(invitee), "the revoked invitation's email is gone")
    }

    @Test
    fun anInvitationGoesOutByEmailAndMakesTheInviteeAGuardian() = app {
        val parent = sql { member(it, "Paula", "Parent", "1984-02-02", "paula@journey.example.invalid") }
        val lea = child("Lea")
        val adult = sql { member(it, "Adam", "Adult", "1983-03-03", "adam@journey.example.invalid") }
        val full = child("Full")
        sql { db ->
            listOf("1970-01-01", "1971-01-01").forEach { born ->
                val guardian = member(db, "G", "Uardian", born, "g$born@journey.example.invalid", account(db, "g$born"))
                db.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", full, guardian)
            }
        }
        val path = "/api/v1/members/$parent/invitation"
        // A child with two guardians, an adult in place of a child, and the member themselves are refused.
        for (bad in listOf(full, adult, parent)) {
            val refused = send(HttpMethod.Post, path, "editor", """{"sendEmail":true,"guardianOf":["$bad"]}""")
            assertEquals(HttpStatusCode.Conflict, refused.status)
            assertEquals("guardian", refused.json().getValue("code").jsonPrimitive.content)
        }
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, path, "editor", """{"guardianOf":"$lea"}""").status)
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, path, "editor", """{"sendEmail":"yes"}""").status)
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, path, "plain", """{"sendEmail":true}""").status)

        val created = send(HttpMethod.Post, path, "editor", """{"sendEmail":true,"guardianOf":["$lea"]}""")
        assertEquals(HttpStatusCode.Created, created.status)
        val body = created.json()
        assertTrue(body.getValue("emailed").jsonPrimitive.boolean)
        val secret = body.getValue("secret").jsonPrimitive.content
        val mail = invitationMails(parent).single()
        assertTrue(mail.contains("$origin/#invite=$secret"), "the email carries the link")
        assertTrue(mail.contains("Lea"), "and names the child")
        // The worker addresses an invitation to the not-yet-linked member, and to nobody once linked.
        assertEquals("paula@journey.example.invalid", sql { db -> MailWorker.claim(db, 1000) }
            .single { it.body.contains(secret) }.address)

        sql { account(it, "paula") }
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Post, "/api/v1/invitations/accept", "paula", """{"secret":"$secret"}""").status)
        assertEquals(1, sql { db ->
            db.fetchValue("SELECT count(*) FROM member_guardianships WHERE minor_member_id = ? AND guardian_member_id = ?", lea, parent) as Number
        }.toInt(), "accepting made Paula Lea's guardian")
        assertEquals(1, sql { db ->
            db.fetchValue("SELECT count(*) FROM audit_events WHERE event_type = 'GUARDIAN_LINKED' AND target_member_id = ? AND actor_account_id = ?",
                lea, accounts.getValue("editor")) as Number
        }.toInt(), "audited with the attesting editor as actor")
        sql { it.execute("UPDATE email_outbox SET next_attempt_at = now(), attempts = 1 WHERE member_id = ? AND kind = 'INVITATION'", parent) }
        assertNull(sql { db -> MailWorker.claim(db, 1000) }.single { it.body.contains(secret) }.address,
            "a linked member gets no invitation email")
    }

    /** A second editor, whose right a test takes away again. Returns their member ID. */
    private fun secondEditor(handle: String): UUID = sql { db ->
        val member = member(db, "Second", "Editor", "1979-09-09", "$handle@journey.example.invalid", account(db, handle))
        db.execute("INSERT INTO club_capability_grants VALUES (?, 'EDIT_MEMBERS')", member)
        member
    }

    private fun guardianship(minor: UUID, guardian: UUID) = sql { db ->
        db.fetchOne("SELECT 1 FROM member_guardianships WHERE minor_member_id = ? AND guardian_member_id = ?", minor, guardian) != null
    }

    @Test
    fun childrenNamedByAnEditorWhoLostTheRightAreNotLinked() = app {
        // Security review 2026-12-03: a removed editor cannot use an invitation they created to become a child's guardian.
        val second = secondEditor("leaving")
        val parent = sql { member(it, "Olga", "Outdated", "1983-03-04", "olga@journey.example.invalid") }
        val kid = child("Otto")
        val created = send(HttpMethod.Post, "/api/v1/members/$parent/invitation", "leaving", """{"guardianOf":["$kid"]}""")
        assertEquals(HttpStatusCode.Created, created.status)
        val secret = created.json().getValue("secret").jsonPrimitive.content
        sql { it.execute("DELETE FROM club_capability_grants WHERE member_id = ?", second) }
        sql { account(it, "olga") }
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Post, "/api/v1/invitations/accept", "olga", """{"secret":"$secret"}""").status)
        assertEquals(accounts.getValue("olga"), sql { it.fetchValue("SELECT account_id FROM members WHERE id = ?", parent) },
            "the sign-in is linked as before")
        assertFalse(guardianship(kid, parent), "but the child is not, as nobody with the right attests it any more")
    }

    @Test
    fun aChildAddedByAnApplicationIsAttestedByTheEditorWhoAcceptedIt() = app {
        // Security review 2026-12-03: the child joins the parent's open invitation, attested by the accepting editor.
        val second = secondEditor("creator")
        val parent = sql { member(it, "Rita", "Reader", "1985-05-06", "rita@journey.example.invalid") }
        val created = send(HttpMethod.Post, "/api/v1/members/$parent/invitation", "creator")
        assertEquals(HttpStatusCode.Created, created.status)
        val secret = created.json().getValue("secret").jsonPrimitive.content
        sql { it.execute("UPDATE clubs SET join_requests_open = TRUE") }
        val applied = client.request("/api/v1/public/join-requests") {
            method = HttpMethod.Post
            header(HttpHeaders.Origin, origin)
            header(HttpHeaders.ContentType, "application/json")
            setBody("""{"kind":"CHILD","firstName":"Remo","lastName":"Journeykid","dateOfBirth":"2017-02-02",
                "email":"rita@journey.example.invalid","phone":"+41790000001","parentFirstName":"Rita","parentLastName":"Reader",
                "parentDateOfBirth":"1985-05-06","acceptedPrivacyNotice":true,"website":""}""")
        }
        assertEquals(HttpStatusCode.Accepted, applied.status)
        val request = sql { db -> db.fetchValue("SELECT id FROM join_requests WHERE email = 'rita@journey.example.invalid'") as UUID }
        val accepted = send(HttpMethod.Post, "/api/v1/join-requests/$request/accept", "editor").json()
        val kid = UUID.fromString(accepted.getValue("memberId").jsonPrimitive.content)
        assertEquals(parent.toString(), accepted.getValue("parentMemberId").jsonPrimitive.content)
        // The invitation's creator loses the right; the accepting editor still has it, so the child is linked.
        sql { it.execute("DELETE FROM club_capability_grants WHERE member_id = ?", second) }
        sql { account(it, "rita") }
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Post, "/api/v1/invitations/accept", "rita", """{"secret":"$secret"}""").status)
        assertTrue(guardianship(kid, parent))
        assertEquals(accounts.getValue("editor"), sql { db ->
            db.fetchValue("SELECT actor_account_id FROM audit_events WHERE event_type = 'GUARDIAN_LINKED' AND target_member_id = ?", kid)
        }, "the audit names the editor who accepted the application")
    }

    @Test
    fun theApplicationsListShowsWhoWouldBecomeTheGuardian() = app {
        // OpenAPI 1.47.0 (decision 101): the same match as accepting, shown before Accept.
        sql { it.execute("UPDATE clubs SET join_requests_open = TRUE") }
        sql { db ->
            member(db, "Tina", "Twin", "1980-01-01", "twins@journey.example.invalid")
            member(db, "Toni", "Twin", "1981-01-01", "TWINS@journey.example.invalid")
        }
        suspend fun apply(email: String, kid: String, parentBirth: String = "1980-02-02") = assertEquals(HttpStatusCode.Accepted,
            client.request("/api/v1/public/join-requests") {
                method = HttpMethod.Post
                header(HttpHeaders.Origin, origin)
                header(HttpHeaders.ContentType, "application/json")
                setBody("""{"kind":"CHILD","firstName":"$kid","lastName":"Journeykid","dateOfBirth":"2017-03-03","email":"$email",
                    "phone":"+41790000002","parentFirstName":"Paul","parentLastName":"Preview",
                    "parentDateOfBirth":"$parentBirth","acceptedPrivacyNotice":true,"website":""}""")
            }.status)
        apply("Linked@journey.example.invalid", "Pre")
        apply("twins@journey.example.invalid", "Duo")
        apply("fresh@journey.example.invalid", "Neu", "1987-07-07")
        // NONE: a request sent before 1.52.0 without the parent's birth date (the form requires it since).
        sql { it.execute("""INSERT INTO join_requests (id, kind, first_name, last_name, date_of_birth, email, phone,
                                parent_first_name, parent_last_name) VALUES (gen_random_uuid(), 'CHILD', 'Solo', 'Journeykid',
                                DATE '2017-03-03', 'nobody@journey.example.invalid', '+41790000002', 'Paul', 'Preview')""") }
        val listed = send(HttpMethod.Get, "/api/v1/join-requests", "editor").json().getValue("items").jsonArray.map { it.jsonObject }
        fun parent(email: String) = listed.single { it.getValue("email").jsonPrimitive.content == email }.getValue("parent").jsonObject
        val linked = parent("Linked@journey.example.invalid")
        assertEquals("MEMBER", linked.getValue("status").jsonPrimitive.content)
        val member = linked.getValue("member").jsonObject
        assertEquals(listOf("Linda", "Linked", "linked@journey.example.invalid", "true"),
            listOf("firstName", "lastName", "email", "signsIn").map { member.getValue(it).jsonPrimitive.content })
        assertEquals(listOf("SEVERAL", "NEW", "NONE"), listOf("twins", "fresh", "nobody").map {
            parent("$it@journey.example.invalid").getValue("status").jsonPrimitive.content
        })
        assertEquals(kotlinx.serialization.json.JsonNull, parent("fresh@journey.example.invalid").getValue("member"))
    }

    @Test
    fun sendingByEmailNeedsAClubThatSendsEmail() {
        val quiet = sql { member(it, "Quinn", "Quiet", "1985-04-04", "quinn@journey.example.invalid") }
        val someone = sql { member(it, "Sam", "Someone", "1986-05-05", "sam@journey.example.invalid") }
        app {
            // Without a body: the link only, as before, and nothing is emailed.
            val plain = send(HttpMethod.Post, "/api/v1/members/$quiet/invitation", "editor")
            assertEquals(HttpStatusCode.Created, plain.status)
            assertFalse(plain.json().getValue("emailed").jsonPrimitive.boolean)
            assertEquals(0, invitationMails(quiet).size)
        }
        app(withMail = false) {
            val off = send(HttpMethod.Post, "/api/v1/members/$someone/invitation", "editor", """{"sendEmail":true}""")
            assertEquals("email_off", off.json().getValue("code").jsonPrimitive.content)
            assertEquals(HttpStatusCode.Conflict, send(HttpMethod.Post, "/api/v1/invitations/bulk", "editor").status)
        }
    }

    @Test
    fun everyoneWhoCanBeInvitedIsInvitedOnce() = app {
        val first = sql { member(it, "Bea", "Bulk", "1987-06-06", "bea@journey.example.invalid") }
        // Each of these has an address, so only the eligibility filter keeps them out.
        val minor = sql { member(it, "Bulkkid", "Journeykid", "2016-05-05", "kid@journey.example.invalid") }
        val archived = sql { member(it, "Gone", "Bulk", "1980-01-01", "gone@journey.example.invalid")
            .also { id -> it.execute("UPDATE members SET archived_at = now() WHERE id = ?", id) } }
        val admin = sql { member(it, "Ada", "Bulk", "1980-01-01", "ada@journey.example.invalid", role = "ADMIN") }
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, "/api/v1/invitations/bulk", "plain").status)
        val result = send(HttpMethod.Post, "/api/v1/invitations/bulk", "editor")
        assertEquals(HttpStatusCode.OK, result.status)
        val counts = result.json()
        assertTrue(counts.getValue("sent").jsonPrimitive.int >= 1)
        assertTrue(counts.getValue("withoutEmail").jsonPrimitive.int >= 0)
        assertEquals(1, invitationMails(first).size)
        assertEquals(0, invitationMails(sql { db ->
            db.fetchValue("SELECT id FROM members WHERE email = 'plain@journey.example.invalid'") as UUID
        }).size, "a member who signs in already is not invited")
        assertEquals(0, invitationMails(minor).size, "children are never invited")
        assertEquals(0, invitationMails(archived).size, "archived members are never invited")
        assertEquals(0, invitationMails(admin).size, "administrators are never invited")
        val again = send(HttpMethod.Post, "/api/v1/invitations/bulk", "editor").json()
        assertEquals(0, again.getValue("sent").jsonPrimitive.int, "a second run invites nobody twice")
        assertEquals(1, invitationMails(first).size)
    }

    @Test
    fun aChildsJoinRequestCreatesAndInvitesTheParent() = app {
        sql { it.execute("UPDATE clubs SET join_requests_open = TRUE") }
        suspend fun apply(email: String, parentBirth: String?, kid: String = "Mia") = client.request("/api/v1/public/join-requests") {
            method = HttpMethod.Post
            header(HttpHeaders.Origin, origin)
            header(HttpHeaders.ContentType, "application/json")
            setBody("""{"kind":"CHILD","firstName":"$kid","lastName":"Journeykid","dateOfBirth":"2017-01-01","email":"$email",
                "phone":"+41790000000","parentFirstName":"Pia","parentLastName":"Journeyparent",
                ${parentBirth?.let { "\"parentDateOfBirth\":\"$it\"," } ?: ""}"acceptedPrivacyNotice":true,"website":""}""")
        }
        fun requestId(email: String) = sql { db -> db.fetchValue("SELECT id FROM join_requests WHERE email = ?", email) as UUID }

        // A parent's birth date that is not of adult age is refused.
        assertEquals(HttpStatusCode.BadRequest, apply("young@journey.example.invalid", "2015-01-01").status)

        // A new parent: created, and invited by email as the child's guardian.
        assertEquals(HttpStatusCode.Accepted, apply("pia@journey.example.invalid", "1988-08-08").status)
        val listed = send(HttpMethod.Get, "/api/v1/join-requests", "editor")
        assertTrue(listed.bodyAsText().contains("\"parentDateOfBirth\":\"1988-08-08\""))
        val accepted = send(HttpMethod.Post, "/api/v1/join-requests/${requestId("pia@journey.example.invalid")}/accept", "editor").json()
        val parent = UUID.fromString(accepted.getValue("parentMemberId").jsonPrimitive.content)
        assertTrue(accepted.getValue("invitationEmailed").jsonPrimitive.boolean)
        assertTrue(invitationMails(parent).single().contains("Mia"))
        assertEquals("1988-08-08", sql { db -> db.fetchValue("SELECT date_of_birth::text FROM members WHERE id = ?", parent) })
        fun invitedFor(parent: UUID, child: UUID) = sql { db ->
            (db.fetchValue("""SELECT count(*) FROM member_invitation_minors im JOIN member_invitations i ON i.id = im.invitation_id
                              WHERE i.member_id = ? AND im.minor_member_id = ?""", parent, child) as Number).toInt()
        }
        assertEquals(1, invitedFor(parent, UUID.fromString(accepted.getValue("memberId").jsonPrimitive.content)),
            "the invitation names the child")

        // An existing parent who does not sign in and has no open invitation: invited by email, naming the child.
        val nora = sql { member(it, "Nora", "Noaccount", "1985-05-05", "nora@journey.example.invalid") }
        assertEquals(HttpStatusCode.Accepted, apply("nora@journey.example.invalid", "1985-05-05", "Noe").status)
        val invited = send(HttpMethod.Post, "/api/v1/join-requests/${requestId("nora@journey.example.invalid")}/accept", "editor").json()
        assertEquals(nora.toString(), invited.getValue("parentMemberId").jsonPrimitive.content, "the existing member is the parent")
        assertTrue(invited.getValue("invitationEmailed").jsonPrimitive.boolean)
        assertTrue(invitationMails(nora).single().contains("Noe"))
        val noe = UUID.fromString(invited.getValue("memberId").jsonPrimitive.content)
        assertEquals(1, invitedFor(nora, noe), "the invitation names the child")
        assertNull(sql { db -> db.fetchOne("SELECT 1 FROM member_guardianships WHERE minor_member_id = ?", noe) },
            "the guardianship waits until the invitation is accepted")

        // A parent who already signs in becomes the guardian at once; nothing is emailed.
        assertEquals(HttpStatusCode.Accepted, apply("linked@journey.example.invalid", "1979-09-09", "Max").status)
        val direct = send(HttpMethod.Post, "/api/v1/join-requests/${requestId("linked@journey.example.invalid")}/accept", "editor").json()
        val linked = UUID.fromString(direct.getValue("parentMemberId").jsonPrimitive.content)
        assertFalse(direct.getValue("invitationEmailed").jsonPrimitive.boolean)
        val kid = UUID.fromString(direct.getValue("memberId").jsonPrimitive.content)
        assertNotNull(sql { db ->
            db.fetchOne("SELECT 1 FROM member_guardianships WHERE minor_member_id = ? AND guardian_member_id = ?", kid, linked)
        })
        assertEquals(0, invitationMails(linked).size)

        // 1.52.0 (decision 118): without the parent's birth date the application is refused, so no child is left
        // without a parent (accepting such an older request is refused in JoinRequestHttpTest).
        assertEquals(HttpStatusCode.BadRequest, apply("unknown@journey.example.invalid", null, "Mo").status)
        assertEquals(0, sql { db -> (db.fetchValue("SELECT count(*) FROM join_requests WHERE email = 'unknown@journey.example.invalid'") as Number).toInt() })
    }
}
