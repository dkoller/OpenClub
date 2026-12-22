package org.openclub.api.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.util.Date

/** The API starts and serves signed-in people while the identity provider is down; wrong metadata still stops it. */
class OidcProviderTest {
    private val issuer = "http://localhost:9/realms/test"
    private val found = OidcAuthorizationCodeExchange(settings(issuer), OidcProviderDiscovery.Provider(URI("$issuer/token"), JWKSet()), "s".repeat(32))
    private var now = 0L
    private var attempts = 0
    private var answer: () -> OidcAuthorizationCodeExchange = { throw ConnectException("refused") }
    private val provider = OidcProvider({ now }) { attempts++; answer() }

    @Test
    fun anUnavailableProviderIsTriedAgainAfterAPauseAndThenKept() {
        provider.tryAtStart()
        assertFalse(provider.ready)
        assertTrue(isOutage(assertThrows(IllegalStateException::class.java) { provider.get() }), "the pause names its cause")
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
        assertThrows(IllegalArgumentException::class.java) { provider.tryAtStart() }
        assertFalse(isOutage(assertThrows(IllegalStateException::class.java) { provider.get() }))
    }

    /** The keys' five minutes count from their loading, not from the first sign-in (security review 2026-12-22). */
    @Test
    fun keysLoadedLongBeforeTheFirstSignInAreRefreshedThen() {
        val key = RSAKeyGenerator(2048).keyID("key-1").generate()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}/realms/test"
        val path = "/realms/test/protocol/openid-connect"
        var keyLoads = 0
        fun answer(at: String, body: () -> String) = server.createContext(at) { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/json")
            val bytes = body().toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        answer("/realms/test/.well-known/openid-configuration") {
            """{"issuer":"$base","authorization_endpoint":"$base/protocol/openid-connect/auth","token_endpoint":"$base/protocol/openid-connect/token",
                "jwks_uri":"$base/protocol/openid-connect/certs","response_types_supported":["code"],"subject_types_supported":["public"],
                "id_token_signing_alg_values_supported":["RS256"]}"""
        }
        answer("$path/certs") { keyLoads++; JWKSet(key.toPublicJWK()).toString() }
        answer("$path/token") {
            val claims = JWTClaimsSet.Builder().issuer(base).subject("subject-123").audience("openclub-web").claim("nonce", "n".repeat(43))
                .issueTime(Date()).expirationTime(Date(System.currentTimeMillis() + 60_000)).build()
            val token = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID("key-1").build(), claims).apply { sign(RSASSASigner(key)) }
            """{"access_token":"a","token_type":"Bearer","expires_in":300,"id_token":"${token.serialize()}"}"""
        }
        server.start()
        try {
            val login = ConsumedOidcLogin(nonce = "n".repeat(43), codeVerifier = "v".repeat(43))
            val discovered = OidcProvider.of(config(base)) { now }.apply { tryAtStart() }
            assertEquals(1, keyLoads)
            now += Duration.ofMinutes(5).toNanos() - 1
            assertEquals("subject-123", discovered.get().redeem("code", login).subject)
            assertEquals(1, keyLoads, "still fresh")
            now += 1
            assertEquals("subject-123", discovered.get().redeem("code", login).subject)
            assertEquals(2, keyLoads, "five minutes after loading, although this provider was hardly used")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aProxyWithoutItsProviderIsAnOutageAndAnyOtherAnswerIsNot() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var status = 500
        server.createContext("/") { exchange -> exchange.sendResponseHeaders(status, -1); exchange.close() }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}/realms/test"
            val discovery = OidcProviderDiscovery(settings(base))
            for (down in listOf(500, 502, 503)) {
                status = down
                assertTrue(isOutage(assertThrows(IOException::class.java) { discovery.load() }), "$down")
            }
            for (wrong in listOf(302, 401, 404, 499)) {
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
            val pending = login.begin()
            assertEquals(before + 1, transactions())
            // After a restart during an outage, a callback of an earlier login: no session, and the login is used up.
            val restarted = PostgresBrowserLogin(database, config(), OidcProvider { throw ConnectException("refused") })
            val state = requireNotNull(pending.authorization.url.rawQuery.split('&').single { it.startsWith("state=") }.removePrefix("state="))
            assertThrows(ConnectException::class.java) { runBlocking { restarted.finish(state, pending.browserBinding, "code", null, null) } }
            assertEquals(null, login.finish(state, pending.browserBinding, "code", null, null))
        }
    }

    private fun settings(base: String) = OidcSettings(URI(base), URI("$base/protocol/openid-connect/auth"), "openclub-web",
        URI("http://localhost:5173/api/v1/auth/callback"))

    private fun config(base: String = issuer): OidcRuntimeConfig = requireNotNull(OidcRuntimeConfig.fromEnvironment(mapOf(
        "OPENCLUB_AUTH_MODE" to "development", "OPENCLUB_OIDC_ISSUER" to base,
        "OPENCLUB_OIDC_AUTHORIZATION_ENDPOINT" to "$base/protocol/openid-connect/auth",
        "OPENCLUB_OIDC_REDIRECT_URI" to "http://localhost:5173/api/v1/auth/callback", "OPENCLUB_PUBLIC_ORIGIN" to "http://localhost:5173",
        "OPENCLUB_OIDC_CLIENT_ID" to "openclub-web", "OPENCLUB_OIDC_CLIENT_SECRET" to "s".repeat(32))))
}
