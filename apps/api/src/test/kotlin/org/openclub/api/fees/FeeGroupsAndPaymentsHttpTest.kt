package org.openclub.api.fees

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
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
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
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.auth.LogoutResult
import org.openclub.api.checkContract
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.module
import java.util.UUID

/** OpenAPI 1.46.0: fee periods with group amounts (decision 96) and fees marked paid from a bank file (decision 97). */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FeeGroupsAndPaymentsHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "x".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val accounts = mutableMapOf<String, UUID>()
    private val tag = UUID.randomUUID().toString().take(8)
    private lateinit var treasurer: UUID
    private val adult = UUID.randomUUID()
    private val player = UUID.randomUUID()
    private val child = UUID.randomUUID()
    private val sessions = object : BrowserSessionOperations {
        override suspend fun read(handle: String?): ActiveSession? = accounts[handle]?.let { ActiveSession(it, csrf) }
        override suspend fun logout(handle: String?, csrfToken: String?) = LogoutResult.UNAUTHENTICATED
    }

    private fun <T> sql(block: (DSLContext) -> T): T = runBlocking { requireNotNull(database).onDatabaseThread(block) }
    private fun count(query: String, vararg args: Any): Int = sql { (it.fetchValue(query, *args) as Number).toInt() }

    @BeforeAll
    fun fixture() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        database = requireNotNull(DatabaseRuntime.openIfConfigured(env))
        sql { tx ->
            tx.execute("INSERT INTO clubs (id, name, slug) VALUES (?, 'Fee Groups Club', ?)", club, "fee-groups-$club")
            for (handle in listOf("treasurer", "plain")) {
                val account = UUID.randomUUID().also { accounts[handle] = it }
                tx.execute("INSERT INTO accounts (id) VALUES (?)", account)
                tx.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                              VALUES (?, ?, 'https://issuer.example.invalid', ?)""", UUID.randomUUID(), account, "groups-$account")
                val member = UUID.randomUUID()
                if (handle == "treasurer") treasurer = member
                tx.execute("""INSERT INTO members (id, account_id, first_name, last_name, date_of_birth, email, phone)
                              VALUES (?, ?, ?, ?, DATE '1980-01-01', 'g@example.invalid', '+41000000050')""", member, account, handle, tag)
            }
            tx.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, 'MANAGE_FEES')", treasurer)
            tx.execute("""INSERT INTO members (id, first_name, last_name, date_of_birth, email, phone, is_player) VALUES
                          (?, 'Ada', ?, DATE '1985-01-01', 'ada@example.invalid', '+41000000051', FALSE),
                          (?, 'Pia', ?, DATE '1990-01-01', 'pia@example.invalid', '+41000000052', TRUE)""", adult, tag, player, tag)
            tx.execute("INSERT INTO members (id, first_name, last_name, date_of_birth, is_player) VALUES (?, 'Kim', ?, DATE '2016-01-01', TRUE)",
                child, tag)
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM fee_periods WHERE name LIKE ?", "Groups $tag%")
                tx.execute("DELETE FROM audit_events WHERE target_member_id IN (SELECT id FROM members WHERE last_name = ?)", tag)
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

    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, path: String, handle: String, body: String? = null): HttpResponse =
        client.request(path) {
            this.method = method
            header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            if (method != HttpMethod.Get) { header(HttpHeaders.Origin, origin); header("X-CSRF-Token", csrf) }
            if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
        }

    private suspend fun HttpResponse.json(): JsonObject = Json.parseToJsonElement(bodyAsText()).jsonObject

    private suspend fun ApplicationTestBuilder.period(name: String, extra: String = ""): UUID {
        val created = send(HttpMethod.Post, "/api/v1/fee-periods", "treasurer",
            """{"name":"Groups $tag $name","dueDate":"2030-03-31","amountCents":18000$extra}""")
        assertEquals(HttpStatusCode.Created, created.status, created.bodyAsText())
        return UUID.fromString(created.json().getValue("id").jsonPrimitive.content)
    }

    private fun amount(period: UUID, member: UUID): Int? = sql { db ->
        (db.fetchValue("SELECT amount_cents FROM member_fees WHERE period_id = ? AND member_id = ?", period, member) as Number?)?.toInt()
    }

    @Test
    fun aPeriodChargesChildrenAndPlayersTheirOwnAmountAndZeroMeansNoFee() = app {
        for (bad in listOf(""","childAmountCents":"80"""", ""","playerAmountCents":-1""", ""","childAmountCents":1.5""", ""","other":1""")) {
            assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, "/api/v1/fee-periods", "treasurer",
                """{"name":"Groups $tag bad","dueDate":"2030-03-31","amountCents":18000$bad}""").status, bad)
        }
        val grouped = period("grouped", ""","childAmountCents":0,"playerAmountCents":22000""")
        assertEquals(18000, amount(grouped, adult))
        assertEquals(22000, amount(grouped, player))
        assertNull(amount(grouped, child), "a group at 0 pays no fee and is not included")
        val listed = send(HttpMethod.Get, "/api/v1/fee-periods", "treasurer").json().getValue("items").jsonArray.map { it.jsonObject }
            .single { it.getValue("id").jsonPrimitive.content == grouped.toString() }
        assertEquals("0", listed.getValue("childAmountCents").jsonPrimitive.content)
        assertEquals("22000", listed.getValue("playerAmountCents").jsonPrimitive.content)
        val excluded = send(HttpMethod.Get, "/api/v1/fee-periods/$grouped/fees?status=excluded", "treasurer").json()
            .getValue("items").jsonArray.map { it.jsonObject.getValue("memberId").jsonPrimitive.content }
        assertTrue(child.toString() in excluded, "the child can still be included by hand")

        // Without groups everyone pays the base amount, as before.
        val plain = period("plain", ""","childAmountCents":null""")
        assertEquals(listOf(18000, 18000, 18000), listOf(amount(plain, adult), amount(plain, player), amount(plain, child)))
        val plainListed = send(HttpMethod.Get, "/api/v1/fee-periods", "treasurer").json().getValue("items").jsonArray.map { it.jsonObject }
            .single { it.getValue("id").jsonPrimitive.content == plain.toString() }
        assertEquals(JsonNull, plainListed.getValue("childAmountCents"))
    }

    @Test
    fun aBankFilesReferencesMarkOpenFeesPaidOnce() = app {
        val period = period("payments")
        fun reference(member: UUID, qr: Boolean): String = sql { db ->
            val periodNo = (db.fetchValue("SELECT reference_no FROM fee_periods WHERE id = ?", period) as Number).toInt()
            val feeNo = (db.fetchValue("SELECT reference_no FROM member_fees WHERE period_id = ? AND member_id = ?", period, member) as Number).toInt()
            if (qr) SwissPayments.display(SwissPayments.qrReference(periodNo, feeNo)) else SwissPayments.creditorReference(periodNo, feeNo).lowercase()
        }
        val path = "/api/v1/fee-periods/$period/payments"
        assertEquals(HttpStatusCode.Forbidden, send(HttpMethod.Post, path, "plain", "{}").status, "403 before the body is read")
        for (bad in listOf("""{"payments":[]}""", """{"payments":[{"reference":"RF-1","paidOn":"2030-01-05"}]}""",
                """{"payments":[{"reference":"RF18","paidOn":"5.1.2030"}]}""", """{"payments":[{"reference":"RF18","paidOn":"2030-01-05","x":1}]}""",
                """{"payments":[${(1..501).joinToString(",") { """{"reference":"RF18","paidOn":"2030-01-05"}""" }}]}""")) {
            assertEquals(HttpStatusCode.BadRequest, send(HttpMethod.Post, path, "treasurer", bad).status, bad.take(80))
        }
        assertEquals(HttpStatusCode.NotFound, send(HttpMethod.Post, "/api/v1/fee-periods/${UUID.randomUUID()}/payments", "treasurer",
            """{"payments":[{"reference":"RF18","paidOn":"2030-01-05"}]}""").status)

        // The QR form with spaces, the creditor form in lower case, the same fee twice and a stranger's reference.
        val body = """{"payments":[{"reference":"${reference(adult, qr = true)}","paidOn":"2030-01-05"},
            {"reference":"${reference(player, qr = false)}","paidOn":"2030-01-06"},
            {"reference":"${reference(adult, qr = false)}","paidOn":"2030-01-07"},
            {"reference":"RF18 5390 0754 7034","paidOn":"2030-01-05"}]}"""
        val first = send(HttpMethod.Post, path, "treasurer", body)
        assertEquals(HttpStatusCode.OK, first.status, first.bodyAsText())
        assertEquals("""{"marked":2,"alreadyPaid":1,"unknown":1}""", first.bodyAsText())
        assertEquals("2030-01-05", sql { it.fetchValue("SELECT paid_on::text FROM member_fees WHERE period_id = ? AND member_id = ?", period, adult) })
        assertEquals("2030-01-06", sql { it.fetchValue("SELECT paid_on::text FROM member_fees WHERE period_id = ? AND member_id = ?", period, player) })
        assertEquals(2, count("""SELECT COUNT(*) FROM audit_events WHERE event_type = 'FEE_PAID' AND actor_account_id = ?
                                 AND target_member_id = ANY(?::uuid[])""", accounts.getValue("treasurer"), arrayOf(adult, player)))
        // The same file again changes nothing.
        assertEquals("""{"marked":0,"alreadyPaid":3,"unknown":1}""", send(HttpMethod.Post, path, "treasurer", body).bodyAsText())
        assertNull(sql { it.fetchValue("SELECT paid_on FROM member_fees WHERE period_id = ? AND member_id = ?", period, child) })
    }
}
