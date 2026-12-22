package org.openclub.api.fees

import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.optionalText
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput

/**
 * Swiss QR bills for fees. `GET`/`PUT /api/v1/club/payment-details` for holders of `MANAGE_FEES`: session (401), for
 * the change exact Origin and CSRF (403), the capability (403), then the input (400).
 * `GET /api/v1/me/fees/{periodId}/{memberId}/qr-bill` returns the A4 PDF of an open fee: session (401), an active
 * verified member whose own fee or current minor's it is (403), the input (400), no fee in that period (404), paid or
 * nothing to pay (409 `not_open`), no payment details (409 `no_payment_details`). Never cacheable.
 */
internal fun Application.installQrBillHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/club/payment-details") {
            call.readSession(sessions, cookies) { call.paymentDetails(it, database) }
        }
        put("/api/v1/club/payment-details") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_FEES) { call.replacePaymentDetails(it, database) }
        }
        get("/api/v1/me/fees/{periodId}/{memberId}/qr-bill") {
            call.readSession(sessions, cookies) { call.qrBill(it, database) }
        }
    }
}

private suspend fun ApplicationCall.paymentDetails(actor: ActiveSession, database: DatabaseRuntime) {
    when (val result = database.onDatabaseThread { QrBills(it).details(actor.accountId) }) {
        is QrBills.Reading.Found -> respondJson(result.details.toJson())
        QrBills.Reading.None -> refuse(HttpStatusCode.NotFound, "not_found")
        QrBills.Reading.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private fun QrBills.Details.toJson() = buildJsonObject {
    put("iban", iban)
    put("qrIban", SwissPayments.isQrIban(iban))
    put("holderName", holderName)
    put("street", street)
    put("buildingNumber", buildingNumber)
    put("postalCode", postalCode)
    put("town", town)
    put("country", country)
}

private suspend fun ApplicationCall.replacePaymentDetails(actor: ActiveSession, database: DatabaseRuntime) {
    val details = validInput { paymentDetailsInput() } ?: return
    if (database.onDatabaseThread { QrBills(it).replace(actor.accountId, details) }) {
        respondText("", status = HttpStatusCode.NoContent)
    } else {
        refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

/** The account and its holder's structured address; the field rules are [QrBills.validate]'s. */
private suspend fun ApplicationCall.paymentDetailsInput(): QrBills.Details {
    val body = receiveJsonObject(setOf("iban", "holderName", "postalCode", "town", "country"), setOf("street", "buildingNumber"))
    return requireNotNull(QrBills.validate(body.requiredString("iban"), body.requiredString("holderName"),
        body.optionalText("street"), body.optionalText("buildingNumber"), body.requiredString("postalCode"),
        body.requiredString("town"), body.requiredString("country")))
}

private suspend fun ApplicationCall.qrBill(actor: ActiveSession, database: DatabaseRuntime) {
    if (!database.onDatabaseThread { MembershipFees(it).isActiveMember(actor.accountId) }) {
        return refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    val (period, member, language) = validInput { Triple(uuidParameter("periodId"), uuidParameter("memberId"), billLanguage()) } ?: return
    when (val outcome = database.onDatabaseThread { QrBills(it).bill(actor.accountId, period, member) }) {
        is QrBills.Outcome.Ready -> respondPdf(outcome.bill, language)
        QrBills.Outcome.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
        QrBills.Outcome.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        QrBills.Outcome.NotOpen -> refuse(HttpStatusCode.Conflict, "not_open")
        QrBills.Outcome.NoPaymentDetails -> refuse(HttpStatusCode.Conflict, "no_payment_details")
    }
}

/** `lang`, given at most once (default English), and no other parameter. */
private fun ApplicationCall.billLanguage(): String {
    val query = request.queryParameters
    require(query.names().all { it == "lang" } && query.getAll("lang").orEmpty().size <= 1) { "lang" }
    return (query["lang"] ?: "en").also { require(it in QrBillPdf.languages) { "lang" } }
}

private suspend fun ApplicationCall.respondPdf(bill: QrBills.Payable, language: String) {
    val pdf = QrBillPdf.render(bill, language)
    response.header(HttpHeaders.ContentDisposition, ContentDisposition.Attachment
        .withParameter(ContentDisposition.Parameters.FileName, "qr-bill-${bill.dueDate}.pdf").toString())
    response.header("X-Content-Type-Options", "nosniff")
    respondBytes(pdf, ContentType.Application.Pdf)
}
