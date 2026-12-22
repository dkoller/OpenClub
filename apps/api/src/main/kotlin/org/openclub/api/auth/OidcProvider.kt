package org.openclub.api.auth

import org.openclub.api.isOutage
import org.openclub.api.logFailure
import java.time.Duration

/**
 * The identity provider, discovered once and then kept as the ready [OidcAuthorizationCodeExchange]: it is built the
 * moment its keys are loaded, so their five-minute lifetime ([OidcSigningKeys]) counts from there and not from the
 * first sign-in. When the provider does not answer at startup, the API starts anyway: people who are signed in keep
 * working, and signing in answers 503 until a later attempt succeeds. Metadata that is wrong (another issuer, a
 * foreign endpoint, no usable key) still stops the start, because waiting does not fix a wrong configuration; found
 * wrong only later, it keeps signing in at 503.
 *
 * Until it is [ready], [get] does blocking network I/O: call it on the bounded token-exchange dispatcher.
 */
internal class OidcProvider(
    private val nanoTime: () -> Long = System::nanoTime,
    private val discover: () -> OidcAuthorizationCodeExchange,
) {
    @Volatile private var found: OidcAuthorizationCodeExchange? = null
    private var lastFailure: Throwable? = null
    private var failedAt = 0L
    private val pause = Duration.ofSeconds(5).toNanos()

    val ready: Boolean get() = found != null

    /** One attempt at a time, and after a failure none for five seconds, so waiting visitors do not flood the provider. */
    fun get(): OidcAuthorizationCodeExchange = found ?: attempt()

    @Synchronized
    private fun attempt(): OidcAuthorizationCodeExchange {
        found?.let { return it }
        // The cause stays attached, so the log says whether this is an outage or wrong metadata.
        lastFailure?.let {
            if (nanoTime() - failedAt < pause) throw IllegalStateException("Identity provider discovery pausing", it)
        }
        return runCatching(discover).onSuccess { found = it }.onFailure { lastFailure = it; failedAt = nanoTime() }.getOrThrow()
    }

    /** The attempt at startup. An unavailable provider is logged; wrong metadata is thrown. */
    fun tryAtStart() {
        runCatching { get() }.onFailure {
            if (!isOutage(it)) throw it
            logFailure("Identity provider discovery at startup", it)
        }
    }

    companion object {
        fun of(config: OidcRuntimeConfig, nanoTime: () -> Long = System::nanoTime) = OidcProvider(nanoTime) {
            OidcAuthorizationCodeExchange(config.settings, OidcProviderDiscovery(config.settings).load(), config.clientSecret, nanoTime)
        }
    }
}
