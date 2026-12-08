package org.openclub.api.notifications

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredString
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import org.openclub.api.rfc3339

/**
 * `GET /api/v1/me/push`, `PUT` and `DELETE /api/v1/me/push-subscriptions` and `GET /api/v1/me/push-inbox` (OpenAPI
 * 1.33.0, ADR-0008 addendum 37). Session (401); for changes exact Origin and CSRF (403); an active membership (403);
 * then the body (400): an endpoint on one of the operator's push hosts. Not audited (the member's own device).
 */
internal fun Application.installPushHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    push: PushConfig?,
) {
    routing {
        get("/api/v1/me/push") {
            call.readSession(sessions, cookies) { actor ->
                val count = database.onDatabaseThread { PushSubscriptions(it).count(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("enabled", push != null)
                    put("publicKey", push?.publicKey?.let(::JsonPrimitive) ?: JsonNull)
                    put("devices", count)
                })
            }
        }
        put("/api/v1/me/push-subscriptions") { call.subscription(sessions, cookies, origin, database, push, add = true) }
        delete("/api/v1/me/push-subscriptions") { call.subscription(sessions, cookies, origin, database, push, add = false) }
        get("/api/v1/me/push-inbox") {
            call.readSession(sessions, cookies) { actor ->
                val query = call.request.queryParameters
                val since = try {
                    require(query.names().all { it == "since" } && (query.getAll("since")?.size ?: 0) <= 1)
                    query["since"]?.let(OffsetDateTime::parse) ?: OffsetDateTime.now().minusDays(2)
                } catch (_: IllegalArgumentException) {
                    return@readSession call.refuse(HttpStatusCode.BadRequest, "invalid")
                } catch (_: DateTimeParseException) {
                    return@readSession call.refuse(HttpStatusCode.BadRequest, "invalid")
                }
                val items = database.onDatabaseThread { PushSubscriptions(it).inbox(actor.accountId, since) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("items", buildJsonArray {
                        items.forEach { add(buildJsonObject {
                            put("kind", it.kind); put("subject", it.subject); put("createdAt", it.createdAt.rfc3339())
                        }) }
                    })
                })
            }
        }
    }
}

private suspend fun io.ktor.server.application.ApplicationCall.subscription(
    sessions: BrowserSessionOperations, cookies: AuthCookiePolicy, origin: String, database: DatabaseRuntime,
    push: PushConfig?, add: Boolean,
) = guarded(sessions, cookies, origin, database, null) { actor ->
    if (database.onDatabaseThread { PushSubscriptions(it).count(actor.accountId) } == null) {
        return@guarded refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    if (push == null) return@guarded refuse(HttpStatusCode.Conflict, "push_off")
    val endpoint = try {
        receiveJsonObject(setOf("endpoint")).requiredString("endpoint").takeIf(push::allows) ?: throw IllegalArgumentException("endpoint")
    } catch (_: IllegalArgumentException) {
        return@guarded refuse(HttpStatusCode.BadRequest, "invalid")
    }
    val done = database.onDatabaseThread {
        if (add) PushSubscriptions(it).add(actor.accountId, endpoint) == true else PushSubscriptions(it).remove(actor.accountId, endpoint)
    }
    if (!done) return@guarded refuse(HttpStatusCode.Forbidden, "forbidden")
    respondText("", status = HttpStatusCode.NoContent)
}
