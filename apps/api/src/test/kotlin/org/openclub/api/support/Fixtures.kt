package org.openclub.api.support

import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.util.UUID

/**
 * Rows every test fixture needs, written once. Tests describe who exists (an account with a subject, a club); the
 * insert statements and the fictional issuer live here. Synthetic data only.
 */

private const val TEST_ISSUER = "https://issuer.example.invalid"

/** An account; with [subject] it also gets the identity a sign-in would present. */
internal fun DSLContext.insertAccount(id: UUID, subject: String? = null) {
    execute("INSERT INTO accounts (id) VALUES (?)", id)
    if (subject != null) insertIdentity(id, subject)
}

/** The identity (issuer and subject) of an existing account. */
internal fun DSLContext.insertIdentity(accountId: UUID, subject: String) {
    execute(
        "INSERT INTO account_identities (id, account_id, issuer, subject) VALUES (?, ?, ?, ?)",
        UUID.randomUUID(), accountId, TEST_ISSUER, subject,
    )
}

/** A club row; [slug] must be unique among the test classes that share the database. */
internal fun DSLContext.insertClub(id: UUID, name: String, slug: String) {
    execute("INSERT INTO clubs (id, name, slug) VALUES (?, ?, ?)", id, name, slug)
}

/** An adult and a child, as SQL date expressions for [insertMember] (the child's age is relative to the day of the run). */
internal const val ADULT_BORN = "DATE '1980-01-01'"
internal const val CHILD_BORN = "CURRENT_DATE - 3650"

/**
 * Moves a member's birth date as a birthday would: the trigger that ends guardianships on an edited birth date is off
 * for this one transaction, so the guardianship row stays. [born] is an SQL date expression; an adult needs contacts.
 */
internal fun DSLContext.setBirthDateAsBirthday(member: UUID, born: String, email: String? = null, phone: String? = null) {
    transaction { configuration ->
        val db = DSL.using(configuration)
        db.execute("ALTER TABLE members DISABLE TRIGGER members_end_guardianships")
        db.execute("UPDATE members SET date_of_birth = $born, email = ?, phone = ? WHERE id = ?", email, phone, member)
        db.execute("ALTER TABLE members ENABLE TRIGGER members_end_guardianships")
    }
}

/**
 * A member. [born] and [archivedAt] are SQL expressions (dates and `now()` are relative to the run); everything else
 * is bound. Columns that are not given keep their database default.
 */
internal fun DSLContext.insertMember(
    id: UUID,
    firstName: String,
    lastName: String,
    born: String,
    accountId: UUID? = null,
    email: String? = null,
    phone: String? = null,
    role: String? = null,
    archivedAt: String? = null,
    isPlayer: Boolean? = null,
    gender: String? = null,
) {
    val columns = mutableListOf("id" to "?", "first_name" to "?", "last_name" to "?", "date_of_birth" to born)
    val values = mutableListOf<Any>(id, firstName, lastName)
    fun bound(column: String, value: Any?) {
        if (value == null) return
        columns += column to "?"; values += value
    }
    bound("account_id", accountId); bound("email", email); bound("phone", phone); bound("role", role)
    bound("is_player", isPlayer); bound("gender", gender)
    if (archivedAt != null) columns += "archived_at" to archivedAt
    execute(
        "INSERT INTO members (${columns.joinToString { it.first }}) VALUES (${columns.joinToString { it.second }})",
        *values.toTypedArray(),
    )
}

/** Removes fixture rows by id and returns how many went; the rows that hang off them go through the database's cascades. */
internal fun DSLContext.deleteClub(id: UUID): Int =
    execute("DELETE FROM clubs WHERE id = ?", id)

internal fun DSLContext.deleteAccounts(vararg ids: UUID) = deleteAccounts(ids.toList())

internal fun DSLContext.deleteAccounts(ids: Collection<UUID>): Int =
    execute("DELETE FROM accounts WHERE id = ANY(?::uuid[])", ids.toTypedArray())

internal fun DSLContext.deleteMembers(vararg ids: UUID) = deleteMembers(ids.toList())

internal fun DSLContext.deleteMembers(ids: Collection<UUID>): Int =
    execute("DELETE FROM members WHERE id = ANY(?::uuid[])", ids.toTypedArray())

internal fun DSLContext.deleteTeams(vararg ids: UUID?): Int =
    execute("DELETE FROM teams WHERE id = ANY(?::uuid[])", ids.filterNotNull().toTypedArray())
