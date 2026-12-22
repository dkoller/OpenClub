package org.openclub.api.members

import org.jooq.DSLContext
import org.openclub.api.database.clubToday
import org.openclub.api.database.executeNamed
import org.openclub.api.database.fetchOneNamed
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.time.LocalDate
import java.util.UUID

/**
 * Member field updates: session-derived actor, explicit EDIT_MEMBERS grant and
 * current verified identity are checked inside the modifying SQL statement.
 * The full replacement [update] backs `PUT /api/v1/members/{id}` (OpenAPI 1.4.0, owner-approved 2026-11-19). Since
 * OpenAPI 1.8.0 it applies only when the row still has the version the editor read (`If-Match`), so a change made in
 * between, such as a guardian's contact update, is never silently overwritten.
 */
internal class MemberDetailsUpdate(private val database: DSLContext) {
    data class Input(
        val firstName: String,
        val lastName: String,
        val dateOfBirth: LocalDate,
        val email: String? = null,
        val phone: String? = null,
        val gender: String? = null,
        val isPlayer: Boolean = false,
    )

    /**
     * Change only directory-visible names; leave DOB, contacts, gender,
     * identity, role and grants untouched; synthetic name-only HTTP is guarded.
     */
    fun updateNames(actorAccountId: UUID, memberId: UUID, firstName: String, lastName: String): Boolean {
        val first = MemberFieldValidation.name(firstName)
        val last = MemberFieldValidation.name(lastName)
        return database.executeNamed(
            """WITH updated AS (
                 UPDATE members SET first_name = :firstName, last_name = :lastName
                 WHERE id = :member AND archived_at IS NULL AND ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS, actor = ":actor")}
                 RETURNING id)
               INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
               SELECT 'MEMBER_UPDATED', :actor, id FROM updated""",
            "firstName" to first, "lastName" to last, "member" to memberId, "actor" to actorAccountId,
        ) == 1
    }

    enum class Rename { UPDATED, NOT_FOUND, DENIED }

    /** [updateNames] for an editor: [Rename.DENIED] without EDIT_MEMBERS, [Rename.NOT_FOUND] for an unknown or archived member. */
    fun rename(actorAccountId: UUID, memberId: UUID, firstName: String, lastName: String): Rename = when {
        !ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.EDIT_MEMBERS) -> Rename.DENIED
        updateNames(actorAccountId, memberId, firstName, lastName) -> Rename.UPDATED
        else -> Rename.NOT_FOUND
    }

    /** [update] for an editor: [Replaced.Denied] without EDIT_MEMBERS, checked before anything is read or written. */
    fun replace(actorAccountId: UUID, memberId: UUID, input: Input, expectedVersion: Long): Replaced =
        if (!ClubCapabilityAccess(database).has(actorAccountId, ClubCapabilityAccess.Capability.EDIT_MEMBERS)) Replaced.Denied
        else update(actorAccountId, memberId, input, expectedVersion)

    sealed interface Replaced {
        data class Updated(val version: Long) : Replaced
        data object Denied : Replaced
        data object NotFound : Replaced
        data object Changed : Replaced
    }

    fun update(actorAccountId: UUID, memberId: UUID, input: Input, expectedVersion: Long): Replaced {
        val first = MemberFieldValidation.name(input.firstName)
        val last = MemberFieldValidation.name(input.lastName)
        val birthDate = MemberFieldValidation.birthDate(input.dateOfBirth, database.clubToday())
        val email = MemberFieldValidation.email(input.email)
        val phone = MemberFieldValidation.phone(input.phone)
        val gender = MemberFieldValidation.gender(input.gender)

        val version = database.fetchOneNamed(
            """WITH updated AS (
                 UPDATE members SET first_name = :firstName, last_name = :lastName, date_of_birth = :birthDate,
                    email = :email, phone = :phone, gender = :gender, is_player = :isPlayer
                 WHERE id = :member AND archived_at IS NULL AND row_version = :version
                   AND ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS, actor = ":actor")}
                 RETURNING id, row_version),
               audited AS (
                 INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
                 SELECT 'MEMBER_UPDATED', :actor, id FROM updated)
               SELECT row_version FROM updated""",
            "firstName" to first, "lastName" to last, "birthDate" to birthDate, "email" to email, "phone" to phone,
            "gender" to gender, "isPlayer" to input.isPlayer, "member" to memberId, "version" to expectedVersion,
            "actor" to actorAccountId,
        )?.get(0, Long::class.java)
        if (version != null) return Replaced.Updated(version)
        // Nothing changed: the actor lost the grant, the member is unknown or archived, or it changed since it was read.
        if (!ClubCapabilityAccess(database).has(actorAccountId, Capability.EDIT_MEMBERS)) return Replaced.Denied
        val active = database.fetchOne("SELECT 1 FROM members WHERE id = ? AND archived_at IS NULL", memberId) != null
        return if (active) Replaced.Changed else Replaced.NotFound
    }

    /**
     * Sets or clears an active member's J+S person number (OpenAPI 1.27.0, ADR-0008 addendum 31), audited as
     * JS_NUMBER_CHANGED in the same statement. Same version rule as [update].
     */
    fun setJsNumber(actorAccountId: UUID, memberId: UUID, number: String?, expectedVersion: Long): Replaced {
        val version = database.fetchOneNamed(
            """WITH updated AS (
                 UPDATE members SET js_person_number = :number
                 WHERE id = :member AND archived_at IS NULL AND row_version = :version
                   AND ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS, actor = ":actor")}
                 RETURNING id, row_version),
               audited AS (
                 INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
                 SELECT 'JS_NUMBER_CHANGED', :actor, id FROM updated)
               SELECT row_version FROM updated""",
            "number" to number, "member" to memberId, "version" to expectedVersion, "actor" to actorAccountId,
        )?.get(0, Long::class.java)
        if (version != null) return Replaced.Updated(version)
        if (!ClubCapabilityAccess(database).has(actorAccountId, Capability.EDIT_MEMBERS)) return Replaced.Denied
        val active = database.fetchOne("SELECT 1 FROM members WHERE id = ? AND archived_at IS NULL", memberId) != null
        return if (active) Replaced.Changed else Replaced.NotFound
    }

    /**
     * Shows or hides an active member's name on the public member list (OpenAPI 1.15.0, controller decision C5: the
     * club honours a member's objection, including for minors who cannot sign in). Same version rule as [update].
     */
    fun setListing(actorAccountId: UUID, memberId: UUID, listed: Boolean, expectedVersion: Long): Replaced {
        val version = database.fetchOneNamed(
            """WITH updated AS (
                 UPDATE members SET listed_publicly = :listed
                 WHERE id = :member AND archived_at IS NULL AND row_version = :version
                   AND ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS, actor = ":actor")}
                 RETURNING id, row_version),
               audited AS (
                 INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
                 SELECT 'PUBLIC_LISTING_CHANGED', :actor, id FROM updated)
               SELECT row_version FROM updated""",
            "listed" to listed, "member" to memberId, "version" to expectedVersion, "actor" to actorAccountId,
        )?.get(0, Long::class.java)
        if (version != null) return Replaced.Updated(version)
        if (!ClubCapabilityAccess(database).has(actorAccountId, Capability.EDIT_MEMBERS)) return Replaced.Denied
        val active = database.fetchOne("SELECT 1 FROM members WHERE id = ? AND archived_at IS NULL", memberId) != null
        return if (active) Replaced.Changed else Replaced.NotFound
    }
}
