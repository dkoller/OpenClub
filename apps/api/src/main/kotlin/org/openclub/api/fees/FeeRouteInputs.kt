package org.openclub.api.fees

import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredString
import org.openclub.api.uuidParameter
import java.time.LocalDate
import java.util.UUID

/** At most this many payments per bank file request (1.46.0). */
private const val MAX_PAYMENTS = 500

internal class NewPeriodInput(val name: String, val dueDate: LocalDate, val amounts: MembershipFees.Amounts)

internal suspend fun ApplicationCall.newPeriodInput(): NewPeriodInput {
    val body = receiveJsonObject(setOf("name", "dueDate", "amountCents"), setOf("childAmountCents", "playerAmountCents"))

    // 1.46.0: optional group amounts; null or absent means the base amount.
    fun group(key: String) = if (body[key] == null || body[key] == JsonNull) null else body.amount(key)
    return NewPeriodInput(body.name(), body.date("dueDate"),
        MembershipFees.Amounts(body.amount("amountCents"), group("childAmountCents"), group("playerAmountCents")))
}

internal class PeriodChangeInput(val period: UUID, val name: String, val dueDate: LocalDate)

internal suspend fun ApplicationCall.periodChangeInput(): PeriodChangeInput {
    val body = receiveJsonObject(setOf("name", "dueDate"))
    return PeriodChangeInput(uuidParameter("periodId"), body.name(), body.date("dueDate"))
}

internal class FeeInput(val period: UUID, val member: UUID, val amountCents: Int, val paidOn: LocalDate?)

internal suspend fun ApplicationCall.feeInput(): FeeInput {
    val body = receiveJsonObject(setOf("amountCents", "paidOn"))
    return FeeInput(uuidParameter("periodId"), uuidParameter("memberId"), body.amount("amountCents"), if (body["paidOn"] == JsonNull) null else body.date("paidOn"))
}

/** `status` (all, open, paid or excluded; default all) and no other parameter. */
internal fun ApplicationCall.feeFilter(): MembershipFees.Filter {
    val query = request.queryParameters
    require(query.names().all { it == "status" } && (query.getAll("status")?.size ?: 0) <= 1) { "query" }
    val value = query["status"] ?: "all"
    return requireNotNull(MembershipFees.Filter.entries.firstOrNull { it.name.lowercase() == value }) { "status" }
}

/** The references and payment days of a bank file. */
internal suspend fun ApplicationCall.paymentsInput(): List<Pair<String, LocalDate>> {
    val items = requireNotNull(receiveJsonObject(setOf("payments"), maxBytes = 64 * 1024)["payments"] as? JsonArray) { "payments" }
    require(items.size in 1..MAX_PAYMENTS) { "payments" }
    return items.map { item ->
        val payment = requireNotNull(item as? JsonObject) { "payment" }
        require(payment.keys == setOf("reference", "paidOn")) { "payment" }
        val reference = payment.requiredString("reference")
        require(reference.length in 1..40 && reference.all { (it.isLetterOrDigit() && it.code < 128) || it == ' ' }) { "reference" }
        reference to payment.date("paidOn")
    }
}

private fun JsonObject.name(): String = requiredString("name").trim().also {
    require(it.length in 1..200 && it.none(Character::isISOControl)) { "name" }
}

private fun JsonObject.date(key: String): LocalDate = LocalDate.parse(requiredString(key)).also {
    require(it.year in 2000..2099) { key }
}

/** Whole Swiss cents from 0 to 100,000 francs; a JSON number without fraction, never a string. */
private fun JsonObject.amount(key: String): Int {
    val value = this[key] as? JsonPrimitive ?: throw IllegalArgumentException(key)
    require(!value.isString && value != JsonNull && Regex("0|[1-9][0-9]{0,7}").matches(value.content)) { key }
    return value.content.toInt().also { require(it in 0..10_000_000) { key } }
}
