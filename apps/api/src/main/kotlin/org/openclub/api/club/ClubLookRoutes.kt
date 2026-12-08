package org.openclub.api.club

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.readBounded
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.unavailableOnFailure
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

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
    routing {
        put("/api/v1/club/brand-color") {
            call.unavailableOnFailure {
                val account = call.clubAdmin(sessions, cookies, origin, database) ?: return@put
                // accentColor, headingStyle and buttonShape may be left out (an older web page): the stored value then
                // stays as it is. The two styles are never null: "standard" is the default.
                val look = try {
                    val body = call.receiveJsonObject(setOf("brandColor"), setOf("accentColor", "headingStyle", "buttonShape"))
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
                    call.refuse(HttpStatusCode.BadRequest, "invalid"); return@put
                }
                val changed = database.onDatabaseThread { ClubSettings(it).setLook(account, look) }
                if (changed) call.respond(HttpStatusCode.NoContent) else call.refuse(HttpStatusCode.Forbidden, "forbidden")
            }
        }
        put("/api/v1/club/logo") {
            call.unavailableOnFailure {
                val account = call.clubAdmin(sessions, cookies, origin, database) ?: return@put
                val types = call.request.headers.getAll(HttpHeaders.ContentType)
                val bytes = try { readBounded(call.receiveChannel(), MAX_LOGO_BYTES) } catch (_: IllegalArgumentException) { null }
                val type = if (bytes == null || types?.size != 1) null else logoType(types.single(), bytes)
                if (bytes == null || type == null) { call.refuse(HttpStatusCode.BadRequest, "invalid"); return@put }
                val changed = database.onDatabaseThread { ClubSettings(it).setLogo(account, bytes, type) }
                if (changed) call.respond(HttpStatusCode.NoContent) else call.refuse(HttpStatusCode.Forbidden, "forbidden")
            }
        }
        delete("/api/v1/club/logo") {
            call.unavailableOnFailure {
                val account = call.clubAdmin(sessions, cookies, origin, database) ?: return@delete
                val changed = database.onDatabaseThread { ClubSettings(it).removeLogo(account) }
                if (changed) call.respond(HttpStatusCode.NoContent) else call.refuse(HttpStatusCode.Forbidden, "forbidden")
            }
        }
        // Public, like the club's name: the sign-in page shows it. Revalidated on every use by its version, so a new
        // logo shows at once; served as an inert image (exact type, nosniff, a sandboxing CSP).
        get("/api/v1/public/club/logo") {
            call.unavailableOnFailure {
                // The image is read only when the browser's copy is out of date (the bind is the version it already has).
                val known = call.request.headers[HttpHeaders.IfNoneMatch]?.removeSurrounding("\"")?.removePrefix("logo-")?.toIntOrNull() ?: -1
                val logo = database.onDatabaseThread { ClubSettings(it).logo(known) }
                if (logo == null) {
                    call.response.headers.append(HttpHeaders.CacheControl, "no-store")
                    call.refuse(HttpStatusCode.NotFound, "not_found"); return@get
                }
                val etag = "\"logo-${logo.version}\""
                call.response.headers.append(HttpHeaders.CacheControl, "no-cache")
                call.response.headers.append(HttpHeaders.ETag, etag)
                call.response.headers.append("X-Content-Type-Options", "nosniff")
                call.response.headers.append("Content-Security-Policy", "default-src 'none'; sandbox")
                // No image means the browser's copy is the current version (even if it wrote the tag slightly differently).
                val image = logo.image ?: return@get call.respond(HttpStatusCode.NotModified)
                call.respondBytes(image, ContentType.parse(logo.type))
            }
        }
    }
}
