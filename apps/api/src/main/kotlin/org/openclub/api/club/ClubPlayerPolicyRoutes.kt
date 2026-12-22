package org.openclub.api.club

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.patch
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.unavailableOnFailure

/** Club member-policy settings (player gender, adult age). Database triggers enforce existing member compatibility. */
internal fun Application.installClubPlayerPolicyRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        patch("/api/v1/club/player-gender-policy") {
            call.updateClubPolicy(sessions, cookies, origin, database, ClubSettings.Policy.GENDER_REQUIRED, "genderRequiredForPlayers") { value ->
                require(!value.isString)
                value.booleanOrNull ?: throw IllegalArgumentException("Invalid boolean")
            }
        }
        patch("/api/v1/club/adult-age-policy") {
            // The adult age is configurable per club within the schema bounds (ADR-0007).
            call.updateClubPolicy(sessions, cookies, origin, database, ClubSettings.Policy.ADULT_AGE, "adultAgeYears") { value ->
                require(!value.isString)
                val years = value.content.toIntOrNull() ?: throw IllegalArgumentException("Invalid integer")
                require(value.content == years.toString() && years in ADULT_AGE_RANGE)
                years
            }
        }
    }
}

/**
 * Applies one club policy field from a JSON body with exactly that key. The admin gate comes first ([clubAdmin]); the
 * service's UPDATE repeats it, and V7's club policy trigger rejects a stricter setting that existing members do not
 * satisfy (409), serialized with member writes, without disclosing which members are affected.
 */
private suspend fun ApplicationCall.updateClubPolicy(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    policy: ClubSettings.Policy,
    field: String,
    parse: (JsonPrimitive) -> Any,
) {
    unavailableOnFailure {
        val account = clubAdmin(sessions, cookies, origin, database) ?: return
        val value = try {
            parse(receiveJsonObject(required = setOf(field))[field] as? JsonPrimitive ?: throw IllegalArgumentException("Missing policy"))
        } catch (_: IllegalArgumentException) {
            refuse(HttpStatusCode.BadRequest, "invalid")
            return
        }
        when (database.onDatabaseThread { ClubSettings(it).setPolicy(account, policy, value) }) {
            ClubSettings.PolicyResult.UPDATED -> respond(HttpStatusCode.NoContent)
            ClubSettings.PolicyResult.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
            ClubSettings.PolicyResult.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
        }
    }
}
