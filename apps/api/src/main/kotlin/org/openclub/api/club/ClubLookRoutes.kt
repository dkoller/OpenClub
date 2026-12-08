package org.openclub.api.club

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.isSameOriginWrite
import org.openclub.api.logFailure
import org.openclub.api.members.ActorSql
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readBounded
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Largest accepted logo, as in V53. */
internal const val MAX_LOGO_BYTES = 200 * 1024

private val HEX_COLOUR = Regex("^#[0-9a-f]{6}$")

/** The club's heading styles and button shapes (OpenAPI 1.50.0); "standard" is today's look. */
internal val HEADING_STYLES = setOf("standard", "slab")
internal val BUTTON_SHAPES = setOf("standard", "pill")

/** A parsed colour request; a null style or an accent not [accentGiven] means "leave the stored value". */
private class ClubLook(val colour: String?, val accentGiven: Boolean, val accent: String?, val headingStyle: String?, val buttonShape: String?)

/** WCAG contrast ratio of white text on [hex] (#rrggbb): buttons in the club colour carry white text. */
internal fun contrastWithWhite(hex: String): Double {
    fun channel(index: Int): Double {
        val value = hex.substring(index, index + 2).toInt(16) / 255.0
        return if (value <= 0.03928) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
    }
    val luminance = 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5)
    return 1.05 / (luminance + 0.05)
}

/** A club colour is lowercase #rrggbb with white text on it readable (at least 4.5:1). */
internal fun acceptableColour(hex: String): Boolean = HEX_COLOUR.matches(hex) && contrastWithWhite(hex) >= 4.5

/** The image type of a logo upload: the declared PNG or JPEG only when its first bytes say the same; null otherwise. */
internal fun logoType(declared: String?, bytes: ByteArray): String? {
    val type = runCatching { ContentType.parse(declared ?: return null).withoutParameters().toString() }.getOrNull()
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    return when {
        type == "image/png" && bytes.size > png.size && bytes.copyOf(png.size).contentEquals(png) -> type
        type == "image/jpeg" && bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte() -> type
        else -> null
    }
}

/**
 * Club colour, style and logo (OpenAPI 1.48.0, decision 104; accent 1.49.0; heading style and button shape 1.50.0,
 * decision 106). Changing them needs what changing the club's name needs: a live,
 * identity-bound ADMIN with MANAGE_PERMISSIONS, exact Origin and the session's CSRF token; the grant is checked again
 * in the same statement as the update. The logo is public, like the club's name, because the sign-in page shows it.
 */
internal fun Application.installClubLookRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    val adminGate = ActorSql.holdsClubCapability(Capability.MANAGE_PERMISSIONS, requireAdmin = true)

    /** Session, Origin, CSRF and grant, before any body is read; false after answering. */
    suspend fun ApplicationCall.allowed(): java.util.UUID? {
        response.headers.append(HttpHeaders.CacheControl, "no-store")
        val actor = sessions.read(request.cookies[cookies.sessionName])
        if (actor == null) { refuse(HttpStatusCode.Unauthorized, "unauthenticated"); return null }
        if (!isSameOriginWrite(actor, origin) || !database.onDatabaseThread { it.holdsClubAdminGrant(actor.accountId) }) {
            refuse(HttpStatusCode.Forbidden, "forbidden"); return null
        }
        return actor.accountId
    }

    suspend fun ApplicationCall.guard(block: suspend ApplicationCall.() -> Unit) = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logFailure(failure)
        refuse(HttpStatusCode.ServiceUnavailable, "unavailable")
    }

    routing {
        put("/api/v1/club/brand-color") {
            call.guard {
                val account = allowed() ?: return@guard
                // accentColor, headingStyle and buttonShape may be left out (an older web page): the stored value then
                // stays as it is. The two styles are never null: "standard" is the default.
                val look = try {
                    val body = receiveJsonObject(setOf("brandColor"), setOf("accentColor", "headingStyle", "buttonShape"))
                    val brand = when (val value = body["brandColor"]) {
                        is JsonNull -> null
                        is JsonPrimitive -> requireNotNull(value.contentOrNull).lowercase().also { require(acceptableColour(it)) }
                        else -> throw IllegalArgumentException("brandColor")
                    }
                    val acc = when (val value = body["accentColor"]) {
                        null, is JsonNull -> null
                        is JsonPrimitive -> requireNotNull(value.contentOrNull).lowercase().also { require(HEX_COLOUR.matches(it)) }
                        else -> throw IllegalArgumentException("accentColor")
                    }
                    fun choice(key: String, allowed: Set<String>): String? = when (val value = body[key]) {
                        null -> null
                        is JsonPrimitive -> requireNotNull(value.contentOrNull).also { require(it in allowed) }
                        else -> throw IllegalArgumentException(key)
                    }
                    ClubLook(brand, "accentColor" in body, acc, choice("headingStyle", HEADING_STYLES), choice("buttonShape", BUTTON_SHAPES))
                } catch (_: IllegalArgumentException) {
                    refuse(HttpStatusCode.BadRequest, "invalid"); return@guard
                }
                val changed = database.onDatabaseThread {
                    it.execute("""UPDATE clubs SET brand_color = ?, accent_color = CASE WHEN ? THEN ?::text ELSE accent_color END,
                                      heading_style = COALESCE(?::text, heading_style), button_shape = COALESCE(?::text, button_shape)
                                  WHERE $adminGate""",
                        look.colour, look.accentGiven, look.accent, look.headingStyle, look.buttonShape, account) == 1
                }
                if (changed) respond(HttpStatusCode.NoContent) else refuse(HttpStatusCode.Forbidden, "forbidden")
            }
        }
        put("/api/v1/club/logo") {
            call.guard {
                val account = allowed() ?: return@guard
                val types = request.headers.getAll(HttpHeaders.ContentType)
                val bytes = try { readBounded(receiveChannel(), MAX_LOGO_BYTES) } catch (_: IllegalArgumentException) { null }
                val type = if (bytes == null || types?.size != 1) null else logoType(types.single(), bytes)
                if (bytes == null || type == null) { refuse(HttpStatusCode.BadRequest, "invalid"); return@guard }
                val changed = database.onDatabaseThread {
                    it.execute(
                        "UPDATE clubs SET logo = ?, logo_type = ?, logo_version = logo_version + 1 WHERE $adminGate",
                        bytes, type, account,
                    ) == 1
                }
                if (changed) respond(HttpStatusCode.NoContent) else refuse(HttpStatusCode.Forbidden, "forbidden")
            }
        }
        delete("/api/v1/club/logo") {
            call.guard {
                val account = allowed() ?: return@guard
                val changed = database.onDatabaseThread {
                    it.execute(
                        """UPDATE clubs SET logo = NULL, logo_type = NULL,
                               logo_version = logo_version + CASE WHEN logo IS NULL THEN 0 ELSE 1 END
                           WHERE $adminGate""",
                        account,
                    ) == 1
                }
                if (changed) respond(HttpStatusCode.NoContent) else refuse(HttpStatusCode.Forbidden, "forbidden")
            }
        }
        // Public, like the club's name: the sign-in page shows it. Revalidated on every use by its version, so a new
        // logo shows at once; served as an inert image (exact type, nosniff, a sandboxing CSP).
        get("/api/v1/public/club/logo") {
            call.guard {
                // The image is read only when the browser's copy is out of date (the bind is the version it already has).
                val known = request.headers[HttpHeaders.IfNoneMatch]?.removeSurrounding("\"")?.removePrefix("logo-")?.toIntOrNull() ?: -1
                val row = database.onDatabaseThread {
                    it.fetchOne("""SELECT CASE WHEN logo_version = ? THEN NULL ELSE logo END, logo_type, logo_version
                                   FROM clubs WHERE logo IS NOT NULL LIMIT 1""", known)
                }
                if (row == null) {
                    response.headers.append(HttpHeaders.CacheControl, "no-store")
                    refuse(HttpStatusCode.NotFound, "not_found"); return@guard
                }
                val etag = "\"logo-${row.get(2, Int::class.java)}\""
                response.headers.append(HttpHeaders.CacheControl, "no-cache")
                response.headers.append(HttpHeaders.ETag, etag)
                response.headers.append("X-Content-Type-Options", "nosniff")
                response.headers.append("Content-Security-Policy", "default-src 'none'; sandbox")
                if (request.headers[HttpHeaders.IfNoneMatch] == etag) { respond(HttpStatusCode.NotModified); return@guard }
                respondBytes(row.get(0, ByteArray::class.java), ContentType.parse(row.get(1, String::class.java)))
            }
        }
    }
}
