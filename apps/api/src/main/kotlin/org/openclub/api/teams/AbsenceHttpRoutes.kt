package org.openclub.api.teams

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.optionalText
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput
import java.time.LocalDate
import java.util.UUID

/**
 * Absences: `GET`/`POST /api/v1/me/absences`, `DELETE /api/v1/absences/{id}`. Order of answers: session (401); for
 * changes exact Origin and CSRF (403); an active verified member (403); the IDs and body (400); then 403 for a member
 * or absence the caller may not act for, 400 for dates outside the rules.
 */
internal fun Application.installAbsenceHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/me/absences") {
            call.readSession(sessions, cookies) { call.absences(it, database) }
        }
        post("/api/v1/me/absences") {
            call.changeAsMember(sessions, cookies, origin, database) { call.createAbsence(it, database) }
        }
        delete("/api/v1/absences/{absenceId}") {
            call.changeAsMember(sessions, cookies, origin, database) { call.deleteAbsence(it, database) }
        }
    }
}

private suspend fun ApplicationCall.absences(actor: ActiveSession, database: DatabaseRuntime) {
    val listing = database.onDatabaseThread { Absences(it).list(actor.accountId) } ?: return refuse(HttpStatusCode.Forbidden, "forbidden")
    respondJson(listing.toJson())
}

private fun Absences.Listing.toJson() = buildJsonObject {
    put("items", JsonArray(items.map { buildJsonObject {
        put("id", it.id.toString()); put("memberId", it.memberId.toString()); put("firstName", it.firstName)
        put("from", it.from.toString()); put("to", it.to.toString()); put("note", it.note)
    } }))
    put("people", JsonArray(people.map { buildJsonObject { put("id", it.id.toString()); put("firstName", it.firstName) } }))
}

private suspend fun ApplicationCall.createAbsence(actor: ActiveSession, database: DatabaseRuntime) {
    val input = validInput { absenceInput() } ?: return
    when (val result = database.onDatabaseThread { Absences(it).create(actor.accountId, input.memberId, input.from, input.to, input.note) }) {
        is Absences.Created.Done -> respondJson(buildJsonObject { put("id", result.id.toString()) }, HttpStatusCode.Created)
        Absences.Created.Invalid -> refuse(HttpStatusCode.BadRequest, "invalid")
        Absences.Created.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private class AbsenceInput(val memberId: UUID, val from: LocalDate, val to: LocalDate, val note: String?)

/** The member, two ISO dates and an optional note of at most 100 characters, seen by the coaches next to the implied No. */
private suspend fun ApplicationCall.absenceInput(): AbsenceInput {
    val body = receiveJsonObject(setOf("memberId", "from", "to"), setOf("note"))
    return AbsenceInput(UUID.fromString(body.requiredString("memberId")), strictDate(body.requiredString("from")),
        strictDate(body.requiredString("to")), text(body.optionalText("note"), NOTE_LENGTH))
}

private suspend fun ApplicationCall.deleteAbsence(actor: ActiveSession, database: DatabaseRuntime) {
    val absence = validInput { uuidParameter("absenceId") } ?: return
    if (database.onDatabaseThread { Absences(it).delete(actor.accountId, absence) }) {
        respondText("", status = HttpStatusCode.NoContent)
    } else {
        refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}
