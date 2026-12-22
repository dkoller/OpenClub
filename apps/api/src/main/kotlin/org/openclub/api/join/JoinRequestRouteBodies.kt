package org.openclub.api.join

import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.openclub.api.members.optionalText
import org.openclub.api.receiveJsonObject
import org.openclub.api.requiredBoolean
import org.openclub.api.requiredString
import org.openclub.api.rfc3339
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.UUID

private val STRICT_DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT)

/** [application] is null when the honeypot field was filled: the request is then answered like a good one and dropped. */
internal class JoinInput(val application: JoinRequests.Application?)

internal suspend fun ApplicationCall.joinInput(today: LocalDate): JoinInput {
    val body = receiveJsonObject(
        setOf("kind", "firstName", "lastName", "dateOfBirth", "email", "phone", "acceptedPrivacyNotice", "website"),
        setOf("parentFirstName", "parentLastName", "teamId", "message", "parentDateOfBirth"))
    require(body.requiredBoolean("acceptedPrivacyNotice"))
    if (body.requiredString("website").isNotEmpty()) return JoinInput(null)
    // validate answers null for a request that breaks the rules; it must not pass for a filled honeypot.
    return JoinInput(requireNotNull(JoinRequests.validate(JoinRequests.Application(
        JoinRequests.Kind.valueOf(body.requiredString("kind")), body.requiredString("firstName"), body.requiredString("lastName"),
        LocalDate.parse(body.requiredString("dateOfBirth"), STRICT_DATE), body.requiredString("email"), body.requiredString("phone"),
        body.filledText("parentFirstName"), body.filledText("parentLastName"),
        body.filledText("teamId")?.let(UUID::fromString), body.filledText("message"),
        body.filledText("parentDateOfBirth")?.let { LocalDate.parse(it, STRICT_DATE) }), today)) { "request" })
}

/** A field that is a JSON string or null (a blank string counts as null). */
private fun JsonObject.filledText(key: String): String? = optionalText(key)?.trim()?.ifEmpty { null }

internal fun JoinRequests.Request.toJson() = buildJsonObject {
    put("id", id.toString())
    put("createdAt", createdAt.rfc3339())
    put("kind", application.kind.name)
    put("firstName", application.firstName); put("lastName", application.lastName)
    put("dateOfBirth", application.dateOfBirth.toString())
    put("email", application.email); put("phone", application.phone)
    put("parentFirstName", application.parentFirstName)
    put("parentLastName", application.parentLastName)
    put("parentDateOfBirth", application.parentDateOfBirth?.toString())
    put("teamName", teamName)
    put("message", application.message)
    // 1.47.0: who would become the guardian, shown before Accept.
    put("parent", parent?.toJson() ?: JsonNull)
}

private fun JoinRequests.ParentPreview.toJson() = buildJsonObject {
    put("status", status.name)
    put("member", member?.toJson() ?: JsonNull)
}

private fun JoinRequests.ParentMember.toJson() = buildJsonObject {
    put("id", id.toString())
    put("firstName", firstName); put("lastName", lastName)
    put("email", email)
    put("signsIn", signsIn)
}
