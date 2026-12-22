package org.openclub.api.club

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.AdvisoryLocks
import org.openclub.api.database.AuditEvents
import org.openclub.api.database.clubToday
import org.openclub.api.database.executeNamed
import java.time.LocalDate
import java.util.UUID

/** Privileged, once-only operator action. Never expose through an HTTP route. */
internal class FirstClubBootstrap(private val database: DSLContext) {
    data class Input(
        val accountId: UUID,
        val clubName: String,
        val slug: String,
        val firstName: String,
        val lastName: String,
        val birthDate: LocalDate,
        val email: String,
        val phone: String,
    )

    fun create(input: Input): UUID {
        require(input.clubName.trim().length in 1..200) { "Invalid club name" }
        require(input.slug.length in 3..60 &&
            Regex("[a-z0-9]+(-[a-z0-9]+)*").matches(input.slug)) { "Invalid club slug" }
        require(input.firstName.trim().length in 1..200 && input.lastName.trim().length in 1..200) {
            "Invalid administrator name"
        }
        require(input.birthDate.isBefore(database.clubToday()) && input.birthDate.isAfter(LocalDate.of(1850, 1, 1))) {
            "Invalid administrator birth date"
        }
        require(input.email.trim().length in 3..320 && input.phone.trim().length in 1..40) {
            "Administrator email and phone required"
        }
        return database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            // Serialize competing bootstrap attempts, even from different processes.
            db.fetchValue(AdvisoryLocks.BOOTSTRAP)
            check(db.fetchCount(DSL.table("clubs")) == 0) {
                "Club already initialized"
            }
            check(db.fetchCount(DSL.table("members")) == 0) {
                "Existing members require operator investigation"
            }
            check(db.fetchOne(
                "SELECT 1 FROM account_identities WHERE account_id = ? LIMIT 1",
                input.accountId,
            ) != null) { "Bootstrap account must have a verified OIDC identity" }
            val clubId = UUID.randomUUID()
            db.execute(
                "INSERT INTO clubs (id, name, slug) VALUES (?, ?, ?)",
                clubId, input.clubName.trim(), input.slug,
            )
            val adminMemberId = UUID.randomUUID()
            db.executeNamed(
                """INSERT INTO members
                   (id, account_id, first_name, last_name, date_of_birth, email, phone, role)
                   VALUES (:id, :account, :firstName, :lastName, :birthDate, :email, :phone, 'ADMIN')""",
                "id" to adminMemberId, "account" to input.accountId, "firstName" to input.firstName.trim(),
                "lastName" to input.lastName.trim(), "birthDate" to input.birthDate, "email" to input.email.trim(),
                "phone" to input.phone.trim(),
            )
            // Explicit initial grants, only for the verified first administrator.
            db.executeNamed(
                """INSERT INTO club_capability_grants (member_id, capability)
                   VALUES (:admin, 'MANAGE_PERMISSIONS'), (:admin, 'VIEW_MEMBER_DIRECTORY'), (:admin, 'EDIT_MEMBERS'),
                          (:admin, 'VIEW_TEAMS'), (:admin, 'MANAGE_TEAMS'), (:admin, 'MANAGE_FEES'),
                          (:admin, 'POST_ANNOUNCEMENTS'), (:admin, 'MANAGE_VENUES')""",
                "admin" to adminMemberId,
            )
            // Operator command: no browser-session actor. The target is the first administrator.
            AuditEvents.record(db, AuditEvents.Type.CLUB_BOOTSTRAPPED, null, adminMemberId)
            clubId
        }
    }
}
