package org.openclub.api.members

import org.jooq.DSLContext
import java.util.UUID

/**
 * Queues the email that carries an invitation link (OpenAPI 1.45.0, decision 90), in the caller's transaction, so it is
 * queued exactly when the invitation commits. It goes to the member's stored address; MailWorker sends it only while
 * the member is active and not yet linked, and clears the text, and with it the link, once it is sent or given up.
 * Exists only when the club sends email. The language is the member's email language if set, else German.
 */
internal class InvitationMail(private val origin: String) {
    /** False when the member has no email address, so nothing was queued. */
    fun queue(db: DSLContext, memberId: UUID, secret: String, minors: List<UUID> = emptyList()): Boolean {
        val member = db.fetchOne(
            """SELECT m.first_name, m.email, COALESCE(s.language, 'de') AS language, (SELECT name FROM clubs LIMIT 1) AS club
               FROM members m LEFT JOIN notification_settings s ON s.member_id = m.id WHERE m.id = ?""", memberId,
        ) ?: return false
        if (member.get("email", String::class.java) == null) return false
        val text = Words.of(member.get("language", String::class.java))
        val club = member.get("club", String::class.java) ?: "OpenClub"
        val children = if (minors.isEmpty()) emptyList() else db.fetch(
            "SELECT first_name FROM members WHERE id = ANY(?::uuid[]) ORDER BY first_name", minors.map(UUID::toString).toTypedArray(),
        ).map { it.get(0, String::class.java) }
        val body = buildString {
            appendLine("${text.hello} ${member.get("first_name", String::class.java)}")
            appendLine()
            appendLine(text.invited.replace("{club}", club))
            if (children.isNotEmpty()) appendLine(text.guardian.replace("{children}", children.joinToString(", ")))
            appendLine()
            appendLine("$origin/#invite=$secret")
            appendLine()
            appendLine(text.once)
            append(text.register)
        }
        db.execute(
            // Not pushed: the member has no sign-in, so no device, and the push inbox leaves invitations out.
            """INSERT INTO email_outbox (id, member_id, kind, subject, body, push_done)
               VALUES (gen_random_uuid(), ?, 'INVITATION', ?, ?, TRUE)""",
            memberId, "[$club] ${text.subject}".replace(Regex("[\\r\\n]+"), " ").take(300), body)
        return true
    }

    private data class Words(
        val subject: String, val hello: String, val invited: String, val guardian: String, val once: String, val register: String,
    ) {
        companion object {
            private val all = mapOf(
                "de" to Words("Einladung zu OpenClub", "Hallo",
                    "{club} lädt Sie ein, sich in OpenClub anzumelden: Termine, Antworten, Fahrten und Mitteilungen des Vereins.",
                    "Danach sind Sie als erziehungsberechtigte Person eingetragen für: {children}.",
                    "Der Link gilt 7 Tage und nur einmal.",
                    "Haben Sie noch kein Konto beim Anmeldedienst, wählen Sie dort «Registrieren» und öffnen Sie danach diesen Link noch einmal."),
                "en" to Words("Invitation to OpenClub", "Hello",
                    "{club} invites you to sign in to OpenClub: the club's events, answers, rides and announcements.",
                    "You will then be recorded as the guardian of: {children}.",
                    "The link works once and for 7 days.",
                    "If you have no account at the sign-in service yet, choose “Register” there, then open this link again."),
                "fr" to Words("Invitation à OpenClub", "Bonjour",
                    "{club} vous invite à vous connecter à OpenClub : événements, réponses, covoiturage et communications du club.",
                    "Vous serez ensuite inscrit·e comme représentant·e légal·e de : {children}.",
                    "Le lien est valable 7 jours et une seule fois.",
                    "Si vous n’avez pas encore de compte auprès du service de connexion, choisissez « S’inscrire », puis rouvrez ce lien."),
                "it" to Words("Invito a OpenClub", "Buongiorno",
                    "{club} vi invita ad accedere a OpenClub: eventi, risposte, passaggi e comunicazioni del club.",
                    "Sarete poi registrati come rappresentanti legali di: {children}.",
                    "Il link vale 7 giorni e una sola volta.",
                    "Se non avete ancora un account presso il servizio di accesso, scegliete lì «Registrati», poi riaprite questo link."),
            )

            fun of(language: String): Words = all[language] ?: all.getValue("de")
        }
    }
}
