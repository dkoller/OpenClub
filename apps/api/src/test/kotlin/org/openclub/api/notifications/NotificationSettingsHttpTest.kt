package org.openclub.api.notifications

import org.openclub.api.support.sql
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** The member's own notification switches (OpenAPI 1.19.0). */
internal class NotificationSettingsHttpTest : NotificationsFixture() {
    private suspend fun ApplicationTestBuilder.send(method: HttpMethod, handle: String?, body: String? = null, withCsrf: String? = csrf): HttpResponse =
        client.request("/api/v1/me/notifications") {
            this.method = method
            if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
            if (method != HttpMethod.Get) { header(HttpHeaders.Origin, origin); if (withCsrf != null) header("X-CSRF-Token", withCsrf) }
            if (body != null) { header(HttpHeaders.ContentType, "application/json"); setBody(body) }
        }

    @Test
    fun membersReadAndChangeOnlyTheirOwnSettings() = app {
        val defaults = Json.parseToJsonElement(send(HttpMethod.Get, "player").bodyAsText()).jsonObject
        assertEquals(Json.parseToJsonElement("""{"eventChanges":true,"newEvents":true,"announcements":true,"shiftReminders":true,
            "helpersWanted":true,"answerReminders":true,"squadCalls":true,"teamMessages":true,"language":"de","emailEnabled":true,"hasEmail":true}"""), defaults)
        val body = """{"eventChanges":true,"newEvents":false,"announcements":true,"shiftReminders":false,"language":"fr"}"""
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "player", body).status)
        val changed = Json.parseToJsonElement(send(HttpMethod.Get, "player").bodyAsText()).jsonObject
        assertEquals("false", changed.getValue("newEvents").toString())
        assertEquals("\"fr\"", changed.getValue("language").toString())
        assertEquals("true", Json.parseToJsonElement(send(HttpMethod.Get, "outsider").bodyAsText()).jsonObject.getValue("newEvents").toString(),
            "another member is untouched")
        // helpersWanted (1.24.0) is optional: a body without it keeps the stored choice.
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "player", body.replace("}", ",\"helpersWanted\":false}")).status)
        assertEquals(HttpStatusCode.NoContent, send(HttpMethod.Put, "player", body).status)
        assertEquals("false", Json.parseToJsonElement(send(HttpMethod.Get, "player").bodyAsText()).jsonObject.getValue("helpersWanted").toString())

        val failures = mutableListOf<String>()
        fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
            if (response.status != status) failures += "$label: expected $status but was ${response.status}"
        }
        expect("no session", send(HttpMethod.Get, null), HttpStatusCode.Unauthorized)
        expect("no member", send(HttpMethod.Get, "stranger"), HttpStatusCode.Forbidden)
        expect("change without CSRF", send(HttpMethod.Put, "player", body, withCsrf = null), HttpStatusCode.Forbidden)
        expect("change without member", send(HttpMethod.Put, "stranger", body), HttpStatusCode.Forbidden)
        for (broken in listOf(body.replace("\"fr\"", "\"es\""), body.replace("false,\"announcements\"", "\"false\",\"announcements\""),
            body.replace(",\"language\":\"fr\"", ""), body.replace("}", ",\"email\":\"x@example.invalid\"}"), body.replace("}", ",\"helpersWanted\":\"no\"}"), body.replace("}", ",\"answerReminders\":1}"))) {
            expect(broken, send(HttpMethod.Put, "player", broken), HttpStatusCode.BadRequest)
        }
        assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
        sql { it.execute("DELETE FROM notification_settings WHERE member_id = ?", memberOf.getValue("player")) }
    }
}
