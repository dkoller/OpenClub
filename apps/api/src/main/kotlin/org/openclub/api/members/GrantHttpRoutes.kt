package org.openclub.api.members

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.validInput
import java.util.UUID

/** Explicit ADMIN + MANAGE_PERMISSIONS only; no role or account identity accepted from callers. */
internal fun Application.installGrantHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/grants") {
            call.readSession(sessions, cookies) { call.memberGrants(it, database) }
        }
        get("/api/v1/grants/overview") {
            call.readSession(sessions, cookies) { actor ->
                val rows = database.onDatabaseThread { CapabilityGrants(it).overview(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("items", JsonArray(rows.groupBy { it.memberId }.values.map { it.toJson() }))
                })
            }
        }
        // guarded's capability is an advisory pre-check so unauthorized callers get 403 for malformed bodies too; the
        // service repeats the check atomically under its lock and stays authoritative.
        post("/api/v1/grants") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_PERMISSIONS) { call.changeGrant(it, database, granting = true) }
        }
        delete("/api/v1/grants") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_PERMISSIONS) { call.changeGrant(it, database, granting = false) }
        }
    }
}

private suspend fun ApplicationCall.memberGrants(actor: ActiveSession, database: DatabaseRuntime) {
    // Authorization is decided before the query is validated, so a caller without
    // MANAGE_PERMISSIONS learns nothing about expected input.
    val memberId = request.queryParameters.getAll("memberId")?.singleOrNull()
        ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
    when (val read = database.onDatabaseThread { CapabilityGrants(it).read(actor.accountId, memberId) }) {
        CapabilityGrants.Read.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        CapabilityGrants.Read.Invalid -> refuse(HttpStatusCode.BadRequest, "invalid")
        is CapabilityGrants.Read.Items -> respondJson(buildJsonObject {
            put("items", JsonArray(read.grants.map { buildJsonObject { putGrant(it.capability, it.teamId) } }))
        })
    }
}

private suspend fun ApplicationCall.changeGrant(actor: ActiveSession, database: DatabaseRuntime, granting: Boolean) {
    val change = validInput { grantChange() } ?: return
    // grantChange() mirrors the service's require() checks, so an exception from the
    // service is an invariant violation and correctly falls through to guarded's 503.
    val outcome = database.onDatabaseThread { db ->
        val grants = CapabilityGrants(db)
        if (granting) grants.grant(actor.accountId, change.memberId, change.capability, change.scope, change.teamId)
        else grants.revoke(actor.accountId, change.memberId, change.capability, change.scope, change.teamId)
    }
    if (outcome == CapabilityGrants.Change.DENIED) refuse(HttpStatusCode.Forbidden, "forbidden")
    else respond(HttpStatusCode.NoContent)
}

/** One member's rows of the overview (never empty). */
private fun List<CapabilityGrants.OverviewRow>.toJson() = buildJsonObject {
    put("memberId", first().memberId.toString())
    put("firstName", first().firstName)
    put("lastName", first().lastName)
    put("grants", JsonArray(map { grant ->
        buildJsonObject {
            putGrant(grant.capability, grant.teamId)
            if (grant.teamId != null) put("teamName", grant.teamName ?: "")
        }
    }))
}

private fun JsonObjectBuilder.putGrant(capability: String, teamId: UUID?) {
    put("capability", capability)
    put("scope", if (teamId == null) "CLUB" else "TEAM")
    if (teamId != null) put("teamId", teamId.toString())
}

private class GrantChange(
    val memberId: UUID,
    val capability: Capability,
    val scope: CapabilityGrants.Scope,
    val teamId: UUID?,
)

/** Reads and validates the body. Every violation throws [IllegalArgumentException] (mapped to 400). */
private suspend fun ApplicationCall.grantChange(): GrantChange {
    val fields = receiveJsonObject(
        required = setOf("memberId", "capability", "scope"), optional = setOf("teamId"))
    val capability = Capability.valueOf(fields.requiredString("capability"))
    val scope = CapabilityGrants.Scope.valueOf(fields.requiredString("scope"))
    val teamId = fields["teamId"]?.let { UUID.fromString(fields.requiredString("teamId")) }
    require((scope == CapabilityGrants.Scope.TEAM) == (teamId != null))
    require(scope != CapabilityGrants.Scope.TEAM || capability == Capability.VIEW_TEAMS || capability == Capability.MANAGE_TEAMS)
    return GrantChange(UUID.fromString(fields.requiredString("memberId")), capability, scope, teamId)
}
