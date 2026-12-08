package org.openclub.api.club

import io.ktor.http.ContentType

/** Largest accepted logo, as in V53. */
internal const val MAX_LOGO_BYTES = 200 * 1024

internal val HEX_COLOUR = Regex("^#[0-9a-f]{6}$")

/** The club's heading styles and button shapes (OpenAPI 1.50.0); "standard" is today's look. */
internal val HEADING_STYLES = setOf("standard", "slab")
internal val BUTTON_SHAPES = setOf("standard", "pill")

internal val ADULT_AGE_RANGE = 13..25

/** A parsed look request; a null style or an accent not [accentGiven] means "leave the stored value". */
internal class ClubLook(
    val colour: String?, val accentGiven: Boolean, val accent: String?, val headingStyle: String?, val buttonShape: String?,
)

/** WCAG contrast ratio of white text on [hex] (#rrggbb): buttons in the club colour carry white text. */
internal fun contrastWithWhite(hex: String): Double {
    fun channel(index: Int): Double {
        val value = hex.substring(index, index + 2).toInt(16) / 255.0
        return if (value <= 0.03928) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
    }
    val luminance = 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5)
    return 1.05 / (luminance + 0.05)
}

/** A club colour is lowercase #rrggbb with white text on it readable (at least 4.5:1). */
internal fun acceptableColour(hex: String): Boolean = HEX_COLOUR.matches(hex) && contrastWithWhite(hex) >= 4.5

/** The image type of a logo upload: the declared PNG or JPEG only when its first bytes say the same; null otherwise. */
internal fun logoType(declared: String?, bytes: ByteArray): String? {
    val type = runCatching { ContentType.parse(declared ?: return null).withoutParameters().toString() }.getOrNull()
    val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    return when {
        type == "image/png" && bytes.size > png.size && bytes.copyOf(png.size).contentEquals(png) -> type
        type == "image/jpeg" && bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte() -> type
        else -> null
    }
}
