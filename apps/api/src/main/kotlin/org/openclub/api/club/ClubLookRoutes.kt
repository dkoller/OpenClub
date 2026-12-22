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
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.members.optionalText
import org.openclub.api.readBounded
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.unavailableOnFailure
import org.openclub.api.validInput
import java.util.UUID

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
                call.changeLook(account, database)
            }
        }
        put("/api/v1/club/logo") {
            call.unavailableOnFailure {
                val account = call.clubAdmin(sessions, cookies, origin, database) ?: return@put
                call.changeLogo(account, database)
            }
        }
        delete("/api/v1/club/logo") {
            call.unavailableOnFailure {
                val account = call.clubAdmin(sessions, cookies, origin, database) ?: return@delete
                call.answer(database.onDatabaseThread { ClubSettings(it).removeLogo(account) })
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

private suspend fun ApplicationCall.changeLook(account: UUID, database: DatabaseRuntime) {
    val look = validInput { lookInput() } ?: return
    answer(database.onDatabaseThread { ClubSettings(it).setLook(account, look) })
}

private suspend fun ApplicationCall.changeLogo(account: UUID, database: DatabaseRuntime) {
    val (bytes, type) = validInput {
        val bytes = readBounded(receiveChannel(), MAX_LOGO_BYTES)
        bytes to requireNotNull(logoType(request.headers.getAll(HttpHeaders.ContentType)?.singleOrNull(), bytes)) { "type" }
    } ?: return
    answer(database.onDatabaseThread { ClubSettings(it).setLogo(account, bytes, type) })
}

private suspend fun ApplicationCall.answer(changed: Boolean) =
    if (changed) respond(HttpStatusCode.NoContent) else refuse(HttpStatusCode.Forbidden, "forbidden")

/**
 * accentColor, headingStyle and buttonShape may be left out (an older web page): the stored value then
 * stays as it is. The two styles are never null: "standard" is the default.
 */
private suspend fun ApplicationCall.lookInput(): ClubLook {
    val body = receiveJsonObject(setOf("brandColor"), setOf("accentColor", "headingStyle", "buttonShape"))
    fun choice(key: String, allowed: Set<String>) = if (key in body) body.requiredString(key).also { require(it in allowed) { key } } else null
    return ClubLook(
        body.optionalText("brandColor")?.lowercase()?.also { require(acceptableColour(it)) { "brandColor" } },
        "accentColor" in body,
        body.optionalText("accentColor")?.lowercase()?.also { require(HEX_COLOUR.matches(it)) { "accentColor" } },
        choice("headingStyle", HEADING_STYLES), choice("buttonShape", BUTTON_SHAPES))
}
