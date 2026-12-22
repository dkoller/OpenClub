package org.openclub.api.club

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson

/** One installation has at most one club. Never accept an arbitrary tenant ID. */
internal fun Application.installSingleClubRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/club") {
            call.readSession(sessions, cookies) { actor ->
                val club = database.onDatabaseThread { ClubSettings(it).profile(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("id", club.id.toString())
                    put("name", club.name)
                    put("slug", club.slug)
                    put("genderRequiredForPlayers", club.genderRequiredForPlayers)
                    put("adultAgeYears", club.adultAgeYears)
                })
            }
        }
    }
}
