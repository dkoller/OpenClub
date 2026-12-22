package org.openclub.api.auth

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.*
import org.openclub.api.members.*
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Handle belongs exclusively in an HttpOnly cookie; CSRF token is returned by /auth/me. */
internal data class IssuedSession(val handle: String, val csrfToken: String)

/** Authentication proves a person, not membership or a club-specific role. */
internal data class ActiveSession(val accountId: UUID, val csrfToken: String)

internal enum class LogoutResult { REVOKED, UNAUTHENTICATED, FORBIDDEN }

/**
 * Internal PostgreSQL-backed opaque sessions. [accountId] must already be resolved
 * from a VERIFIED issuer+subject identity, never directly from request data.
 *
 * Every call is blocking JDBC; run off Ktor event loops on a bounded I/O dispatcher.
 * No HTTP auth routes or cookies are enabled by this class.
 */
internal class AuthSessions(
    private val database: DSLContext,
    private val random: SecureRandom = SecureRandom(),
) {
    fun create(accountId: UUID, device: String? = null): IssuedSession {
        val issued = newSecrets()
        // A new session is a login: record it for the account-retention rule (V13).
        database.execute("UPDATE accounts SET last_login_at = CURRENT_TIMESTAMP WHERE id = ?", accountId)
        database.execute(
            """INSERT INTO auth_sessions
               (session_hash, account_id, csrf_token, device, idle_expires_at, absolute_expires_at)
               VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP + INTERVAL '$IDLE',
                       CURRENT_TIMESTAMP + INTERVAL '$ABSOLUTE')""",
            digest(issued.handle), accountId, issued.csrfToken, device,
        )
        return issued
    }

    /**
     * Re-login is all-or-nothing: an insert failure must not revoke a valid
     * existing browser session. Use the transaction-scoped DSLContext for both
     * statements, not this class's outer context.
     */
    fun replace(previousHandle: String?, accountId: UUID, device: String? = null): IssuedSession =
        database.transactionResult { configuration ->
            val sessions = AuthSessions(DSL.using(configuration), random)
            if (previousHandle != null) sessions.revoke(previousHandle)
            sessions.create(accountId, device)
        }

    /** One of a person's sign-ins as `GET /v1/me/sessions` shows it (OpenAPI 1.43.0, ADR-0008 addendum 47). */
    data class SignIn(
        val id: UUID, val current: Boolean, val device: String?,
        val signedInAt: java.time.OffsetDateTime, val lastUsedAt: java.time.OffsetDateTime,
        val endsAt: java.time.OffsetDateTime,
    )

    /** The valid sign-ins of the account that owns [handle], this one first, then the most recently used. */
    fun list(handle: String): List<SignIn> = database.fetch(
        """SELECT s.id, s.session_hash = ? AS current, s.device, s.created_at, s.last_used_at,
                  LEAST(s.idle_expires_at, s.absolute_expires_at) AS ends_at
           FROM auth_sessions s
           WHERE s.account_id = (SELECT account_id FROM auth_sessions WHERE session_hash = ?)
             AND s.idle_expires_at > CURRENT_TIMESTAMP AND s.absolute_expires_at > CURRENT_TIMESTAMP
           ORDER BY current DESC, s.last_used_at DESC, s.id""",
        digest(handle), digest(handle),
    ).map {
        SignIn(
            it.get("id", UUID::class.java), it.get("current", Boolean::class.java), it.get("device", String::class.java),
            it.get("created_at", java.time.OffsetDateTime::class.java), it.get("last_used_at", java.time.OffsetDateTime::class.java),
            it.get("ends_at", java.time.OffsetDateTime::class.java),
        )
    }

    /** Ends another sign-in of the same account; false when [id] is unknown, someone else's or the current one. */
    fun end(handle: String, id: UUID): Boolean = database.execute(
        """DELETE FROM auth_sessions
           WHERE id = ? AND session_hash <> ?
             AND account_id = (SELECT account_id FROM auth_sessions WHERE session_hash = ?)""",
        id, digest(handle), digest(handle),
    ) == 1

    /** Ends every other sign-in of the account; answers how many. */
    fun endOthers(handle: String): Int = database.execute(
        """DELETE FROM auth_sessions
           WHERE session_hash <> ? AND account_id = (SELECT account_id FROM auth_sessions WHERE session_hash = ?)""",
        digest(handle), digest(handle),
    )

    /** Refresh idle expiry only for valid sessions with a current verified identity. */
    fun find(handle: String?): ActiveSession? = touch(handle)

    /** Lock the session so rotation/re-login cannot race CSRF validation and deletion. */
    fun logout(handle: String?, csrfToken: String?): LogoutResult {
        if (!validSecret(handle)) return LogoutResult.UNAUTHENTICATED
        return database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            val row = db.fetchOne(
                """SELECT csrf_token FROM auth_sessions WHERE session_hash = ?
                   AND idle_expires_at > CURRENT_TIMESTAMP
                   AND absolute_expires_at > CURRENT_TIMESTAMP FOR UPDATE""",
                digest(handle!!),
            )
            if (row == null) LogoutResult.UNAUTHENTICATED
            else if (!validSecret(csrfToken) || !MessageDigest.isEqual(
                    row.get("csrf_token", String::class.java)!!.toByteArray(StandardCharsets.US_ASCII),
                    csrfToken!!.toByteArray(StandardCharsets.US_ASCII),
                )) LogoutResult.FORBIDDEN
            else {
                db.execute("DELETE FROM auth_sessions WHERE session_hash = ?", digest(handle))
                LogoutResult.REVOKED
            }
        }
    }

    /**
     * Slides the idle deadline of a valid session (never past its absolute one). The row is written only when that moves
     * the deadline by more than a minute, so a page loading several panels reads the session without rewriting it
     * (backend review 2026-11-29). Writes check Origin and the CSRF token separately, in HttpAnswers.isSameOriginWrite.
     */
    private fun touch(handle: String?): ActiveSession? {
        if (!validSecret(handle)) return null
        val row = database.fetchOne("""WITH valid AS (
                SELECT s.session_hash, s.account_id, s.csrf_token,
                       LEAST(s.absolute_expires_at, CURRENT_TIMESTAMP + INTERVAL '$IDLE') AS slid, s.idle_expires_at
                FROM auth_sessions s
                WHERE s.session_hash = ?
                  AND s.idle_expires_at > CURRENT_TIMESTAMP
                  AND s.absolute_expires_at > CURRENT_TIMESTAMP
                  AND EXISTS (SELECT 1 FROM account_identities identity WHERE identity.account_id = s.account_id)),
            slide AS (
                UPDATE auth_sessions a SET last_used_at = CURRENT_TIMESTAMP, idle_expires_at = valid.slid
                FROM valid WHERE a.session_hash = valid.session_hash AND valid.idle_expires_at < valid.slid - INTERVAL '1 minute')
            SELECT account_id, csrf_token FROM valid""", digest(handle!!)) ?: return null
        return ActiveSession(
            requireNotNull(row.get("account_id", UUID::class.java)),
            requireNotNull(row.get("csrf_token", String::class.java)),
        )
    }

    /** Logout is idempotent; an invalid or already revoked handle has no effect. */
    fun revoke(handle: String?): Boolean =
        validSecret(handle) &&
            database.execute("DELETE FROM auth_sessions WHERE session_hash = ?", digest(handle!!)) == 1

    fun pruneExpired(): Int =
        database.execute(
            "DELETE FROM auth_sessions WHERE idle_expires_at <= CURRENT_TIMESTAMP OR absolute_expires_at <= CURRENT_TIMESTAMP"
        )

    companion object {
        /** Owner decision 2026-11-29: 14 days without use, 90 days at most, in hours so that a clock change never adds one. */
        const val IDLE = "336 hours"
        const val ABSOLUTE = "2160 hours"
        const val ABSOLUTE_SECONDS = 90 * 24 * 60 * 60
    }

    /**
     * A rough device name for the sign-in list, such as "Firefox on Windows". Only names from these two short lists are
     * ever stored; the browser's own string and the address are not (ADR-0008 addendum 47).
     */
    internal object Device {
        private val browsers = listOf("Edg/" to "Edge", "OPR/" to "Opera", "SamsungBrowser/" to "Samsung Internet",
            "Firefox/" to "Firefox", "FxiOS/" to "Firefox", "CriOS/" to "Chrome", "Chrome/" to "Chrome", "Safari/" to "Safari")
        private val systems = listOf("Android" to "Android", "iPhone" to "iPhone", "iPad" to "iPad",
            "Windows" to "Windows", "CrOS" to "ChromeOS", "Mac OS X" to "Mac", "Macintosh" to "Mac", "Linux" to "Linux")

        fun label(userAgent: String?): String? {
            if (userAgent == null) return null
            val browser = browsers.firstOrNull { userAgent.contains(it.first) }?.second
            val system = systems.firstOrNull { userAgent.contains(it.first) }?.second
            return when {
                browser != null && system != null -> "$browser on $system"
                else -> browser ?: system
            }
        }
    }

    private fun newSecrets(): IssuedSession = IssuedSession(secret(), secret())

    private fun secret(): String = ByteArray(32).also(random::nextBytes).let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }

    private fun validSecret(value: String?): Boolean =
        value != null && value.length == 43 && value.all {
            it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_'
        }

    private fun digest(raw: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(StandardCharsets.US_ASCII))
            .joinToString("") { "%02x".format(it) }
}
