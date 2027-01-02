package org.openclub.api.club

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertIdentity
import org.openclub.api.support.insertMember
import org.openclub.api.support.testApp
import java.io.File
import java.util.UUID

/**
 * Club colour and logo (OpenAPI 1.48.0, decision 104): only an ADMIN with MANAGE_PERMISSIONS changes them, with Origin
 * and CSRF; the colour must keep white text readable; the logo must really be the PNG or JPEG it claims, at most
 * 200 KiB; everyone may read both, the logo as an inert image.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClubLookHttpTest {
    private var database: DatabaseRuntime? = null
    private val club = UUID.randomUUID()
    private val adminAccount = UUID.randomUUID()
    private val editorAccount = UUID.randomUUID()
    private val admin = UUID.randomUUID()
    private val editor = UUID.randomUUID()
    private val adminNoGrantAccount = UUID.randomUUID()
    private val adminNoGrant = UUID.randomUUID()
    private val origin = "http://localhost:5173"
    private val csrf = "y".repeat(43)
    private val cookies = AuthCookiePolicy.localDevelopment()
    private val sessions = FakeSessions(csrf) { handle ->
        when (handle) {
            "admin" -> adminAccount
            "editor" -> editorAccount
            "adminnogrant" -> adminNoGrantAccount
            else -> null
        }
    }
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52)
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16, 0x4A, 0x46, 0x49, 0x46)

    @BeforeAll
    fun createFixture() {
        val env = System.getenv()
        assumeTrue(!env["DB_URL"].isNullOrBlank(), "Requires PostgreSQL")
        val db = requireNotNull(DatabaseRuntime.openIfConfigured(env))
        database = db
        fun member(tx: DSLContext, id: UUID, account: UUID, role: String) {
            tx.insertAccount(account)
            tx.insertIdentity(account, UUID.randomUUID().toString())
            tx.insertMember(id, "Synthetic", "Person", "DATE '1990-01-01'", accountId = account, email = "look@example.invalid", phone = "+41000000000", role = role)
        }
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.insertClub(club, "Look club", "look-$club")
                member(tx, admin, adminAccount, "ADMIN")
                member(tx, editor, editorAccount, "MEMBER")
                member(tx, adminNoGrant, adminNoGrantAccount, "ADMIN")
                tx.execute("INSERT INTO club_capability_grants VALUES (?, 'MANAGE_PERMISSIONS')", admin)
                tx.execute("INSERT INTO club_capability_grants VALUES (?, 'EDIT_MEMBERS')", editor)
            }
        }
    }

    /** The tests share one club: each starts with today's style, whatever an earlier test did or failed to undo. */
    @BeforeEach
    fun standardStyle() {
        val db = database ?: return
        runBlocking { db.onDatabaseThread { it.execute("UPDATE clubs SET heading_style = 'standard', button_shape = 'standard' WHERE id = ?", club) } }
    }

    @AfterAll
    fun dropFixture() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM members WHERE id IN (?, ?, ?)", admin, editor, adminNoGrant)
                tx.deleteAccounts(adminAccount, editorAccount, adminNoGrantAccount)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    private fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block)

    private suspend fun ApplicationTestBuilder.colour(value: String, accent: String? = "null", who: String = "admin", withCsrf: Boolean = true, style: String = ""): HttpResponse =
        client.put("/api/v1/club/brand-color") {
            header(HttpHeaders.Cookie, "${cookies.sessionName}=$who")
            header(HttpHeaders.Origin, origin)
            if (withCsrf) header("X-CSRF-Token", csrf)
            header(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            setBody(if (accent == null) """{"brandColor":$value$style}""" else """{"brandColor":$value,"accentColor":$accent$style}""")
        }

    private suspend fun ApplicationTestBuilder.logo(bytes: ByteArray, type: String, who: String = "admin", from: String = origin): HttpResponse =
        client.put("/api/v1/club/logo") {
            header(HttpHeaders.Cookie, "${cookies.sessionName}=$who")
            header(HttpHeaders.Origin, from)
            header("X-CSRF-Token", csrf)
            header(HttpHeaders.ContentType, type)
            setBody(bytes)
        }

    private data class Stored(val brandColor: String?, val accentColor: String?, val logoType: String?, val logoVersion: Int,
        val headingStyle: String, val buttonShape: String)
    private fun stored(): Stored = runBlocking {
        requireNotNull(database).onDatabaseThread { tx ->
            val row = requireNotNull(tx.fetchOne("SELECT brand_color, accent_color, logo_type, logo_version, heading_style, button_shape FROM clubs WHERE id = ?", club))
            Stored(row.get(0, String::class.java), row.get(1, String::class.java), row.get(2, String::class.java), row.get(3, Int::class.java),
                row.get(4, String::class.java), row.get(5, String::class.java))
        }
    }

    @Test
    fun onlyAnAdministratorSetsAReadableColour() = app {
        assertEquals(HttpStatusCode.Unauthorized, colour("\"#0e5c63\"", who = "nobody").status)
        assertEquals(HttpStatusCode.Forbidden, colour("\"#0e5c63\"", who = "editor").status, "member editing is not enough")
        assertEquals(HttpStatusCode.Forbidden, colour("\"#0e5c63\"", who = "adminnogrant").status, "the ADMIN role without the grant is not enough")
        assertEquals(HttpStatusCode.Forbidden, colour("\"#0e5c63\"", withCsrf = false).status)
        assertNull(stored().brandColor)
        for (bad in listOf("\"#ffff00\"", "\"#fff\"", "\"red\"", "\"#12345g\"", "7", "\"\"")) {
            assertEquals(HttpStatusCode.BadRequest, colour(bad).status, "$bad is refused (unreadable white text or not #rrggbb)")
        }
        assertEquals(HttpStatusCode.NoContent, colour("\"#8B0000\"", accent = "\"#FBD314\"").status)
        assertEquals("#8b0000", stored().brandColor, "stored lowercase")
        assertEquals("#fbd314", stored().accentColor, "accent stored lowercase")
        assertEquals("""{"name":"Look club","brandColor":"#8b0000","accentColor":"#fbd314","headingStyle":"standard","buttonShape":"standard","logoVersion":null}""",
            client.get("/api/v1/public/club").bodyAsText())
        assertEquals(HttpStatusCode.NoContent, colour("null").status)
        assertNull(stored().brandColor, "back to the default")
        assertNull(stored().accentColor, "accent also cleared")
    }

    @Test
    fun theAccentAcceptsAnyHexButRejectsInvalid() = app {
        for (bad in listOf("\"#fff\"", "\"red\"", "\"#12345g\"", "7", "\"\"")) {
            assertEquals(HttpStatusCode.BadRequest, colour("\"#0e5c63\"", accent = bad).status, "$bad is refused as accent")
        }
        assertEquals(HttpStatusCode.NoContent, colour("\"#0e5c63\"", accent = "\"#FFCC00\"").status, "yellow accent is fine")
        assertEquals("#ffcc00", stored().accentColor)
        assertEquals(HttpStatusCode.NoContent, colour("\"#0e5c63\"", accent = null).status, "an older page sends only brandColor")
        assertEquals("#ffcc00", stored().accentColor, "leaving the accent out keeps it")
        assertEquals(HttpStatusCode.NoContent, colour("\"#0e5c63\"", accent = "null").status)
        assertNull(stored().accentColor, "null means no accent of its own")
        assertEquals(HttpStatusCode.NoContent, colour("null").status, "leave the shared club as found")
        assertNull(stored().brandColor)
    }

    @Test
    fun headingStyleAndButtonShapeAreOneOfTheTwoKnownValuesAndStayWhenLeftOut() = app {
        assertEquals("standard" to "standard", stored().headingStyle to stored().buttonShape, "today's look is the default")
        assertEquals(HttpStatusCode.Forbidden, colour("null", who = "editor", style = ""","headingStyle":"slab"""").status)
        assertEquals("standard", stored().headingStyle, "nothing stored by the refusal")
        for (bad in listOf("null", "\"Slab\"", "\"serif\"", "\"\"", "7", "[]")) {
            assertEquals(HttpStatusCode.BadRequest, colour("null", style = ""","headingStyle":$bad""").status, "$bad is no heading style")
            assertEquals(HttpStatusCode.BadRequest, colour("null", style = ""","buttonShape":$bad""").status, "$bad is no button shape")
        }
        assertEquals(HttpStatusCode.BadRequest, colour("null", style = ""","buttonShape":"slab"""").status, "a heading style is no button shape")
        assertEquals("standard" to "standard", stored().headingStyle to stored().buttonShape, "nothing stored by the refusals")

        assertEquals(HttpStatusCode.NoContent, colour("null", style = ""","headingStyle":"slab","buttonShape":"pill"""").status)
        assertEquals("slab" to "pill", stored().headingStyle to stored().buttonShape)
        assertEquals("""{"name":"Look club","brandColor":null,"accentColor":null,"headingStyle":"slab","buttonShape":"pill","logoVersion":null}""",
            client.get("/api/v1/public/club").bodyAsText())
        assertEquals(HttpStatusCode.NoContent, colour("null").status, "an older page sends neither style")
        assertEquals("slab" to "pill", stored().headingStyle to stored().buttonShape, "leaving them out keeps them")
        assertEquals(HttpStatusCode.NoContent, colour("null", style = ""","buttonShape":"standard"""").status)
        assertEquals("slab" to "standard", stored().headingStyle to stored().buttonShape, "each style changes alone")
    }

    /** The same values live in the contract, in the code and in the database's CHECK; all three must agree. */
    @Test
    fun theAllowedStylesAreTheContractsAndTheDatabasesToo() = app {
        fun contractValues(property: String): Set<String> = ObjectMapper(YAMLFactory())
            .readTree(File(requireNotNull(System.getProperty("openclub.contract"))))
            .at("/paths/~1v1~1club~1brand-color/put/requestBody/content/application~1json/schema/properties/$property/enum")
            .map { it.asText() }.toSet()
        assertEquals(contractValues("headingStyle"), HEADING_STYLES, "heading styles: contract and code")
        assertEquals(contractValues("buttonShape"), BUTTON_SHAPES, "button shapes: contract and code")
        for (style in HEADING_STYLES) {
            assertEquals(HttpStatusCode.NoContent, colour("null", style = ""","headingStyle":"$style"""").status, "$style is accepted and stored")
            assertEquals(style, stored().headingStyle)
        }
        for (shape in BUTTON_SHAPES) {
            assertEquals(HttpStatusCode.NoContent, colour("null", style = ""","buttonShape":"$shape"""").status, "$shape is accepted and stored")
            assertEquals(shape, stored().buttonShape)
        }
    }

    /** A logo is longer than its file signature: the bare PNG signature (8 bytes) or JPEG start (3 bytes) is refused. */
    @Test
    fun aLogoMustBeLongerThanItsSignature() = app {
        assertEquals(HttpStatusCode.BadRequest, logo(png.copyOf(8), "image/png").status, "the PNG signature alone")
        assertEquals(HttpStatusCode.BadRequest, logo(jpeg.copyOf(3), "image/jpeg").status, "the JPEG start alone")
        assertEquals(null, stored().logoType, "nothing stored by the refusals")
        assertEquals(HttpStatusCode.NoContent, logo(png.copyOf(9), "image/png").status, "one byte after the PNG signature")
        assertEquals("image/png", stored().logoType)
        assertEquals(HttpStatusCode.NoContent, logo(jpeg.copyOf(4), "image/jpeg").status, "one byte after the JPEG start")
        assertEquals("image/jpeg", stored().logoType)
        assertEquals(HttpStatusCode.NoContent, client.delete("/api/v1/club/logo") {
            header(HttpHeaders.Cookie, "${cookies.sessionName}=admin"); header(HttpHeaders.Origin, origin); header("X-CSRF-Token", csrf)
        }.status)
        assertEquals(null, stored().logoType)
    }

    /** Each write checks the admin grant again in its own UPDATE, so a caller without it changes nothing even past the route. */
    @Test
    fun everySettingsWriteChecksTheAdminGrantItself() {
        val db = database
        assumeTrue(db != null)
        requireNotNull(db)
        fun settings(): List<Any?> = runBlocking {
            db.onDatabaseThread { tx ->
                tx.fetchOne(
                    """SELECT name, adult_age_years, gender_required_for_players, brand_color, accent_color, heading_style, button_shape,
                              logo_type, logo_version FROM clubs WHERE id = ?""", club)!!.intoList()
            }
        }
        val before = settings()
        for (account in listOf(adminNoGrantAccount, editorAccount)) {
            runBlocking {
                db.onDatabaseThread { tx ->
                    val writes = ClubSettings(tx)
                    assertFalse(writes.rename(account, "Taken over"), "rename by $account")
                    assertEquals(ClubSettings.PolicyResult.DENIED, writes.setPolicy(account, ClubSettings.Policy.ADULT_AGE, 21), "adult age by $account")
                    assertEquals(ClubSettings.PolicyResult.DENIED,
                        writes.setPolicy(account, ClubSettings.Policy.GENDER_REQUIRED, !(before[2] as Boolean)), "gender rule by $account")
                    assertFalse(writes.setLook(account, ClubLook("#1d4ed8", true, null, "slab", "pill")), "look by $account")
                    assertFalse(writes.setLogo(account, png, "image/png"), "logo by $account")
                    assertFalse(writes.removeLogo(account), "logo removal by $account")
                }
            }
        }
        assertEquals(before, settings(), "nothing changed")
    }

    @Test
    fun onlyARealPngOrJpegUpToTheLimitBecomesTheLogo() = app {
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/public/club/logo").status)
        assertEquals(HttpStatusCode.Forbidden, logo(png, "image/png", who = "editor").status)
        assertEquals(HttpStatusCode.Forbidden, logo(png, "image/png", who = "adminnogrant").status)
        assertEquals(HttpStatusCode.Forbidden, logo(png, "image/png", from = "https://elsewhere.example.invalid").status)
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>alert(1)</script></svg>""".toByteArray()
        assertEquals(HttpStatusCode.BadRequest, logo(svg, "image/svg+xml").status, "no SVG")
        assertEquals(HttpStatusCode.BadRequest, logo(svg, "image/png").status, "the bytes must match the type")
        assertEquals(HttpStatusCode.BadRequest, logo(jpeg, "image/png").status)
        assertEquals(HttpStatusCode.BadRequest, logo(png, "image/jpeg").status, "JPEG bytes are checked too")
        assertEquals(HttpStatusCode.BadRequest, logo(svg, "image/jpeg").status)
        assertEquals(HttpStatusCode.BadRequest, logo(png + ByteArray(MAX_LOGO_BYTES - png.size + 1), "image/png").status, "one byte over 200 KiB")
        assertEquals(HttpStatusCode.BadRequest, logo(ByteArray(0), "image/png").status)
        assertEquals(null, stored().logoType, "nothing stored by the refusals")

        assertEquals(HttpStatusCode.NoContent, logo(png, "image/png").status)
        val first = stored().logoVersion
        assertTrue(client.get("/api/v1/public/club").bodyAsText().contains("\"logoVersion\":$first"))
        val served = client.get("/api/v1/public/club/logo")
        assertEquals(HttpStatusCode.OK, served.status)
        assertArrayEquals(png, served.readRawBytes())
        assertEquals("image/png", served.headers[HttpHeaders.ContentType])
        assertEquals("nosniff", served.headers["X-Content-Type-Options"])
        assertTrue(served.headers["Content-Security-Policy"]!!.contains("sandbox"))
        val etag = requireNotNull(served.headers[HttpHeaders.ETag])
        assertEquals(HttpStatusCode.NotModified, client.get("/api/v1/public/club/logo") { header(HttpHeaders.IfNoneMatch, etag) }.status)
        assertEquals(HttpStatusCode.NotModified, client.get("/api/v1/public/club/logo") { header(HttpHeaders.IfNoneMatch, etag.replace("logo-", "logo-0")) }.status,
            "a tag written differently but naming the current version is still a 304, never a failure")

        val largest = png + ByteArray(MAX_LOGO_BYTES - png.size)
        assertEquals(HttpStatusCode.NoContent, logo(largest, "image/png").status, "exactly 200 KiB is accepted")
        assertEquals(MAX_LOGO_BYTES, client.get("/api/v1/public/club/logo").readRawBytes().size)

        assertEquals(HttpStatusCode.NoContent, logo(jpeg, "image/jpeg").status)
        assertEquals("image/jpeg", stored().logoType)
        assertTrue(stored().logoVersion > first, "a new logo gets a new version")
        assertFalse(client.get("/api/v1/public/club/logo") { header(HttpHeaders.IfNoneMatch, etag) }.status == HttpStatusCode.NotModified)

        suspend fun remove(who: String) = client.delete("/api/v1/club/logo") {
            header(HttpHeaders.Cookie, "${cookies.sessionName}=$who"); header(HttpHeaders.Origin, origin); header("X-CSRF-Token", csrf)
        }
        for (who in listOf("editor", "adminnogrant")) assertEquals(HttpStatusCode.Forbidden, remove(who).status, "$who may not remove the logo")
        assertEquals("image/jpeg", stored().logoType, "the refused removals kept the logo")
        assertEquals(HttpStatusCode.NoContent, remove("admin").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/v1/public/club/logo").status)
        assertTrue(client.get("/api/v1/public/club").bodyAsText().endsWith("\"logoVersion\":null}"))
    }

    @Test
    fun theContrastRuleMatchesWcag() {
        assertEquals(21.0, contrastWithWhite("#000000"), 0.01)
        assertEquals(1.0, contrastWithWhite("#ffffff"), 0.01)
        assertTrue(acceptableColour("#0e5c63"), "the default teal")
        assertFalse(acceptableColour("#ffcc00"), "yellow with white text is unreadable")
        assertFalse(acceptableColour("#0E5C63"), "only lowercase is stored")
        // 4.5:1 is the limit: #767676 is just over it, #777777 just under (a grey, so the exponent of the formula counts).
        assertEquals(4.54, contrastWithWhite("#767676"), 0.01)
        assertTrue(acceptableColour("#767676"), "just over 4.5")
        assertFalse(acceptableColour("#777777"), "just under 4.5")
        assertEquals("image/png", logoType("image/png; charset=binary", png))
        assertNull(logoType(null, png))
    }
}
