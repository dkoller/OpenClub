package org.openclub.api.fees

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.patch
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.auth.ActiveSession
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.auth.BrowserSessionOperations
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.guarded
import org.openclub.api.members.ClubCapabilityAccess
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.readSession
import org.openclub.api.receiveJsonObject
import org.openclub.api.refuse
import org.openclub.api.requiredString
import org.openclub.api.respondJson
import org.openclub.api.uuidParameter
import org.openclub.api.validInput

/**
 * Membership fees (OpenAPI 1.12.0, ADR-0008 addendum 15). Treasurer routes need the club-wide `MANAGE_FEES`
 * capability: session (401), for changes exact Origin and CSRF (403), the capability (403), then the input (400),
 * then the period or member (404) and conflicts (409). `GET /api/v1/me/fees` shows an active member their own fees and
 * their current minors'. Every response is `no-store`.
 */
internal fun Application.installFeeHttpRoutes(
    sessions: BrowserSessionOperations,
    cookies: AuthCookiePolicy,
    origin: String,
    database: DatabaseRuntime,
) {
    routing {
        get("/api/v1/fee-periods") {
            call.readSession(sessions, cookies) { actor ->
                val periods = database.onDatabaseThread { MembershipFees(it).periods(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject { put("items", JsonArray(periods.map { it.toJson() })) })
            }
        }
        post("/api/v1/fee-periods") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_FEES) { call.createPeriod(it, database) }
        }
        patch("/api/v1/fee-periods/{periodId}") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_FEES) { actor ->
                val input = call.validInput { call.periodChangeInput() } ?: return@guarded
                call.answer(database.onDatabaseThread { MembershipFees(it).rename(actor.accountId, input.period, input.name, input.dueDate) })
            }
        }
        delete("/api/v1/fee-periods/{periodId}") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_FEES) { actor ->
                val (period, confirmation) = call.validInput {
                    call.uuidParameter("periodId") to call.receiveJsonObject(setOf("name")).requiredString("name")
                } ?: return@guarded
                call.answer(database.onDatabaseThread { MembershipFees(it).delete(actor.accountId, period, confirmation) })
            }
        }
        get("/api/v1/fee-periods/{periodId}/fees") {
            call.readSession(sessions, cookies) { call.periodFees(it, database) }
        }
        // 1.46.0 (decision 97): the browser reads the bank file and sends only the references it matched.
        post("/api/v1/fee-periods/{periodId}/payments") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_FEES) { call.markPaid(it, database) }
        }
        put("/api/v1/fee-periods/{periodId}/fees/{memberId}") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_FEES) { actor ->
                val input = call.validInput { call.feeInput() } ?: return@guarded
                call.answer(database.onDatabaseThread { MembershipFees(it).set(actor.accountId, input.period, input.member, input.amountCents, input.paidOn) })
            }
        }
        delete("/api/v1/fee-periods/{periodId}/fees/{memberId}") {
            call.guarded(sessions, cookies, origin, database, Capability.MANAGE_FEES) { actor ->
                val (period, member) = call.validInput { call.uuidParameter("periodId") to call.uuidParameter("memberId") } ?: return@guarded
                call.answer(database.onDatabaseThread { MembershipFees(it).remove(actor.accountId, period, member) })
            }
        }
        get("/api/v1/me/fees") {
            call.readSession(sessions, cookies) { actor ->
                val fees = database.onDatabaseThread { MembershipFees(it).mine(actor.accountId) }
                    ?: return@readSession call.refuse(HttpStatusCode.Forbidden, "forbidden")
                call.respondJson(buildJsonObject { put("items", JsonArray(fees.map { it.toJson() })) })
            }
        }
    }
}

private suspend fun ApplicationCall.createPeriod(actor: ActiveSession, database: DatabaseRuntime) {
    val input = validInput { newPeriodInput() } ?: return
    when (val result = database.onDatabaseThread { MembershipFees(it).create(actor.accountId, input.name, input.dueDate, input.amounts) }) {
        is MembershipFees.Created.Done -> respondJson(buildJsonObject { put("id", result.id.toString()) }, HttpStatusCode.Created)
        MembershipFees.Created.Conflict -> refuse(HttpStatusCode.Conflict, "conflict")
        MembershipFees.Created.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.periodFees(actor: ActiveSession, database: DatabaseRuntime) {
    if (!database.onDatabaseThread { ClubCapabilityAccess(it).has(actor.accountId, Capability.MANAGE_FEES) }) {
        return refuse(HttpStatusCode.Forbidden, "forbidden")
    }
    val (period, filter) = validInput { uuidParameter("periodId") to feeFilter() } ?: return
    when (val result = database.onDatabaseThread { MembershipFees(it).fees(actor.accountId, period, filter) }) {
        is MembershipFees.Listing.Found -> respondJson(buildJsonObject { put("items", JsonArray(result.fees.map { it.toJson() })) })
        MembershipFees.Listing.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        MembershipFees.Listing.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.markPaid(actor: ActiveSession, database: DatabaseRuntime) {
    val (period, payments) = validInput { uuidParameter("periodId") to paymentsInput() } ?: return
    when (val result = database.onDatabaseThread { MembershipFees(it).markPaid(actor.accountId, period, payments) }) {
        is MembershipFees.Payments.Done -> respondJson(buildJsonObject {
            put("marked", result.marked); put("alreadyPaid", result.alreadyPaid); put("unknown", result.unknown)
        })
        MembershipFees.Payments.NotFound -> refuse(HttpStatusCode.NotFound, "not_found")
        MembershipFees.Payments.Denied -> refuse(HttpStatusCode.Forbidden, "forbidden")
    }
}

private suspend fun ApplicationCall.answer(change: MembershipFees.Change) = when (change) {
    MembershipFees.Change.DONE -> respondText("", status = HttpStatusCode.NoContent)
    MembershipFees.Change.NOT_FOUND -> refuse(HttpStatusCode.NotFound, "not_found")
    MembershipFees.Change.CONFLICT -> refuse(HttpStatusCode.Conflict, "conflict")
    MembershipFees.Change.DENIED -> refuse(HttpStatusCode.Forbidden, "forbidden")
}

private fun MembershipFees.Period.toJson() = buildJsonObject {
    put("id", id.toString()); put("name", name)
    put("dueDate", dueDate.toString()); put("amountCents", amountCents)
    put("members", members); put("paid", paid)
    put("totalCents", totalCents); put("paidCents", paidCents)
    put("childAmountCents", childAmountCents)
    put("playerAmountCents", playerAmountCents)
}

private fun MembershipFees.Fee.toJson() = buildJsonObject {
    put("memberId", memberId.toString()); put("firstName", firstName)
    put("lastName", lastName); put("archived", archived)
    put("amountCents", amountCents)
    put("paidOn", paidOn?.toString())
    put("reference", reference?.let(SwissPayments::display))
}

private fun MembershipFees.MyFee.toJson() = buildJsonObject {
    put("periodId", periodId.toString()); put("periodName", periodName)
    put("dueDate", dueDate.toString()); put("amountCents", amountCents)
    put("paidOn", paidOn?.toString())
    put("for", buildJsonObject { put("id", forId.toString()); put("firstName", forFirstName) })
    put("qrBill", qrBill)
}
