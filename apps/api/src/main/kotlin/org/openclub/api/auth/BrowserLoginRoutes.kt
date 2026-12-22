package org.openclub.api.auth

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import org.openclub.api.refuse
import org.openclub.api.unavailableOnFailure

/** HTTP boundary: all identity and session operations are server-owned. */
internal interface BrowserLoginOperations {
    suspend fun begin(): PendingOidcLogin

    /** [device] is the rough device name from [AuthSessions.Device], never the browser's own string. */
    suspend fun finish(state: String, browserBinding: String?, code: String, previousSession: String?, device: String?): IssuedSession?
}

private const val RATE_LIMITED = "Authentication rate limited"
private const val UNAVAILABLE = "Authentication unavailable"

internal fun Application.installBrowserLogin(
    operations: BrowserLoginOperations,
    cookies: AuthCookiePolicy,
    admission: AuthAdmissionLimiter = AuthAdmissionLimiter(),
) {
    routing {
        get("/api/v1/auth/login") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            if (!admission.allowLogin()) return@get call.refuseRateLimited()
            call.unavailableOnFailure(UNAVAILABLE) {
                val pending = operations.begin()
                call.response.cookies.append(cookies.loginBinding(pending.browserBinding))
                call.respondRedirect(pending.authorization.url.toASCIIString(), permanent = false)
            }
        }
        get("/api/v1/auth/callback") {
            call.response.headers.append(HttpHeaders.CacheControl, "no-store")
            // Always discard the one-time browser binding, including on provider errors.
            call.response.cookies.append(cookies.clearLogin())
            if (!admission.allowCallback()) return@get call.refuseRateLimited()
            val (state, code) = call.callbackInput()
                ?: return@get call.refuse(HttpStatusCode.BadRequest, "invalid", "Invalid authentication response")
            // No token, nonce, code or provider error is ever reflected to the client, nor logged:
            // the log gets only the exception classes and stack frames.
            call.unavailableOnFailure(UNAVAILABLE) {
                val issued = operations.finish(
                    state, call.request.cookies[cookies.loginName],
                    code, call.request.cookies[cookies.sessionName],
                    AuthSessions.Device.label(call.request.headers[HttpHeaders.UserAgent]),
                ) ?: return@get call.refuse(HttpStatusCode.Unauthorized, "unauthenticated", "Authentication rejected")
                call.response.cookies.append(cookies.session(issued.handle))
                call.response.headers.append(HttpHeaders.Location, "/")
                call.respond(HttpStatusCode.SeeOther)
            }
        }
    }
}

private suspend fun ApplicationCall.refuseRateLimited() {
    response.headers.append(HttpHeaders.RetryAfter, "60")
    refuse(HttpStatusCode.TooManyRequests, "rate_limited", RATE_LIMITED)
}

/** Exactly one `state` and one usable `code`, and no provider `error`; anything else is null. */
private fun ApplicationCall.callbackInput(): Pair<String, String>? {
    val query = request.queryParameters
    val state = query.getAll("state")?.singleOrNull()?.takeIf(String::isNotBlank)
    val code = query.getAll("code")?.singleOrNull()
        ?.takeIf { it.isNotBlank() && it.length <= 4096 && it.none(Char::isISOControl) }
    return if (state == null || code == null || !query.getAll("error").isNullOrEmpty()) null else state to code
}
