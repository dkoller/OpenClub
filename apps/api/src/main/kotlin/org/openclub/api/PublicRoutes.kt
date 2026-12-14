package org.openclub.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.club.ClubSettings
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.members.PublicMemberNames

/**
 * What needs no session: the member display names, the club's name and look, the liveness and readiness probes, and
 * the build ID. Nothing here carries IDs, dates of birth or contact data.
 */
internal fun Application.installPublicRoutes(database: DatabaseRuntime?, buildId: String = "") {
    routing {
        // Anonymous names are deliberately separate from authenticated member administration.
        get("/api/v1/public/members") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.unavailableOnFailure {
                val names = database?.onDatabaseThread { PublicMemberNames(it).listJson() }
                if (names == null) call.respondText(DIRECTORY_UNAVAILABLE, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                else call.respondText(names, ContentType.Application.Json)
            }
        }
        // The club's name for visitors and not-yet-members (OpenAPI 1.35.0), since 1.48.0 with its colour and the version
        // of its logo (decision 104), since 1.50.0 with its heading style and button shape (decision 106): nothing else.
        get("/api/v1/public/club") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.unavailableOnFailure {
                if (database == null) {
                    call.respondText(CLUB_UNAVAILABLE, ContentType.Application.Json, HttpStatusCode.ServiceUnavailable)
                    return@get
                }
                val club = database.onDatabaseThread { ClubSettings(it).publicProfile() }
                if (club == null) {
                    call.respondText("""{"code":"not_found","message":"No club yet"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                } else {
                    call.respondText(buildJsonObject {
                        put("name", JsonPrimitive(club.name))
                        put("brandColor", JsonPrimitive(club.brandColor))
                        put("accentColor", JsonPrimitive(club.accentColor))
                        put("headingStyle", JsonPrimitive(club.headingStyle))
                        put("buttonShape", JsonPrimitive(club.buttonShape))
                        put("logoVersion", JsonPrimitive(club.logoVersion))
                    }.toString(), ContentType.Application.Json)
                }
            }
        }
        // Liveness only; this endpoint does not imply database readiness.
        get("/health") { call.respondText("""{"status":"ok"}""", ContentType.Application.Json) }
        // The web proxy keeps /api; Docker health checks use the direct route.
        get("/api/health") { call.respondText("""{"status":"ok"}""", ContentType.Application.Json) }
        // The commit this API image was built from (OPENCLUB_BUILD_ID, set at image build), like the web's /version.json,
        // so a deploy can prove the running API is the new one. Empty when the build did not pass one.
        get("/api/version") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.respondText(buildJsonObject { put("build", JsonPrimitive(buildId)) }.toString(), ContentType.Application.Json)
        }
        // Database readiness, distinct from the process-only liveness probes.
        get("/api/ready") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            val ready = database?.isReady() == true
            call.respondText(
                if (ready) """{"status":"ready"}""" else """{"status":"unavailable"}""",
                ContentType.Application.Json,
                if (ready) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable,
            )
        }
    }
}

private const val DIRECTORY_UNAVAILABLE = """{"code":"unavailable","message":"Directory unavailable"}"""
private const val CLUB_UNAVAILABLE = """{"code":"unavailable","message":"Club unavailable"}"""
