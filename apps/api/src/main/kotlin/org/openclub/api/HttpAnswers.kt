package org.openclub.api

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respondText
import jakarta.mail.MessagingException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import org.jooq.exception.DataAccessException
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.members.ClubCapabilityAccess
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.sql.SQLException
import java.sql.SQLTransientConnectionException
import java.time.DateTimeException
import java.util.UUID
import java.util.concurrent.TimeoutException

/**
 * Every refusal of the API: one JSON object with a stable `code` and the given status. Only the sign-in routes
 * (`/v1/auth`) pass a [message], because their own contract (`auth-api-proposal.yaml`) requires one. Both are constants
 * of this code, never input.
 */
internal suspend fun ApplicationCall.refuse(status: HttpStatusCode, code: String, message: String? = null) =
    respondText(if (message == null) """{"code":"$code"}""" else """{"code":"$code","message":"$message"}""",
        ContentType.Application.Json, status)

/** The path parameter [name] as an ID; a malformed one throws [IllegalArgumentException] (see [validInput]). */
internal fun ApplicationCall.uuidParameter(name: String): UUID = UUID.fromString(requireNotNull(parameters[name]))

/**
 * What [parse] reads from the path, query, headers and body, or null after answering 400 `invalid`. A violation is an
 * [IllegalArgumentException] or a date or time that does not exist; which rule failed is never told. Call it only
 * after the route's authorization, and keep service calls out of it: their failures are not the caller's.
 */
internal suspend inline fun <T : Any> ApplicationCall.validInput(parse: () -> T): T? {
    val input = try {
        parse()
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: DateTimeException) {
        null
    }
    if (input == null) refuse(HttpStatusCode.BadRequest, "invalid")
    return input
}

/**
 * Runs [block]; any failure other than cancellation is logged (no personal data, see [logFailure]) and answered 503.
 * Cancellation is rethrown: a visitor who closed the tab is not a failure. Inline, so `return@get` still works inside.
 */
internal suspend inline fun ApplicationCall.unavailableOnFailure(message: String? = null, block: () -> Unit) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logFailure(failure)
        refuse(HttpStatusCode.ServiceUnavailable, "unavailable", message)
    }
}

/** A read: session (401), then the route's own checks; no Origin or CSRF; never cacheable; faults are 503. */
internal suspend fun ApplicationCall.readSession(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    block: suspend (ActiveSession) -> Unit,
) {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    unavailableOnFailure {
        val actor = sessions.read(request.cookies[cookies.sessionName])
            ?: return refuse(HttpStatusCode.Unauthorized, "unauthenticated")
        block(actor)
    }
}

/**
 * Whether [failure] comes from something this process depends on (the database, the network, the mail server) and not from this code.
 * The client gets a 503 either way, as the contract says; the log must tell the two apart, because an outage passes
 * and a defect needs a fix.
 */
internal fun isOutage(failure: Throwable): Boolean = generateSequence(failure) { it.cause }.take(10).any { cause ->
    when (cause) {
        // Connection lost or refused (08), out of resources (53), shut down or statement timeout (57).
        is SQLException -> cause is SQLTransientConnectionException || cause.sqlState?.take(2) in setOf("08", "53", "57")
        is IOException, is TimeoutException, is MessagingException -> true
        else -> false
    }
}

private val failures = LoggerFactory.getLogger("org.openclub.api.failures")

/**
 * Logs why a request ended in 503: method, path (no query string, so no searched names), the exception classes,
 * the SQL state when there is one and the stack frames. Exception messages are left out on purpose: database
 * messages can quote the values that failed (an email address, a name), and nothing personal may reach the log.
 */
internal fun ApplicationCall.logFailure(failure: Throwable) =
    logFailure("${request.httpMethod.value} ${routeShape(request.path())}", failure)

private val word = Regex("^[a-z][a-z-]*$")
private val version = Regex("^v[0-9]+$")
private val uuid = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/**
 * The path with every ID shown as `{id}` and every other non-word segment as `{secret}`: no member, event or team
 * IDs, and never the calendar feed secret (`/api/v1/calendar/{secret}`), which the API promises not to log.
 */
internal fun routeShape(path: String): String = path.split('/').joinToString("/") { segment ->
    when {
        uuid.matches(segment) -> "{id}"
        segment.isEmpty() || word.matches(segment) || version.matches(segment) -> segment
        else -> "{secret}"
    }
}

/** The same for work outside a request (mail and push workers, cleanup), with a short name for the job. */
internal fun logFailure(where: String, failure: Throwable) {
    failures.error("{} failed ({}): {}", where, if (isOutage(failure)) "outage" else "unexpected error", describeFailure(failure))
}

/**
 * One step of a background job. Its failure is logged and answered null, so it never stops the steps after it: a broken
 * reminder must not hold up every email, nor one deletion rule the others.
 */
internal suspend fun <T> jobStep(name: String, step: suspend () -> T): T? = try {
    step()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    logFailure(name, failure)
    null
}

private val workers = LoggerFactory.getLogger("org.openclub.api.workers")

/** A warning from a background job: counts and job names only, never addresses, names or message text. */
internal fun logWarning(message: String) {
    workers.warn(message)
}

internal fun describeFailure(failure: Throwable): String = buildString {
    var current: Throwable? = failure
    var depth = 0
    while (current != null && depth < 5) {
        if (depth > 0) append(" <- caused by ")
        append(current::class.qualifiedName ?: current::class.java.name)
        val state = (current as? SQLException)?.sqlState ?: (current as? DataAccessException)?.sqlState()
        if (state != null) append(" [SQL state ").append(state).append(']')
        current.stackTrace.filter { it.className.startsWith("org.openclub") }.take(6).forEach {
            append("\n    at ").append(it.className).append('.').append(it.methodName).append(':').append(it.lineNumber)
        }
        current = current.cause?.takeIf { it !== current }
        depth++
    }
}

/**
 * The shared order of answers: session (401), exact Origin and session CSRF (403), the capability if the route
 * needs one (403), and only then the route's own validation and work. Any unexpected failure is a 503.
 */
internal suspend fun ApplicationCall.guarded(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
    capability: ClubCapabilityAccess.Capability?,
    block: suspend (ActiveSession) -> Unit,
) {
    response.headers.append(HttpHeaders.CacheControl, "no-store")
    unavailableOnFailure {
        val actor = sessions.read(request.cookies[cookies.sessionName])
            ?: return refuse(HttpStatusCode.Unauthorized, "unauthenticated")
        if (!isSameOriginWrite(actor, origin)) {
            return refuse(HttpStatusCode.Forbidden, "forbidden")
        }
        if (capability != null &&
            !database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, capability) }) {
            return refuse(HttpStatusCode.Forbidden, "forbidden")
        }
        block(actor)
    }
}

/**
 * A write must carry exactly our Origin and exactly the session's CSRF token. The token is compared in constant
 * time so its value cannot be guessed from response timing.
 */
internal fun ApplicationCall.isSameOriginWrite(actor: ActiveSession, origin: String): Boolean {
    if (request.headers.getAll(HttpHeaders.Origin) != listOf(origin)) return false
    val token = request.headers.getAll("X-CSRF-Token")?.singleOrNull() ?: return false
    return MessageDigest.isEqual(token.toByteArray(StandardCharsets.UTF_8), actor.csrfToken.toByteArray(StandardCharsets.UTF_8))
}

internal suspend fun ApplicationCall.respondJson(body: JsonObject, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(body.toString(), ContentType.Application.Json, status)

/**
 * A timestamp as the contract promises it: RFC 3339 in UTC, always with seconds ("2026-12-01T17:00:00Z").
 * `OffsetDateTime.toString()` drops ":00" seconds, which strict RFC 3339 readers refuse (review of 2026-11-28).
 */
internal fun java.time.OffsetDateTime.rfc3339(): String =
    java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(withOffsetSameInstant(java.time.ZoneOffset.UTC))

/** [rfc3339] for a database value that is a timestamp, or null. */
internal fun rfc3339(value: Any?): String? = (value as java.time.OffsetDateTime?)?.rfc3339()
