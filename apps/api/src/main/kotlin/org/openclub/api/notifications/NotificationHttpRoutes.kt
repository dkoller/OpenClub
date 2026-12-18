package org.openclub.api.notifications

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonPrimitive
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
import org.openclub.api.requiredBoolean
import org.openclub.api.requiredString

/**
 * `GET` and `PUT /api/v1/me/notifications` (OpenAPI 1.19.0, ADR-0008 addendum 23). Session (401); for the change
 * exact Origin and CSRF (403); an active verified member (403); then the body (400). `emailEnabled` says whether this
 * installation sends email at all, `hasEmail` whether the member has an address. Not audited (the member's own
 * preference).
 */
internal fun Application.installNotificationHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    notifier: Notifier,
) {
    routing {
        get("/api/v1/me/notifications") {
            call.readSession(sessions, cookies) { actor ->
                val settings = database.onDatabaseThread { NotificationSettings(it).read(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject {
                    put("eventChanges", settings.eventChanges)
                    put("newEvents", settings.newEvents)
                    put("announcements", settings.announcements)
                    put("shiftReminders", settings.shiftReminders)
                    put("helpersWanted", settings.helpersWanted)
                    put("answerReminders", settings.answerReminders)
                    put("squadCalls", settings.squadCalls)
                    put("teamMessages", settings.teamMessages)
                    put("language", JsonPrimitive(settings.language))
                    put("emailEnabled", notifier.sendsEmail)
                    put("hasEmail", settings.hasEmail)
                })
            }
        }
        put("/api/v1/me/notifications") {
            call.guarded(sessions, cookies, origin, database, null) { actor ->
                val current = database.onDatabaseThread { NotificationSettings(it).read(actor.accountId) }
                    ?: return@guarded call.refuse(HttpStatusCode.Forbidden, "forbidden")
                val settings = try {
                    // helpersWanted (1.24.0) and answerReminders (1.25.0) are optional, so an older page keeps the stored choice.
                    val body = call.receiveJsonObject(setOf("eventChanges", "newEvents", "announcements", "shiftReminders", "language"),
                        setOf("helpersWanted", "answerReminders", "squadCalls", "teamMessages"))
                    val helpersWanted = if ("helpersWanted" in body) body.requiredBoolean("helpersWanted") else current.helpersWanted
                    val answerReminders = if ("answerReminders" in body) body.requiredBoolean("answerReminders") else current.answerReminders
                    val squadCalls = if ("squadCalls" in body) body.requiredBoolean("squadCalls") else current.squadCalls
                    val teamMessages = if ("teamMessages" in body) body.requiredBoolean("teamMessages") else current.teamMessages
                    val language = body.requiredString("language")
                    require(language in setOf("de", "en", "fr", "it")) { "language" }
                    NotificationSettings.Settings(body.requiredBoolean("eventChanges"), body.requiredBoolean("newEvents"),
                        body.requiredBoolean("announcements"), body.requiredBoolean("shiftReminders"), helpersWanted, answerReminders, language, hasEmail = false, squadCalls = squadCalls, teamMessages = teamMessages)
                } catch (_: IllegalArgumentException) {
                    return@guarded call.refuse(HttpStatusCode.BadRequest, "invalid")
                }
                if (!database.onDatabaseThread { NotificationSettings(it).replace(actor.accountId, settings) }) {
                    return@guarded call.refuse(HttpStatusCode.Forbidden, "forbidden")
                }
                call.respondText("", status = HttpStatusCode.NoContent)
            }
        }
    }
}
