package org.openclub.api.notifications

import org.jooq.DSLContext
import org.openclub.api.database.executeNamed
import org.openclub.api.members.ActorSql
import java.util.UUID

/** A member's own email notification settings (OpenAPI 1.19.0, helpers wanted 1.24.0, answer reminders 1.25.0); a missing row means everything on, in German. */
internal class NotificationSettings(private val database: DSLContext) {
    data class Settings(
        val eventChanges: Boolean, val newEvents: Boolean, val announcements: Boolean, val shiftReminders: Boolean,
        val helpersWanted: Boolean, val answerReminders: Boolean, val language: String, val hasEmail: Boolean,
        val squadCalls: Boolean = true, val teamMessages: Boolean = true,
    )

    /** Null when the actor is not an active, verified member. */
    fun read(actor: UUID): Settings? = database.fetchOne(
        """SELECT COALESCE(s.event_changes, TRUE), COALESCE(s.new_events, TRUE), COALESCE(s.announcements, TRUE),
                  COALESCE(s.shift_reminders, TRUE), COALESCE(s.helpers_wanted, TRUE), COALESCE(s.answer_reminders, TRUE), COALESCE(s.language, 'de'),
                  me.email IS NOT NULL, COALESCE(s.squad_calls, TRUE), COALESCE(s.team_messages, TRUE)
           FROM members me LEFT JOIN notification_settings s ON s.member_id = me.id
           WHERE me.account_id = ? AND ${ActorSql.activeVerified("me")}""", actor)?.let {
        Settings(it.get(0, Boolean::class.java), it.get(1, Boolean::class.java), it.get(2, Boolean::class.java),
            it.get(3, Boolean::class.java), it.get(4, Boolean::class.java), it.get(5, Boolean::class.java), it.get(6, String::class.java),
            it.get(7, Boolean::class.java), it.get(8, Boolean::class.java), it.get(9, Boolean::class.java))
    }

    /** Replaces the actor's settings; false for a non-member. */
    fun replace(actor: UUID, settings: Settings): Boolean = database.executeNamed(
        """INSERT INTO notification_settings (member_id, event_changes, new_events, announcements, shift_reminders,
                                              helpers_wanted, answer_reminders, language, squad_calls, team_messages)
           SELECT me.id, :eventChanges, :newEvents, :announcements, :shiftReminders, :helpersWanted, :answerReminders, :language, :squadCalls, :teamMessages
           FROM members me WHERE me.account_id = :actor AND ${ActorSql.activeVerified("me")}
           ON CONFLICT (member_id) DO UPDATE SET event_changes = EXCLUDED.event_changes, new_events = EXCLUDED.new_events,
               announcements = EXCLUDED.announcements, shift_reminders = EXCLUDED.shift_reminders,
               helpers_wanted = EXCLUDED.helpers_wanted, answer_reminders = EXCLUDED.answer_reminders,
               language = EXCLUDED.language, squad_calls = EXCLUDED.squad_calls, team_messages = EXCLUDED.team_messages, updated_at = now()""",
        "eventChanges" to settings.eventChanges, "newEvents" to settings.newEvents, "announcements" to settings.announcements,
        "shiftReminders" to settings.shiftReminders, "helpersWanted" to settings.helpersWanted, "answerReminders" to settings.answerReminders,
        "language" to settings.language, "squadCalls" to settings.squadCalls, "teamMessages" to settings.teamMessages, "actor" to actor) == 1
}
