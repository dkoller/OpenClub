package org.openclub.api.notifications

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import java.util.UUID

/**
 * Undelivered emails (OpenAPI 1.43.0, ADR-0008 addendum 47): messages the mail worker gave up on in the last 30 days
 * and nobody dismissed, for `EDIT_MEMBERS` holders, so the address can be fixed. Only the member's name, the subject
 * and the time: the text is cleared when a message is given up. `GET /api/v1/email-failures` and
 * `DELETE /api/v1/email-failures/{failureId}` (dismiss; the right is checked in the same statement).
 */
internal fun Application.installEmailFailureHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/email-failures") {
            call.readSession(sessions, cookies) { actor ->
                val rows = database.onDatabaseThread { EmailFailures(it).list(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("items", buildJsonArray {
                        rows.forEach {
                            add(buildJsonObject {
                                put("id", it.id.toString())
                                put("memberId", it.memberId.toString())
                                put("firstName", it.firstName)
                                put("lastName", it.lastName)
                                put("subject", it.subject)
                                put("failedAt", it.failedAt.rfc3339())
                            })
                        }
                    })
                })
            }
        }
        delete("/api/v1/email-failures/{failureId}") {
            call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { actor ->
                val id = runCatching { UUID.fromString(call.parameters["failureId"]) }.getOrNull()
                    ?: return@guarded call.refuse(HttpStatusCode.BadRequest, "invalid")
                val dismissed = database.onDatabaseThread { EmailFailures(it).dismiss(actor.accountId, id) }
                if (dismissed) call.respond(HttpStatusCode.NoContent) else call.refuse(HttpStatusCode.NotFound, "not_found")
            }
        }
    }
}
