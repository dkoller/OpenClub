package org.openclub.api.auth

import org.openclub.api.isOutage
import org.openclub.api.logFailure
import java.time.Duration

/**
 * The identity provider's verified metadata and first keys, discovered once and then kept (the keys refresh in
 * [OidcSigningKeys]). When the provider does not answer at startup, the API starts anyway: people who are signed in
 * keep working, and signing in answers 503 until a later attempt succeeds. Metadata that is wrong (another issuer, a
 * foreign endpoint, no usable key) still stops the start, because waiting does not fix a wrong configuration.
 *
 * Blocking network I/O: call on the bounded token-exchange dispatcher.
 */
internal class OidcProvider(
    private val nanoTime: () -> Long = System::nanoTime,
    private val discover: () -> OidcProviderDiscovery.Provider,
) {
    private var found: OidcProviderDiscovery.Provider? = null
    private var failedAt: Long? = null
    private val cooldown = Duration.ofSeconds(5).toNanos()

    /** One attempt at a time, and after a failure none for five seconds, so waiting visitors do not flood the provider. */
    @Synchronized
    fun get(): OidcProviderDiscovery.Provider {
        found?.let { return it }
        val failed = failedAt
        check(failed == null || nanoTime() - failed >= cooldown) { "Identity provider discovery cooling down" }
        return runCatching(discover).onSuccess { found = it }.onFailure { failedAt = nanoTime() }.getOrThrow()
    }

    /** The attempt at startup: false when the provider is unavailable; wrong metadata is thrown. */
    fun availableAtStart(): Boolean = runCatching { get() }.onFailure {
        if (!isOutage(it)) throw it
        logFailure("Identity provider discovery at startup", it)
    }.isSuccess
}
