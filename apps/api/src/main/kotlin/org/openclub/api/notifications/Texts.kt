package org.openclub.api.notifications

import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The fixed wording of notification emails in the four UI languages, with their subject, footer and time format. */
internal data class Texts(
    val locale: Locale, val newEvents: String, val changed: String, val cancelled: String, val announcement: String,
    val reminder: String, val cancelledLine: String, val place: String, val forPerson: String,
    val helpersWanted: String, val freePlaces: String, val answerReminder: String, val answerPlease: String,
    private val open: String, private val settings: String,
    val squadCalled: String = "Aufgebot", val meetAt: String = "Treffpunkt", val meetingPoint: String = "Treffpunkt Ort",
    val from: String = "Von",
    val rideWanted: String = "Mitfahrt gesucht",
    val rideWantedLine: String = "Jemand aus dem Team sucht eine Mitfahrt. Freie Plätze bietest du in OpenClub beim Termin an.",
) {
    fun subject(club: String, label: String, what: String) = "[$club] $label: $what".replace(Regex("[\\r\\n]+"), " ")
    fun footer(link: String) = "\n$open: $link\n$settings"

    /** "Mi., 25. Nov. 2026, 18:00" in this language and the time zone [zone]. */
    fun moment(at: OffsetDateTime, zone: ZoneId): String = dayAndTime.format(at.atZoneSameInstant(zone))

    /** "Mi., 25. Nov. 2026, 18:00–19:30"; the end gets its own day when it is another one. */
    fun period(start: OffsetDateTime, end: OffsetDateTime, zone: ZoneId): String {
        val from = start.atZoneSameInstant(zone)
        val to = end.atZoneSameInstant(zone)
        val untilFormat = if (from.toLocalDate() == to.toLocalDate()) DateTimeFormatter.ofPattern("HH:mm", locale) else dayAndTime
        return dayAndTime.format(from) + "–" + untilFormat.format(to)
    }

    private val dayAndTime: DateTimeFormatter get() = DateTimeFormatter.ofPattern("EEE d. MMM uuuu, HH:mm", locale)

    companion object {
        private val all = mapOf(
            "de" to Texts(Locale.GERMAN, "Neu", "Geändert", "Abgesagt", "Mitteilung", "Erinnerung", "Dieser Termin ist abgesagt.",
                "Ort", "Für", "Helfer gesucht", "%d von %d Plätzen frei", "Antwort fehlt",
                "Bitte antworte in OpenClub mit Ja, Nein oder Vielleicht, damit das Team planen kann.", "In OpenClub ansehen",
                "Benachrichtigungen änderst du in OpenClub unter «Familie» → «E-Mail-Benachrichtigungen».", "Aufgebot", "Besammlung", "Besammlungsort", "Von"),
            "en" to Texts(Locale.ENGLISH, "New", "Changed", "Cancelled", "Announcement", "Reminder", "This event is cancelled.",
                "Place", "For", "Helpers wanted", "%d of %d places free", "Answer missing",
                "Please answer Yes, No or Maybe in OpenClub so the team can plan.", "View in OpenClub",
                "Change your notifications in OpenClub under “Family” → “Email notifications”.", "Called up", "Meet at", "Meeting point", "From",
                "Ride wanted", "Someone in the team needs a ride. You can offer your free seats on the event in OpenClub."),
            "fr" to Texts(Locale.FRENCH, "Nouveau", "Modifié", "Annulé", "Communication", "Rappel", "Cet événement est annulé.",
                "Lieu", "Pour", "Bénévoles recherchés", "%d places libres sur %d", "Réponse manquante",
                "Veuillez répondre Oui, Non ou Peut-être dans OpenClub pour que l’équipe puisse s’organiser.", "Voir dans OpenClub",
                "Modifiez vos notifications dans OpenClub sous « Famille » → « Notifications par e-mail ».", "Convocation", "Rendez-vous", "Lieu de rendez-vous", "De",
                "Covoiturage recherché", "Une personne de l’équipe cherche une place. Proposez vos places libres sur l’événement dans OpenClub."),
            "it" to Texts(Locale.ITALIAN, "Nuovo", "Modificato", "Annullato", "Comunicazione", "Promemoria", "Questo evento è annullato.",
                "Luogo", "Per", "Cercasi aiutanti", "%d posti liberi su %d", "Risposta mancante",
                "Rispondete Sì, No o Forse in OpenClub, così la squadra può organizzarsi.", "Vedi in OpenClub",
                "Modifica le notifiche in OpenClub sotto «Famiglia» → «Notifiche via email».", "Convocazione", "Ritrovo", "Luogo di ritrovo", "Da",
                "Cercasi passaggio", "Qualcuno della squadra cerca un passaggio. Offrite i posti liberi sull’evento in OpenClub."),
        )

        fun of(language: String): Texts = all[language] ?: all.getValue("de")
    }
}
