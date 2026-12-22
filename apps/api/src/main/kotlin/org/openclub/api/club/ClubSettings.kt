package org.openclub.api.club

import org.jooq.DSLContext
import org.jooq.exception.DataAccessException
import org.openclub.api.database.executeNamed
import org.openclub.api.database.rejectedTheData
import org.openclub.api.members.ActorSql
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.members.MemberAccess
import java.util.UUID

/**
 * Everything the club's own row stores: name, member policy, look and logo. Every write needs a live, identity-bound
 * ADMIN with MANAGE_PERMISSIONS, and the grant is checked in the same statement as the update, so a revoked grant or a
 * forged actor cannot slip through. Routes decide status codes; the rules and SQL live here.
 */
internal class ClubSettings(private val database: DSLContext) {
    /** The two member-policy settings, each with the column it is stored in (never taken from request data). */
    enum class Policy(val column: String) { GENDER_REQUIRED("gender_required_for_players"), ADULT_AGE("adult_age_years") }

    enum class PolicyResult { UPDATED, DENIED, CONFLICT }

    data class Profile(val id: UUID, val name: String, val slug: String, val genderRequiredForPlayers: Boolean, val adultAgeYears: Int)

    /** What visitors may see (OpenAPI 1.35.0 to 1.50.0): the name, the look and the version of the logo, nothing else. */
    data class PublicProfile(
        val name: String, val brandColor: String?, val accentColor: String?, val headingStyle: String, val buttonShape: String,
        val logoVersion: Int?,
    )

    /** The stored logo; [image] is null when the caller's copy is already the current [version]. */
    class Logo(val version: Int, val type: String, val image: ByteArray?)

    private fun adminGate(account: String = "?") =
        ActorSql.holdsClubCapability(Capability.MANAGE_PERMISSIONS, requireAdmin = true, actor = account)

    /** Live, identity-bound ADMIN with MANAGE_PERMISSIONS: the grant every write here needs, asked up front for the 403. */
    fun holdsAdminGrant(account: UUID): Boolean = database.fetchOne("SELECT 1 WHERE ${adminGate()}", account) != null

    fun rename(account: UUID, name: String): Boolean =
        database.execute("UPDATE clubs SET name = ? WHERE ${adminGate()}", name, account) == 1

    /** A stricter setting that existing members do not satisfy is refused by the V7 trigger and answers [PolicyResult.CONFLICT]. */
    fun setPolicy(account: UUID, policy: Policy, value: Any): PolicyResult = try {
        if (database.execute("UPDATE clubs SET ${policy.column} = ? WHERE ${adminGate()}", value, account) == 1) PolicyResult.UPDATED
        else PolicyResult.DENIED
    } catch (failure: DataAccessException) {
        if (failure.rejectedTheData()) PolicyResult.CONFLICT else throw failure
    }

    fun setLook(account: UUID, look: ClubLook): Boolean = database.executeNamed(
        """UPDATE clubs SET brand_color = :colour, accent_color = CASE WHEN :accentGiven THEN :accent::text ELSE accent_color END,
                  heading_style = COALESCE(:headingStyle::text, heading_style), button_shape = COALESCE(:buttonShape::text, button_shape)
           WHERE ${adminGate(":account")}""",
        "colour" to look.colour, "accentGiven" to look.accentGiven, "accent" to look.accent, "headingStyle" to look.headingStyle,
        "buttonShape" to look.buttonShape, "account" to account) == 1

    fun setLogo(account: UUID, image: ByteArray, type: String): Boolean = database.execute(
        "UPDATE clubs SET logo = ?, logo_type = ?, logo_version = logo_version + 1 WHERE ${adminGate()}",
        image, type, account) == 1

    fun removeLogo(account: UUID): Boolean = database.execute(
        """UPDATE clubs SET logo = NULL, logo_type = NULL,
               logo_version = logo_version + CASE WHEN logo IS NULL THEN 0 ELSE 1 END
           WHERE ${adminGate()}""", account) == 1

    /** The club of a signed-in member, or null when the account holds no membership. */
    fun profile(account: UUID): Profile? {
        val id = MemberAccess(database).authorizedClubId(account) ?: return null
        val row = database.fetchOne("SELECT name, slug, gender_required_for_players, adult_age_years FROM clubs WHERE id = ?", id)
            ?: return null
        return Profile(id,
            requireNotNull(row.get("name", String::class.java)),
            requireNotNull(row.get("slug", String::class.java)),
            requireNotNull(row.get("gender_required_for_players", Boolean::class.java)),
            requireNotNull(row.get("adult_age_years", Int::class.java)))
    }

    /** Null when the installation has no club yet. */
    fun publicProfile(): PublicProfile? = database.fetchOne(
        "SELECT name, brand_color, accent_color, heading_style, button_shape, CASE WHEN logo IS NULL THEN NULL ELSE logo_version END FROM clubs LIMIT 1")
        ?.let {
            PublicProfile(it.get(0, String::class.java), it.get(1, String::class.java), it.get(2, String::class.java),
                it.get(3, String::class.java), it.get(4, String::class.java), it.get(5, Int::class.javaObjectType))
        }

    /** The logo, or null when there is none. The image is read only when [knownVersion] (the caller's copy) is out of date. */
    fun logo(knownVersion: Int): Logo? = database.fetchOne(
        """SELECT CASE WHEN logo_version = ? THEN NULL ELSE logo END, logo_type, logo_version
           FROM clubs WHERE logo IS NOT NULL LIMIT 1""", knownVersion)
        ?.let { Logo(it.get(2, Int::class.java), it.get(1, String::class.java), it.get(0, ByteArray::class.java)) }
}
