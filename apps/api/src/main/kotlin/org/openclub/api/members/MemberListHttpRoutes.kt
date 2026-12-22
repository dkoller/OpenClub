package org.openclub.api.members

import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DataRefusedException
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.database.onDatabaseThreadRefusingBadData
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readBounded
import org.openclub.api.readSession
import org.openclub.api.refuse
import org.openclub.api.respondJson
import org.openclub.api.validInput

/** At most 512 KiB of CSV, enough for 1,000 members with every column. */
private const val MAX_CSV_BYTES = 512 * 1024

/**
 * Member list export and import for `EDIT_MEMBERS` (OpenAPI 1.13.0, ADR-0008 addendum 17).
 * The export answers session (401), a cross-site request (403), the grant (403), then `lang` (400), and is a
 * `no-store` attachment. The import answers session (401), exact Origin and CSRF (403), the grant (403), then the
 * mode, content type and file (400); `mode=preview` changes nothing, `mode=commit` creates the rows the preview marks OK.
 */
internal fun Application.installMemberListHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/members/export.csv") {
            call.readSession(sessions, cookies) { call.exportMembers(it, database) }
        }
        post("/api/v1/members/import") {
            call.guarded(sessions, cookies, origin, database, Capability.EDIT_MEMBERS) { call.importMembers(it, database) }
        }
    }
}

private suspend fun ApplicationCall.exportMembers(actor: ActiveSession, database: DatabaseRuntime) {
    val allowed = !isCrossSiteRequest() && database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, Capability.EDIT_MEMBERS) }
    if (!allowed) return refuse(HttpStatusCode.Forbidden, "forbidden")
    val language = validInput { languageInput() } ?: return
    val csv = database.onDatabaseThread { MemberListTransfer(it).export(actor.accountId, language) }
    if (csv == null) refuse(HttpStatusCode.Forbidden, "forbidden")
    else {
        response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment
            .withParameter(ContentDisposition.Parameters.FileName, "members-${database.today()}.csv").toString())
        response.header("X-Content-Type-Options", "nosniff")
        respondText(csv, ContentType.Text.CSV.withParameter("charset", "utf-8"))
    }
}

private fun ApplicationCall.languageInput(): String {
    val query = request.queryParameters
    require(query.names().all { it == "lang" } && (query.getAll("lang")?.size ?: 0) <= 1) { "query" }
    return (query["lang"] ?: "en").also { require(it in MemberCsv.languages) { "lang" } }
}

private suspend fun ApplicationCall.importMembers(actor: ActiveSession, database: DatabaseRuntime) {
    val input = validInput { importInput() } ?: return
    try {
        val result = database.onDatabaseThreadRefusingBadData { MemberListTransfer(it).importRows(actor.accountId, input.table, input.commit) }
        if (result == null) refuse(HttpStatusCode.Forbidden, "forbidden") else respondJson(result.toJson())
    } catch (_: IllegalArgumentException) {
        refuse(HttpStatusCode.BadRequest, "invalid")
    } catch (_: DataRefusedException) {
        refuse(HttpStatusCode.BadRequest, "invalid")
    }
}

private class ImportInput(val commit: Boolean, val table: List<List<String>>)

private suspend fun ApplicationCall.importInput(): ImportInput {
    val query = request.queryParameters
    require(query.names().all { it == "mode" } && query["mode"] in setOf("preview", "commit")) { "mode" }
    val type = requireNotNull(request.headers.getAll(HttpHeaders.ContentType)?.singleOrNull()) { "Content-Type" }
    require(runCatching { ContentType.parse(type).withoutParameters() }.getOrNull() == ContentType.Text.CSV) { "Content-Type" }
    return ImportInput(query["mode"] == "commit", MemberCsv.parse(MemberCsv.decode(readBounded(receiveChannel(), MAX_CSV_BYTES))))
}

private fun MemberListTransfer.Imported.toJson() = buildJsonObject {
    put("rows", JsonArray(rows.map { item -> buildJsonObject {
        put("line", item.row.line)
        put("firstName", item.row.firstName)
        put("lastName", item.row.lastName)
        put("status", item.status.name)
        put("problems", JsonArray(item.row.problems.sorted().map { JsonPrimitive(it.name) }))
    } }))
    put("counts", buildJsonObject {
        put("ok", rows.count { it.status == MemberListTransfer.Status.OK })
        put("duplicate", rows.count { it.status == MemberListTransfer.Status.DUPLICATE })
        put("invalid", rows.count { it.status == MemberListTransfer.Status.INVALID })
    })
    put("created", created)
}
