package org.openclub.api.club

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.respond
import io.ktor.server.routing.patch
import io.ktor.server.routing.routing
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.unavailableOnFailure

/** Changes the club's name, nothing else; neither role nor actor is supplied by the caller. */
internal fun Application.installClubNameRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        patch("/api/v1/club") {
            call.unavailableOnFailure {
                val account = call.clubAdmin(sessions, cookies, origin, database) ?: return@patch
                val name = try {
                    call.receiveJsonObject(required = setOf("name")).requiredString("name").trim().also {
                        require(it.length in 1..200 && it.none { char -> char.isISOControl() })
                    }
                } catch (_: IllegalArgumentException) {
                    call.refuse(HttpStatusCode.BadRequest, "invalid")
                    return@patch
                }
                if (database.onDatabaseThread { ClubSettings(it).rename(account, name) }) call.respond(HttpStatusCode.NoContent)
                else call.refuse(HttpStatusCode.Forbidden, "forbidden")
            }
        }
    }
}
