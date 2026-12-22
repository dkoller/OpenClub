package org.openclub.api.auth

import com.nimbusds.jose.jwk.JWKSet
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.openclub.api.isOutage
import org.openclub.api.support.openTestDatabase
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.URI
import java.time.Duration

/** The API starts and serves signed-in people while the identity provider is down; wrong metadata still stops it. */
class OidcProviderTest {
    private val issuer = "http://localhost:9/realms/test"
    private val found = OidcProviderDiscovery.Provider(URI("$issuer/token"), JWKSet())
    private var now = 0L
    private var attempts = 0
    private var answer: () -> OidcProviderDiscovery.Provider = { throw ConnectException("refused") }
    private val provider = OidcProvider({ now }) { attempts++; answer() }

    @Test
    fun anUnavailableProviderIsTriedAgainAfterAPauseAndThenKept() {
        assertFalse(provider.availableAtStart())
        assertThrows(IllegalStateException::class.java) { provider.get() }
        assertEquals(1, attempts, "no second attempt during the pause")
        now += Duration.ofSeconds(5).toNanos() - 1
        assertThrows(IllegalStateException::class.java) { provider.get() }
        assertEquals(1, attempts, "still pausing")
        now += 1
        answer = { found }
        assertSame(found, provider.get())
        answer = { error("never asked again") }
        assertSame(found, provider.get())
        assertEquals(2, attempts)
    }

    @Test
    fun wrongMetadataStopsTheStart() {
        answer = { throw IllegalArgumentException("OIDC issuer mismatch") }
        assertThrows(IllegalArgumentException::class.java) { provider.availableAtStart() }
    }

    @Test
    fun aProxyWithoutItsProviderIsAnOutageAndAnyOtherAnswerIsNot() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var status = 502
        server.createContext("/") { exchange -> exchange.sendResponseHeaders(status, -1); exchange.close() }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}/realms/test"
            val discovery = OidcProviderDiscovery(settings(base))
            assertTrue(isOutage(assertThrows(IOException::class.java) { discovery.load() }))
            for (wrong in listOf(302, 401, 404)) {
                status = wrong
                assertFalse(isOutage(assertThrows(IllegalArgumentException::class.java) { discovery.load() }), "$wrong")
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun signingInWaitsForTheProviderAndLeavesNoTransactionBehind() = runBlocking {
        openTestDatabase().use { database ->
            suspend fun transactions() = database.onDatabaseThread { (it.fetchValue("SELECT count(*) FROM oidc_login_transactions") as Number).toInt() }
            val login = PostgresBrowserLogin(database, config(), provider)
            val before = transactions()
            assertThrows(ConnectException::class.java) { runBlocking { login.begin() } }
            assertEquals(before, transactions())
            now += Duration.ofSeconds(5).toNanos()
            answer = { found }
            assertNotNull(login.begin())
            assertEquals(before + 1, transactions())
        }
    }

    private fun settings(base: String) = OidcSettings(URI(base), URI("$base/protocol/openid-connect/auth"), "openclub-web",
        URI("http://localhost:5173/api/v1/auth/callback"))

    private fun config(): OidcRuntimeConfig = requireNotNull(OidcRuntimeConfig.fromEnvironment(mapOf(
        "OPENCLUB_AUTH_MODE" to "development", "OPENCLUB_OIDC_ISSUER" to issuer,
        "OPENCLUB_OIDC_AUTHORIZATION_ENDPOINT" to "$issuer/protocol/openid-connect/auth",
        "OPENCLUB_OIDC_REDIRECT_URI" to "http://localhost:5173/api/v1/auth/callback", "OPENCLUB_PUBLIC_ORIGIN" to "http://localhost:5173",
        "OPENCLUB_OIDC_CLIENT_ID" to "openclub-web", "OPENCLUB_OIDC_CLIENT_SECRET" to "s".repeat(32))))
}
