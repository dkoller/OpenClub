package org.openclub.api.notifications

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
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.checkContract
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.module
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.sql
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.util.UUID

/** Push (OpenAPI 1.33.0): subscriptions, the inbox the woken device reads, and which devices are woken. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
class PushHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val memberOf = mutableMapOf<String, UUID>()
    private val endpoint = "https://fcm.googleapis.com/fcm/send/${UUID.randomUUID()}"
    private val push: PushConfig = run {
        val out = ByteArrayOutputStream()
        val previous = System.out
        System.setOut(PrintStream(out))
        try { main() } finally { System.setOut(previous) }
        val lines = out.toString().lines().filter { it.isNotBlank() }.associate { it.substringBefore('=') to it.substringAfter('=') }
        requireNotNull(PushConfig.fromEnvironment(lines + mapOf("OPENCLUB_PUSH_SUBJECT" to "mailto:club@example.invalid",
            "OPENCLUB_PUSH_HOSTS" to "fcm.googleapis.com")))
    }
    private val sessions = FakeSessions(accounts, csrf)

    private fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { db ->
            db.insertClub(club, "Push Club", "push-$club")
            for (handle in listOf("phone", "other")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                db.insertAccount(account, "push-$account")
                memberOf[handle] = UUID.randomUUID().also {
                    // A minor needs no email; push alone must be enough to receive notifications.
                    db.insertMember(it, handle, "Push", "CURRENT_DATE - 5000", accountId = account)
                }
            }
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM email_outbox WHERE member_id = ANY(?::uuid[])", memberOf.values.toTypedArray())
                tx.execute("DELETE FROM announcements WHERE title IN ('Push news', 'Mail news', 'After unsubscribing', 'Retry news', 'Retry news two')")
                tx.deleteMembers(memberOf.values)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(notifier: Notifier = Notifier(null, origin, push), block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { checkContract(); module(sessions = sessions, cookiePolicy = cookies, publicOrigin = origin, database = requireNotNull(database), notifier = notifier) }
        block()
    }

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
    fun aDeviceSubscribesOnlyOnTheOperatorsPushHosts() = app {
        val status = send(HttpMethod.Get, "/api/v1/me/push", "phone").json()
        assertTrue(status.getValue("enabled").jsonPrimitive.boolean)
        assertEquals(push.publicKey, status.getValue("publicKey").jsonPrimitive.content)
        for (bad in listOf("https://evil.example/x", "http://fcm.googleapis.com/x", "https://169.254.169.254/x")) {
            assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Put, "/api/v1/me/push-subscriptions", "phone", """{"endpoint":"$bad"}""").status, bad)
        }
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "/api/v1/me/push-subscriptions", "phone", """{"endpoint":"$endpoint"}""").status)
        assertEquals(1, send(HttpMethod.Get, "/api/v1/me/push", "phone").json().getValue("devices").jsonPrimitive.int)
        // At most five devices per member: the oldest are dropped.
        repeat(6) { send(HttpMethod.Put, "/api/v1/me/push-subscriptions", "other", """{"endpoint":"https://fcm.googleapis.com/fcm/send/other-$it"}""") }
        assertEquals(5, send(HttpMethod.Get, "/api/v1/me/push", "other").json().getValue("devices").jsonPrimitive.int)
        assertEquals((1..5).map { "https://fcm.googleapis.com/fcm/send/other-$it" }.toSet(),
            sql { db -> db.fetch("SELECT endpoint FROM push_subscriptions WHERE endpoint LIKE '%/send/other-%'").map { it.get(0, String::class.java) }.toSet() },
            "the newest five stay")
        assertEquals(HttpStatusCode.Unauthorized, send(HttpMethod.Get, "/api/v1/me/push", null).status)
    }

    @Test
    @Order(2)
    fun aMessageWakesTheDeviceOnceAndTheDeviceReadsOnlyItsOwnInbox() = app {
        // A club-wide announcement is queued for both members, who have a device; one also has an email address,
        // but the club sends no email (no SMTP host, FR-005).
        val notifier = Notifier(null, origin, push)
        sql { it.execute("UPDATE members SET email = 'other@push.example.invalid' WHERE id = ?", memberOf.getValue("other")) }
        assertEquals(false, send(HttpMethod.Get, "/api/v1/me/notifications", "other").json().getValue("emailEnabled").jsonPrimitive.boolean,
            "without an SMTP host email is off, even with push")
        sql { db ->
            val id = UUID.randomUUID()
            db.execute("INSERT INTO announcements (id, title, body, show_until) VALUES (?, 'Push news', 'Synthetic', CURRENT_DATE + 7)", id)
            notifier.announcementPosted(db, id)
        }
        val endpoints = sql { MailWorker.dueEndpoints(it, 100_000) }
        assertTrue(endpoint in endpoints, endpoints.toString())
        assertEquals(6, endpoints.size, "one device of the first member and five of the second")
        assertTrue(sql { MailWorker.dueEndpoints(it, 100_000) }.none { it == endpoint }, "each message wakes devices only once")
        val inbox = send(HttpMethod.Get, "/api/v1/me/push-inbox", "phone").json().getValue("items").jsonArray.map { it.jsonObject }
        assertEquals(1, inbox.size)
        assertTrue(inbox.single().getValue("subject").jsonPrimitive.content.contains("Push news"))
        assertEquals(setOf("kind", "subject", "createdAt"), inbox.single().keys)
        assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Get, "/api/v1/me/push-inbox?since=yesterday", "phone").status)
        // Push-only recipients get no stored text (security review 2026-11-26), nor does anyone while the club sends no email.
        assertEquals(listOf(""), sql { db -> db.fetch("SELECT DISTINCT body FROM email_outbox WHERE member_id = ANY(?::uuid[])",
            memberOf.values.toTypedArray()).map { it.get(0, String::class.java) } }, "queued for both, with no text")
        assertTrue(sql { it.fetchOne("SELECT 1 FROM email_outbox WHERE member_id = ?", memberOf.getValue("other")) != null })
        // With email on, the member with an address gets the text; the push-only one still gets none.
        val mailing = Notifier(requireNotNull(MailConfig.fromEnvironment(mapOf("OPENCLUB_SMTP_HOST" to "mail.example.invalid",
            "OPENCLUB_SMTP_USERNAME" to "u", "OPENCLUB_SMTP_PASSWORD" to "p", "OPENCLUB_SMTP_FROM" to "club@example.invalid"))), origin, push)
        sql { db ->
            val id = UUID.randomUUID()
            db.execute("INSERT INTO announcements (id, title, body, show_until) VALUES (?, 'Mail news', 'Synthetic', CURRENT_DATE + 7)", id)
            mailing.announcementPosted(db, id)
        }
        val texts = sql { db -> db.fetch("SELECT member_id, body FROM email_outbox WHERE subject LIKE '%Mail news%'")
            .associate { it.get(0, UUID::class.java) to it.get(1, String::class.java) } }
        assertEquals("", texts[memberOf.getValue("phone")], "push-only: no stored text")
        assertTrue("Synthetic" in texts.getValue(memberOf.getValue("other")), "with an address and email on: the text")
        // A device that keeps failing is dropped after MAX_FAILURES failures in a row; a success resets the count.
        val flaky = "https://fcm.googleapis.com/fcm/send/other-5"
        val exists = { sql { it.fetchOne("SELECT 1 FROM push_subscriptions WHERE endpoint = ?", flaky) != null } }

        // What a new message does before its first attempt (dueEndpoints).
        fun newMessageFails(status: Int) = sql {
            it.execute("UPDATE push_subscriptions SET retries = 0 WHERE endpoint = ?", flaky)
            MailWorker.record(it, flaky, status)
        }
        repeat(MailWorker.MAX_FAILURES - 1) { newMessageFails(0) }
        repeat(20) { sql { MailWorker.record(it, flaky, 503) } }
        assertTrue(exists(), "repeated attempts for one message do not count")
        sql { MailWorker.record(it, flaky, 201) }
        repeat(MailWorker.MAX_FAILURES - 1) { newMessageFails(429) }
        assertTrue(exists(), "the success reset the count")
        newMessageFails(500)
        assertFalse(exists(), "the tenth message in a row that fails deletes it")
    }

    @Test
    @Order(3)
    fun aDeviceWhosePushServiceIsUnavailableIsTriedAgain() {
        val device = "https://fcm.googleapis.com/fcm/send/other-4"
        fun state() = sql { it.fetchOne("SELECT retries, round(extract(epoch FROM retry_at - now()) / 60)::int, failures FROM push_subscriptions WHERE endpoint = ?", device) }!!
            .let { Triple(it.get(0, Int::class.java), it.get(1) as Int?, it.get(2, Int::class.java)) }
        fun due() = sql { it.execute("UPDATE push_subscriptions SET retry_at = now() WHERE endpoint = ?", device) }
        fun wake(status: Int): Int {
            var calls = 0
            runBlocking { MailWorker.wakeDevices(requireNotNull(database), PushSender { if (it == device) { synchronized(this) { calls++ }; status } else 201 }, 100_000) }
            return calls
        }
        fun announce(title: String) = sql { db ->
            val id = UUID.randomUUID()
            db.execute("INSERT INTO announcements (id, title, body, show_until) VALUES (?, ?, 'Synthetic', CURRENT_DATE + 7)", id, title)
            Notifier(null, origin, push).announcementPosted(db, id)
        }
        announce("Retry news")
        assertEquals(1, wake(503))
        assertEquals(Triple(1, 1, 1), state(), "one failure, next attempt in a minute")
        assertEquals(0, wake(503), "not before it is due")
        for ((n, minutes) in listOf(2 to 5, 3 to 15, 4 to 60)) {
            due()
            assertEquals(1, wake(0))
            assertEquals(Triple(n, minutes, 1), state(), "growing waits, still one failure")
        }
        due()
        assertEquals(1, wake(503))
        assertEquals(Triple(5, null, 1), state(), "given up until the next message")
        assertEquals(0, wake(201))
        // The next message starts over: a new failure, and the first wait again.
        announce("Retry news two")
        assertEquals(1, wake(503))
        assertEquals(Triple(1, 1, 2), state())
        // A call that breaks in an unexpected way counts as no answer and does not lose the other devices' results.
        due()
        runBlocking { MailWorker.wakeDevices(requireNotNull(database), PushSender { if (it == device) error("broken") else 201 }, 100_000) }
        assertEquals(Triple(2, 5, 2), state())
        // A crash between claiming and recording: the lease ends and the device is tried again.
        due()
        assertTrue(device in sql { MailWorker.dueEndpoints(it, 100_000) })
        assertEquals(60, state().second, "leased")
        due()
        assertEquals(1, wake(201))
        assertEquals(Triple(0, null, 0), state(), "a success clears everything")
    }

    @Test
    @Order(4)
    fun unsubscribingAndPushOff() = app {
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Delete, "/api/v1/me/push-subscriptions", "phone", """{"endpoint":"$endpoint"}""").status)
        assertEquals(0, send(HttpMethod.Get, "/api/v1/me/push", "phone").json().getValue("devices").jsonPrimitive.int)
        // A message queued afterwards wakes no device of theirs: nothing is sent to the old endpoint.
        sql { db ->
            val id = UUID.randomUUID()
            db.execute("INSERT INTO announcements (id, title, body, show_until) VALUES (?, 'After unsubscribing', 'Synthetic', CURRENT_DATE + 7)", id)
            Notifier(null, origin, push).announcementPosted(db, id)
        }
        assertTrue(sql { MailWorker.dueEndpoints(it, 100_000) }.none { it == endpoint }, "no push goes to the removed device")
    }

    @Test
    @Order(5)
    fun withoutPushConfigurationNothingSubscribes() = app(Notifier.DISABLED) {
        assertEquals(false, send(HttpMethod.Get, "/api/v1/me/push", "phone").json().getValue("enabled").jsonPrimitive.boolean)
        assertEquals(HttpStatusCode.Conflict, send(HttpMethod.Put, "/api/v1/me/push-subscriptions", "phone", """{"endpoint":"$endpoint"}""").status)
    }
}
