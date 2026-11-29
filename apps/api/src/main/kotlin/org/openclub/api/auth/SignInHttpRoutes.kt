package org.openclub.api.auth

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.respond
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.rfc3339
import java.util.UUID

/**
 * A person's own sign-ins (OpenAPI 1.43.0, ADR-0008 addendum 47): `GET /api/v1/me/sessions`,
 * `DELETE /api/v1/me/sessions/{sessionId}` and `POST /api/v1/me/sessions/sign-out-others`. Any signed-in account,
 * member or not; the account is the one that owns the request's own session, so nobody reaches another person's
 * sign-ins. Writes need exact Origin and CSRF (403). Not audited: a person's own browser sessions.
 */
internal fun Application.installSignInHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/me/sessions") {
            call.readSession(sessions, cookies) {
                val handle = call.request.cookies[cookies.sessionName]!!
                val signIns = database.onDatabaseThread { AuthSessions(it).list(handle) }
                call.respondJson(buildJsonObject {
                    put("items", buildJsonArray {
                        signIns.forEach { signIn ->
                            add(buildJsonObject {
                                put("id", signIn.id.toString())
                                put("current", signIn.current)
                                put("device", signIn.device?.let(::JsonPrimitive) ?: JsonNull)
                                put("signedInAt", signIn.signedInAt.rfc3339())
                                put("lastUsedAt", signIn.lastUsedAt.rfc3339())
                                put("endsAt", signIn.endsAt.rfc3339())
                            })
                        }
                    })
                })
            }
        }
        delete("/api/v1/me/sessions/{sessionId}") {
            call.guarded(sessions, cookies, origin, database, null) {
                val id = runCatching { UUID.fromString(call.parameters["sessionId"]) }.getOrNull()
                    ?: return@guarded call.refuse(HttpStatusCode.BadRequest, "invalid")
                val handle = call.request.cookies[cookies.sessionName]!!
                if (database.onDatabaseThread { AuthSessions(it).end(handle, id) }) call.respond(HttpStatusCode.NoContent)
                else call.refuse(HttpStatusCode.NotFound, "not_found")
            }
        }
        post("/api/v1/me/sessions/sign-out-others") {
            call.guarded(sessions, cookies, origin, database, null) {
                val handle = call.request.cookies[cookies.sessionName]!!
                val ended = database.onDatabaseThread { AuthSessions(it).endOthers(handle) }
                call.respondJson(buildJsonObject { put("ended", ended) })
            }
        }
    }
}
