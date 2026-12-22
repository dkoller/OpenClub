package org.openclub.api.auth

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import org.openclub.api.isJsonContentType
import org.openclub.api.readBounded
import org.openclub.api.refuse
import org.openclub.api.unavailableOnFailure

private const val SIGN_IN_REQUIRED = "Authentication required"
private const val SESSIONS_UNAVAILABLE = "Session storage unavailable"
private const val MAX_LOGOUT_BYTES = 256
private val EMPTY_OBJECT = Regex("""[ \t\r\n]*\{[ \t\r\n]*}[ \t\r\n]*""")

/**
 * Not [org.openclub.api.readSession] and [org.openclub.api.guarded]: these answers carry the message the sign-in
 * contract requires, and logout checks Origin and body before the session, which it reads and ends in one step.
 */
internal fun Application.installSessionRoutes(
    operations: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
) {
    routing {
        get("/api/v1/auth/me") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            call.unavailableOnFailure(SESSIONS_UNAVAILABLE) {
                val session = operations.read(call.request.cookies[cookies.sessionName])
                    ?: return@get call.refuse(HttpStatusCode.Unauthorized, "unauthenticated", SIGN_IN_REQUIRED)
                // Both fields are server-owned UUID/base64url values, never arbitrary user text.
                call.respondText("""{"accountId":"${session.accountId}","csrfToken":"${session.csrfToken}"}""",
                    ContentType.Application.Json)
            }
        }
        post("/api/v1/auth/logout") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            if (call.request.headers.getAll(HttpHeaders.Origin) != listOf(origin)) {
                return@post call.refuse(HttpStatusCode.Forbidden, "forbidden", "Origin rejected")
            }
            call.unavailableOnFailure(SESSIONS_UNAVAILABLE) {
                if (!call.hasEmptyJsonObject()) {
                    return@post call.refuse(HttpStatusCode.BadRequest, "invalid", "Expected an empty JSON object")
                }
                call.logout(operations, cookies)
            }
        }
    }
}

/** The contract requires an empty JSON object; its declared size is checked first and its bytes are capped. */
private suspend fun ApplicationCall.hasEmptyJsonObject(): Boolean {
    val declared = request.headers[HttpHeaders.ContentLength]?.toLongOrNull() ?: 0
    if (!isJsonContentType(request.headers.getAll(HttpHeaders.ContentType)) || declared > MAX_LOGOUT_BYTES) return false
    return try {
        EMPTY_OBJECT.matches(readBounded(receiveChannel(), MAX_LOGOUT_BYTES).toString(Charsets.UTF_8))
    } catch (_: IllegalArgumentException) {
        false
    }
}

private suspend fun ApplicationCall.logout(operations: BrowserSessionOperations, cookies: AuthCookiePolicy) {
    val token = request.headers.getAll("X-CSRF-Token")?.singleOrNull()
    when (operations.logout(request.cookies[cookies.sessionName], token)) {
        LogoutResult.REVOKED -> {
            response.cookies.append(cookies.clearSession())
            respond(HttpStatusCode.NoContent)
        }
        LogoutResult.UNAUTHENTICATED -> refuse(HttpStatusCode.Unauthorized, "unauthenticated", SIGN_IN_REQUIRED)
        LogoutResult.FORBIDDEN -> refuse(HttpStatusCode.Forbidden, "forbidden", "CSRF token rejected")
    }
}
