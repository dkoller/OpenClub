package org.openclub.api.members

import org.jooq.DSLContext
import org.openclub.api.database.clubToday
import org.openclub.api.database.executeNamed
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.time.LocalDate
import java.util.UUID

/**
 * Accountless member creation from a verified browser-session account.
 * The PostgreSQL write checks the live grant and identity in one statement.
 */
internal class MemberCreation(private val database: DSLContext) {
    data class Input(
        val firstName: String,
        val lastName: String,
        val dateOfBirth: LocalDate,
        val email: String? = null,
        val phone: String? = null,
        val gender: String? = null,
        val isPlayer: Boolean = false,
    )

    fun create(actorAccountId: UUID, input: Input): UUID? {
        val firstName = MemberFieldValidation.name(input.firstName)
        val lastName = MemberFieldValidation.name(input.lastName)
        val birthDate = MemberFieldValidation.birthDate(input.dateOfBirth, database.clubToday())
        val email = MemberFieldValidation.email(input.email)
        val phone = MemberFieldValidation.phone(input.phone)
        val gender = MemberFieldValidation.gender(input.gender)

        val newId = UUID.randomUUID()
        // One statement: the audit event exists exactly when the member was inserted.
        val created = database.executeNamed(
            """WITH inserted AS (
                 INSERT INTO members
                 (id, first_name, last_name, date_of_birth, email, phone, gender, is_player)
                 SELECT :id, :firstName, :lastName, :birthDate, :email, :phone, :gender, :isPlayer
                 WHERE ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS, actor = ":actor")}
                 RETURNING id)
               INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
               SELECT 'MEMBER_CREATED', :actor, id FROM inserted""",
            "id" to newId, "firstName" to firstName, "lastName" to lastName, "birthDate" to birthDate, "email" to email,
            "phone" to phone, "gender" to gender, "isPlayer" to input.isPlayer, "actor" to actorAccountId,
        )
        return if (created == 1) newId else null
    }
}
