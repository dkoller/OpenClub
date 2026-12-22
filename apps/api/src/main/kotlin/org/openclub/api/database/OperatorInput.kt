package org.openclub.api.database

import java.util.UUID

/**
 * Operator-supplied IDs must be in canonical 8-4-4-4-12 form: `UUID.fromString` also
 * accepts shortened spellings such as `1-1-1-1-1`, which would silently expand a typo.
 */
internal fun canonicalUuid(value: String, key: String): UUID {
    val trimmed = value.trim()
    val parsed = runCatching { UUID.fromString(trimmed) }.getOrNull()
    require(parsed != null && parsed.toString() == trimmed.lowercase()) { "$key must be a canonical UUID" }
    return parsed
}
