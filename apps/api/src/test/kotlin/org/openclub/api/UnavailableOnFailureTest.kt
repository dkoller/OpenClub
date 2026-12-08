package org.openclub.api

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UnavailableOnFailureTest {
    @Test
    fun aFailureIsAnswered503AndCancellationIsRethrown() = testApplication {
        var cancellationEscaped = false
        application {
            routing {
                get("/ok") { call.unavailableOnFailure { call.respondText("fine") } }
                get("/boom") { call.unavailableOnFailure { throw IllegalStateException("member mara@example.invalid") } }
                get("/early") { call.unavailableOnFailure { return@get call.respondText("early") } }
                get("/cancelled") {
                    try {
                        call.unavailableOnFailure { throw CancellationException("tab closed") }
                    } catch (cancelled: CancellationException) {
                        cancellationEscaped = true
                        call.respondText("seen")
                    }
                }
            }
        }
        assertEquals("fine", client.get("/ok").bodyAsText())
        val boom = client.get("/boom")
        assertEquals(HttpStatusCode.ServiceUnavailable, boom.status)
        assertEquals("""{"code":"unavailable"}""", boom.bodyAsText(), "no exception text reaches the client")
        assertEquals("early", client.get("/early").bodyAsText(), "return@get still works inside the block")
        assertEquals("seen", client.get("/cancelled").bodyAsText())
        assertTrue(cancellationEscaped, "cancellation is not turned into a 503")
    }
}
