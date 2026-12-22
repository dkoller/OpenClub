package org.openclub.api.teams

import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Duration
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.UUID

/** `from` (default now) and `to` (default 8 weeks later), RFC 3339 with offset; `to` after `from`, at most 366 days. */
internal fun ApplicationCall.range(): Pair<OffsetDateTime, OffsetDateTime> {
    requireOnlyFromAndTo()
    val from = request.queryParameters["from"]?.let(OffsetDateTime::parse) ?: OffsetDateTime.now()
    val to = request.queryParameters["to"]?.let(OffsetDateTime::parse) ?: from.plusDays(56)
    require(to.isAfter(from) && Duration.between(from, to) <= Duration.ofDays(366))
    return from to to
}

/**
 * `from` and `to` as ISO dates in the club's time zone (since 1.47.2), both optional: `to` defaults to [today] (the club's
 * date), `from` to 12 months before `to`.
 */
internal fun ApplicationCall.dateRange(today: LocalDate): Pair<LocalDate, LocalDate> {
    requireOnlyFromAndTo()
    val to = request.queryParameters["to"]?.let(::strictDate) ?: today
    return checkedDates(request.queryParameters["from"]?.let(::strictDate) ?: to.minusMonths(12), to)
}

private fun ApplicationCall.requireOnlyFromAndTo() {
    val query = request.queryParameters
    require(query.names().all { it == "from" || it == "to" } && query.names().all { query.getAll(it)?.size == 1 })
}

/** [from] is not after [to], the range spans at most 366 days, and both lie between 2000 and 2099. */
internal fun checkedDates(from: LocalDate, to: LocalDate): Pair<LocalDate, LocalDate> {
    require(!from.isAfter(to) && ChronoUnit.DAYS.between(from, to) <= 366)
    require(from.year in 2000..2099 && to.year in 2000..2099)
    return from to to
}

internal fun strictDate(value: String): LocalDate =
    LocalDate.parse(value, DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT))

/** Trimmed text: blank optional text is absent; titles 1–200, places 1–200, notes 1–2000 characters, no control characters. */
internal fun text(value: String?, max: Int, multiline: Boolean = false): String? = value?.trim()?.takeIf(String::isNotEmpty)?.also {
    require(it.length <= max && it.none { char -> Character.isISOControl(char) && !(multiline && (char == '\n' || char == '\t')) })
}

/** A JSON array of distinct member IDs, at most [max]. */
internal fun JsonObject.uuidSet(name: String, max: Int): Set<UUID> {
    val array = requireNotNull(this[name] as? JsonArray) { name }
    require(array.size <= max)
    val ids = array.map {
        val value = it as? JsonPrimitive
        require(value != null && value.isString)
        UUID.fromString(value.content)
    }
    require(ids.toSet().size == ids.size)
    return ids.toSet()
}
