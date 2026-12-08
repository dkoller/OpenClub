package org.openclub.api.members

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredString
import java.util.UUID
import org.openclub.api.logFailure
import org.openclub.api.isSameOriginWrite

/** Explicit ADMIN + MANAGE_PERMISSIONS only; no role or account identity accepted from callers. */
internal fun Application.installGrantHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/grants") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            try {
                val actor = call.grantActor(sessions, cookies) ?: return@get
                // Authorization is decided before the query is validated, so a caller without
                // MANAGE_PERMISSIONS learns nothing about expected input.
                val memberId = call.request.queryParameters.getAll("memberId")?.singleOrNull()
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                val read = database.onDatabaseThread { CapabilityGrants(it).read(actor.accountId, memberId) }
                val grants = when (read) {
                    CapabilityGrants.Read.Denied -> {
                        call.grantError(HttpStatusCode.Forbidden, "forbidden")
                        return@get
                    }
                    CapabilityGrants.Read.Invalid -> {
                        call.grantError(HttpStatusCode.BadRequest, "invalid")
                        return@get
                    }
                    is CapabilityGrants.Read.Items -> read.grants
                }
                val response = buildJsonObject {
                    put("items", buildJsonArray {
                        for ((capability, teamId) in grants) add(buildJsonObject {
                            put("capability", capability)
                            put("scope", if (teamId == null) "CLUB" else "TEAM")
                            if (teamId != null) put("teamId", teamId.toString())
                        })
                    })
                }
                call.respondText(response.toString(), ContentType.Application.Json)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                call.logFailure(failure)
                call.grantError(HttpStatusCode.ServiceUnavailable, "unavailable")
            }
        }
        get("/api/v1/grants/overview") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            try {
                val actor = call.grantActor(sessions, cookies) ?: return@get
                val rows = database.onDatabaseThread { CapabilityGrants(it).overview(actor.accountId) }
                if (rows == null) {
                    call.grantError(HttpStatusCode.Forbidden, "forbidden")
                    return@get
                }
                val response = buildJsonObject {
                    put("items", buildJsonArray {
                        for ((memberId, grants) in rows.groupBy { it.memberId }) add(buildJsonObject {
                            put("memberId", memberId.toString())
                            put("firstName", grants.first().firstName)
                            put("lastName", grants.first().lastName)
                            put("grants", buildJsonArray {
                                for (grant in grants) add(buildJsonObject {
                                    put("capability", grant.capability)
                                    put("scope", if (grant.teamId == null) "CLUB" else "TEAM")
                                    if (grant.teamId != null) {
                                        put("teamId", grant.teamId.toString())
                                        put("teamName", grant.teamName ?: "")
                                    }
                                })
                            })
                        })
                    })
                }
                call.respondText(response.toString(), ContentType.Application.Json)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                call.logFailure(failure)
                call.grantError(HttpStatusCode.ServiceUnavailable, "unavailable")
            }
        }
        post("/api/v1/grants") {
            call.mutateGrant(sessions, cookies, origin, database, granting = true)
        }
        delete("/api/v1/grants") {
            call.mutateGrant(sessions, cookies, origin, database, granting = false)
        }
    }
}

private suspend fun ApplicationCall.mutateGrant(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    granting: Boolean,
) {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    try {
        val actor = grantActor(sessions, cookies) ?: return
        if (!isSameOriginWrite(actor, origin)) {
            grantError(HttpStatusCode.Forbidden, "forbidden")
            return
        }
        // Advisory pre-check so unauthorized callers get 403 for malformed bodies too; the
        // service below repeats the check atomically under its lock and stays authoritative.
        val permitted = database.onDatabaseThread { db ->
            ClubCapabilityAccess(db).has(actor.accountId, ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS)
        }
        if (!permitted) {
            grantError(HttpStatusCode.Forbidden, "forbidden")
            return
        }
        val change = try {
            receiveGrantChange()
        } catch (_: IllegalArgumentException) {
            grantError(HttpStatusCode.BadRequest, "invalid")
            return
        }
        // receiveGrantChange() mirrors the service's require() checks, so an exception from the
        // service is an invariant violation and correctly falls through to the 503 below.
        val outcome = database.onDatabaseThread { db ->
            val grants = CapabilityGrants(db)
            if (granting) grants.grant(actor.accountId, change.memberId, change.capability, change.scope, change.teamId)
            else grants.revoke(actor.accountId, change.memberId, change.capability, change.scope, change.teamId)
        }
        if (outcome == CapabilityGrants.Change.DENIED) grantError(HttpStatusCode.Forbidden, "forbidden")
        else respond(HttpStatusCode.NoContent)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logFailure(failure)
        grantError(HttpStatusCode.ServiceUnavailable, "unavailable")
    }
}

private class GrantChange(
    val memberId: UUID,
    val capability: ClubCapabilityAccess.Capability,
    val scope: CapabilityGrants.Scope,
    val teamId: UUID?,
)

/** Reads and validates the body. Every violation throws [IllegalArgumentException] (mapped to 400). */
private suspend fun ApplicationCall.receiveGrantChange(): GrantChange {
    val fields = receiveJsonObject(
        required = setOf("memberId", "capability", "scope"), optional = setOf("teamId"))
    val capability = ClubCapabilityAccess.Capability.valueOf(fields.requiredString("capability"))
    val scope = CapabilityGrants.Scope.valueOf(fields.requiredString("scope"))
    val teamId = fields["teamId"]?.let { UUID.fromString(fields.requiredString("teamId")) }
    require((scope == CapabilityGrants.Scope.TEAM) == (teamId != null))
    require(scope != CapabilityGrants.Scope.TEAM ||
        capability == ClubCapabilityAccess.Capability.VIEW_TEAMS ||
        capability == ClubCapabilityAccess.Capability.MANAGE_TEAMS)
    return GrantChange(UUID.fromString(fields.requiredString("memberId")), capability, scope, teamId)
}

private suspend fun ApplicationCall.grantActor(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
): ActiveSession? {
    val actor = sessions.read(request.cookies[cookies.sessionName])
    if (actor == null) grantError(HttpStatusCode.Unauthorized, "unauthenticated")
    return actor
}

private suspend fun ApplicationCall.grantError(status: HttpStatusCode, code: String) {
    respondText(buildJsonObject { put("code", code); put("message", "Request rejected") }.toString(),
        ContentType.Application.Json, status)
}
