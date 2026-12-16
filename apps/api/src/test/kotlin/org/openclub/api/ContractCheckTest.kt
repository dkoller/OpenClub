package org.openclub.api

import io.ktor.http.ContentType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The check every API test runs on every response ([ContractCheck]) really catches a response off the contract. */
class ContractCheckTest {
    private fun failuresOf(status: Int, body: String): List<String> {
        ContractCheck.check("GET", "/api/v1/public/members", status, ContentType.Application.Json, body)
        // Taken out again, so this class's own deliberate failures never fail it through ContractCheckExtension.
        return generateSequence { ContractCheck.failures.poll() }.toList()
    }

    @Test
    fun aResponseOffTheContractIsCaught() {
        assertEquals(emptyList<String>(), failuresOf(200, """[{"displayName":"Peter S."}]"""), "a documented response passes")
        assertTrue(failuresOf(418, "[]").single().contains("status not documented"))
        assertEquals(1, failuresOf(200, """[{"displayName":"Peter S.","email":"p@example.invalid"}]""").size, "an extra field")
        assertEquals(1, failuresOf(200, """[{"displayName":7}]""").size, "a wrong type")
        assertEquals(1, failuresOf(200, """{"items":[]}""").size, "a wrong shape")
    }
}
