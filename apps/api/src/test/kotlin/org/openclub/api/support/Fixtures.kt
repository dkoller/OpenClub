package org.openclub.api.support

import org.jooq.DSLContext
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
