package org.openclub.api.members

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import org.openclub.api.refuse
import java.util.UUID

// What several member routes read from a request besides its body: the member ID, the version and where it came from.

/** For routes that answer a malformed ID like an unknown member; elsewhere [uuidParameter] gives a 400. */
internal fun ApplicationCall.memberId(): UUID? = runCatching { UUID.fromString(parameters["memberId"]) }.getOrNull()

/**
 * True for a request another site started, such as a link or form on a third-party page. Reads that write an audit
 * event (details, export, a dependent's record) refuse these, so no other site can make a member's browser
 * produce a false audit entry or a download. Browsers without Fetch Metadata send no header and are allowed:
 * the session cookie is `SameSite=Lax` and these responses are never readable cross-origin.
 */
internal fun ApplicationCall.isCrossSiteRequest(): Boolean =
    request.headers["Sec-Fetch-Site"]?.let { it != "same-origin" && it != "none" } ?: false

/** A member's row version as a strong ETag, and its strict inverse for `If-Match`. */
internal fun memberETag(version: Long): String = "\"$version\""

internal fun parseMemberETag(value: String): Long? =
    Regex("^\"([1-9][0-9]{0,18})\"$").matchEntire(value.trim())?.groupValues?.get(1)?.toLongOrNull()

/**
 * `If-Match` with the member's version: missing is 428; anything that is not a well-formed version, `*` included, is
 * 412 like a version that is no longer current. Null after refusing.
 */
internal suspend fun ApplicationCall.expectedVersion(): Long? {
    val ifMatch = request.headers[HttpHeaders.IfMatch]
        ?: return null.also { refuse(HttpStatusCode.PreconditionRequired, "precondition_required") }
    return parseMemberETag(ifMatch) ?: null.also { refuse(HttpStatusCode.PreconditionFailed, "changed") }
}
