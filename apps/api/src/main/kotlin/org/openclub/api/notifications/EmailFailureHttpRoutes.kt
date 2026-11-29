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
import org.openclub.api.members.ActorSql
import org.openclub.api.members.ClubCapabilityAccess
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import java.time.OffsetDateTime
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
                val rows = database.onDatabaseThread { db ->
                    if (!ClubCapabilityAccess(db).has(actor.accountId, Capability.EDIT_MEMBERS)) null
                    else db.fetch(
                        """SELECT o.id, m.id AS member_id, m.first_name, m.last_name, o.subject, o.failed_at
                           FROM email_outbox o JOIN members m ON m.id = o.member_id
                           WHERE o.failed_at > now() - INTERVAL '30 days' AND o.failure_dismissed_at IS NULL
                           ORDER BY o.failed_at DESC, o.id
                           LIMIT 200""",
                    )
                } ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("items", buildJsonArray {
                        rows.forEach {
                            add(buildJsonObject {
                                put("id", it.get("id", UUID::class.java).toString())
                                put("memberId", it.get("member_id", UUID::class.java).toString())
                                put("firstName", it.get("first_name", String::class.java))
                                put("lastName", it.get("last_name", String::class.java))
                                put("subject", it.get("subject", String::class.java))
                                put("failedAt", it.get("failed_at", OffsetDateTime::class.java).rfc3339())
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
                val dismissed = database.onDatabaseThread { db ->
                    db.execute(
                        """UPDATE email_outbox SET failure_dismissed_at = now()
                           WHERE id = ? AND failed_at IS NOT NULL AND failure_dismissed_at IS NULL
                             AND ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS)}""",
                        id, actor.accountId,
                    ) == 1
                }
                if (dismissed) call.respond(HttpStatusCode.NoContent) else call.refuse(HttpStatusCode.NotFound, "not_found")
            }
        }
    }
}
