package org.openclub.api.notifications

import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.openclub.api.checkContract
import org.openclub.api.module
import org.openclub.api.support.sql
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** The reminders the worker sends: helpers wanted, answers still missing, the deadline and a coach's reminder. */
internal class NotificationRemindersTest : NotificationsFixture() {
    @Test
    fun helpersWantedGoesOncePerShiftToTheTeamButNotToThoseAlreadyHelping() {
        val event = UUID.randomUUID()
        val inSix = OffsetDateTime.now(ZoneOffset.UTC).plusDays(6).withNano(0)
        val shifts = (0 until 5).map { UUID.randomUUID() }
        val (bar, grill, full, offShift, later) = shifts
        val farEvent = UUID.randomUUID()
        val cancelledEvent = UUID.randomUUID()
        sql { db ->
            fun event(id: UUID, at: OffsetDateTime, title: String, cancelled: Boolean = false) = db.execute(
                """INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at, location, cancelled)
                   VALUES (?, ?, 'MATCH', ?, ?::timestamptz, ?::timestamptz, 'Hall 3', ?)""",
                id, team, title, at.toString(), at.plusHours(4).toString(), cancelled)
            fun shift(id: UUID, eventId: UUID, title: String, at: OffsetDateTime, needed: Int) = db.execute(
                """INSERT INTO event_shifts (id, event_id, title, starts_at, ends_at, needed)
                   VALUES (?, ?, ?, ?::timestamptz, ?::timestamptz, ?)""", id, eventId, title, at.toString(), at.plusHours(2).toString(), needed)
            event(event, inSix, "Notify tournament")
            shift(bar, event, "Bar", inSix, 3)
            shift(grill, event, "Grill", inSix.plusHours(2), 2)
            shift(full, event, "Kasse", inSix, 1)
            event(farEvent, inSix.plusDays(5), "Notify later")
            shift(later, farEvent, "Bar", inSix.plusDays(5), 2)
            event(cancelledEvent, inSix, "Notify off", cancelled = true)
            shift(offShift, cancelledEvent, "Bar", inSix, 2)
            // The kid helps at the full till, so the guardian is not asked again; the player is not helping yet.
            db.execute("INSERT INTO shift_volunteers (shift_id, member_id) VALUES (?, ?)", full, kid)
            db.execute("INSERT INTO shift_volunteers (shift_id, member_id) VALUES (?, ?)", bar, memberOf.getValue("unlinked"))
        }
        try {
            // Other classes may leave due shifts of their own teams; only this class's shifts and members are checked.
            assertTrue(tx { notifier.reminders.queueHelperCalls(it) } >= 2)
            val called = sql { db -> db.fetch("SELECT shift_id FROM helper_calls_sent WHERE shift_id = ANY(?::uuid[])", shifts.toTypedArray())
                .map { it.get(0, UUID::class.java) }.toSet() }
            assertEquals(setOf(bar, grill), called, "not the full one, the one in 11 days or the cancelled one")
            val mails = outbox()
            assertEquals(listOf("player"), mails.map { it[0] },
                "one mail per event; not the guardian whose kid helps, not quiet (switched off), not without a sign-in")
            val (_, kind, subject, body) = mails.single()
            assertEquals("HELPERS_WANTED", kind)
            assertTrue(subject.endsWith("] Helfer gesucht: Notify A ${team.toString().take(8)} – Notify tournament"), subject)
            assertTrue("Bar, " in body && ": 2 von 3 Plätzen frei" in body, body)
            assertTrue("Grill, " in body && ": 2 von 2 Plätzen frei" in body, body)
            assertFalse("Kasse" in body, "full shifts are not listed")
            assertTrue("$origin/#/schedule/$event" in body && "Hall 3" in body)
            assertFalse("Kiddo" in body || "unlinked" in body, "never who signed up")
            tx { notifier.reminders.queueHelperCalls(it) }
            assertEquals(1, outbox().size, "each shift is called once")
            assertEquals(0, tx { Notifier.DISABLED.reminders.queueHelperCalls(it) })
        } finally {
            sql { it.execute("DELETE FROM team_events WHERE id IN (?, ?, ?)", event, farEvent, cancelledEvent) }
        }
        assertEquals(0, (sql { it.fetchValue("SELECT count(*) FROM helper_calls_sent WHERE shift_id = ANY(?::uuid[])", shifts.toTypedArray()) } as Number).toInt(),
            "the record goes with the shift")
    }

    @Test
    fun automaticAnswerRemindersGoOnceTwoDaysAheadToThoseWithoutAnswer() {
        val now = OffsetDateTime.now(ZoneOffset.UTC).withNano(0)
        val due = teamEvent("Notify due", now.plusHours(36))
        val early = teamEvent("Notify early", now.plusDays(3))
        val tooClose = teamEvent("Notify tomorrow", now.plusHours(20))
        val off = teamEvent("Notify off", now.plusHours(36), cancelled = true)
        sql { it.execute("INSERT INTO event_attendance (event_id, member_id, response) VALUES (?, ?, 'YES')", due, memberOf.getValue("player")) }
        try {
            assertTrue(tx { notifier.reminders.queueAnswerReminders(it) } >= 1)
            val runs = sql { db -> db.fetch("SELECT event_id FROM answer_reminders WHERE automatic AND event_id = ANY(?::uuid[])",
                arrayOf(due, early, tooClose, off)).map { it.get(0, UUID::class.java) } }
            assertEquals(listOf(due), runs, "only the event between one and two days ahead, not cancelled")
            val mails = outbox()
            assertEquals(listOf("guardian"), mails.map { it[0] },
                "not the player who answered, not quiet (switched off), not without a sign-in; the kid's guardian")
            val (_, kind, subject, body) = mails.single()
            assertEquals("ANSWER_REMINDER", kind)
            assertTrue(subject.endsWith("] Answer missing: Notify A ${team.toString().take(8)} – Notify due"), subject)
            assertTrue(body.startsWith("For: Kiddo\n") && "Please answer" in body && "$origin/#/schedule/$due" in body, body)
            tx { notifier.reminders.queueAnswerReminders(it) }
            assertEquals(1, outbox().size, "once per event")
            assertEquals(0, tx { Notifier.DISABLED.reminders.queueAnswerReminders(it) })
        } finally {
            sql { it.execute("DELETE FROM team_events WHERE id IN (?, ?, ?, ?)", due, early, tooClose, off) }
        }
    }

    @Test
    fun withADeadlineTheAutomaticReminderGoesInTheDayBeforeIt() {
        val now = OffsetDateTime.now(ZoneOffset.UTC).withNano(0)
        // Starts in a week, deadline in 12 hours: due now, although the start is far away (OpenAPI 1.39.0).
        val due = teamEvent("Notify deadline", now.plusDays(7))
        // A deadline 30 hours away is not yet due; one 30 minutes away is too close to be useful.
        val later = teamEvent("Notify deadline later", now.plusDays(7))
        val tooClose = teamEvent("Notify deadline soon", now.plusDays(7))
        val usual = teamEvent("Notify usual window", now.plusHours(36))
        // Just inside both edges: 75 minutes and 23 hours away.
        val justOverAnHour = teamEvent("Notify deadline in 75 minutes", now.plusDays(7))
        val nearlyADay = teamEvent("Notify deadline in 23 hours", now.plusDays(7))
        sql { db ->
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.plusMinutes(75).toString(), justOverAnHour)
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.plusHours(23).toString(), nearlyADay)
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.plusHours(12).toString(), due)
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.plusHours(30).toString(), later)
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.plusMinutes(30).toString(), tooClose)
            // In the usual two-day window, but its deadline is three hours before the start and 33 hours away.
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.plusHours(33).toString(), usual)
        }
        try {
            tx { notifier.reminders.queueAnswerReminders(it) }
            val runs = sql { db -> db.fetch("SELECT event_id FROM answer_reminders WHERE automatic AND event_id = ANY(?::uuid[])",
                arrayOf(due, later, tooClose, usual, justOverAnHour, nearlyADay)).map { it.get(0, UUID::class.java) } }
            assertEquals(setOf(due, justOverAnHour, nearlyADay), runs.toSet(), "only the deadlines in the next 24 hours and more than an hour away")
        } finally {
            sql { it.execute("DELETE FROM team_events WHERE id = ANY(?::uuid[])", arrayOf(due, later, tooClose, usual, justOverAnHour, nearlyADay)) }
        }
    }

    @Test
    fun coachesRemindThoseWithoutAnswerAtMostEveryTwelveHours() {
        val now = OffsetDateTime.now(ZoneOffset.UTC).withNano(0)
        val event = teamEvent("Notify ask", now.plusDays(5))
        val started = teamEvent("Notify running", now.minusMinutes(30))
        val other = UUID.randomUUID()
        sql { db ->
            db.execute("""INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
                          VALUES (?, ?, 'TRAINING', 'Notify other', ?::timestamptz, ?::timestamptz)""",
                other, otherTeam, now.plusDays(5).toString(), now.plusDays(5).plusHours(1).toString())
            db.execute("INSERT INTO event_attendance (event_id, member_id, response) VALUES (?, ?, 'NO')", event, memberOf.getValue("player"))
        }
        suspend fun ApplicationTestBuilder.remind(id: Any, handle: String?, withCsrf: String? = csrf): HttpResponse =
            client.request("/api/v1/events/$id/attendance-reminders") {
                method = HttpMethod.Post
                if (handle != null) header(HttpHeaders.Cookie, "${cookies.sessionName}=$handle")
                header(HttpHeaders.Origin, origin)
                if (withCsrf != null) header("X-CSRF-Token", withCsrf)
            }
        try {
            app {
                val failures = mutableListOf<String>()
                fun expect(label: String, response: HttpResponse, status: HttpStatusCode) {
                    if (response.status != status) failures += "$label: expected $status but was ${response.status}"
                }
                expect("no session", remind(event, null), HttpStatusCode.Unauthorized)
                expect("no CSRF", remind(event, "manager", withCsrf = null), HttpStatusCode.Forbidden)
                expect("player", remind(event, "player"), HttpStatusCode.Forbidden)
                expect("guardian", remind(event, "guardian"), HttpStatusCode.Forbidden)
                expect("bad id", remind("nope", "manager"), HttpStatusCode.BadRequest)
                expect("other team", remind(other, "manager"), HttpStatusCode.Forbidden)
                expect("unknown, team-scoped", remind(UUID.randomUUID(), "manager"), HttpStatusCode.Forbidden)
                expect("started", remind(started, "manager"), HttpStatusCode.Conflict)
                assertTrue(failures.isEmpty(), failures.joinToString("\n", "\n"))
                assertEquals(0, outbox().size, "nothing queued by refused requests")

                val first = remind(event, "manager")
                assertEquals(HttpStatusCode.OK, first.status, first.bodyAsText())
                assertEquals("no-store", first.headers[HttpHeaders.CacheControl])
                assertEquals(Json.parseToJsonElement("""{"reminded":3}"""), Json.parseToJsonElement(first.bodyAsText()),
                    "quiet, unlinked and the kid have not answered")
                assertEquals(listOf("guardian"), outbox().map { it[0] })
                val again = remind(event, "manager")
                assertEquals(HttpStatusCode.Conflict, again.status)
                assertTrue("recent" in again.bodyAsText())
                assertEquals(1, outbox().size, "at most every 12 hours")
                // Just inside the 12 hours it is still refused; just past them the coach may remind again.
                fun lastReminderAgo(minutes: Int) = sql { it.execute(
                    "UPDATE answer_reminders SET sent_at = now() - make_interval(mins => ?) WHERE event_id = ? AND NOT automatic", minutes, event) }
                lastReminderAgo(12 * 60 - 5)
                assertEquals(HttpStatusCode.Conflict, remind(event, "manager").status, "11 h 55 min after the last one")
                lastReminderAgo(12 * 60 + 5)
                assertEquals(HttpStatusCode.OK, remind(event, "manager").status, "12 h 5 min after the last one")
                assertEquals(2, outbox().size)
            }
            testApplication {
                application { checkContract(); module(sessions = sessions, cookiePolicy = cookies, publicOrigin = origin, database = requireNotNull(database)) }
                val response = client.request("/api/v1/events/$event/attendance-reminders") {
                    method = HttpMethod.Post
                    header(HttpHeaders.Cookie, "${cookies.sessionName}=manager")
                    header(HttpHeaders.Origin, origin)
                    header("X-CSRF-Token", csrf)
                }
                assertEquals(HttpStatusCode.Conflict, response.status)
                assertTrue("email_off" in response.bodyAsText(), "without a mail configuration nothing is sent")
            }
        } finally {
            sql { it.execute("DELETE FROM team_events WHERE id IN (?, ?, ?)", event, started, other) }
        }
    }

    @Test
    fun aCoachsReminderIsRefusedOnceTheEventIsCancelledOrItsAnswerDeadlinePassed() {
        val now = OffsetDateTime.now(ZoneOffset.UTC).withNano(0)
        val cancelled = teamEvent("Notify called off", now.plusDays(5), cancelled = true)
        val pastDeadline = teamEvent("Notify deadline over", now.plusDays(5))
        val open = teamEvent("Notify still open", now.plusDays(5))
        sql { db ->
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.minusHours(1).toString(), pastDeadline)
            db.execute("UPDATE team_events SET answers_until = ?::timestamptz WHERE id = ?", now.plusHours(1).toString(), open)
        }
        try {
            app {
                suspend fun remind(id: UUID) = client.request("/api/v1/events/$id/attendance-reminders") {
                    method = HttpMethod.Post
                    header(HttpHeaders.Cookie, "${cookies.sessionName}=manager")
                    header(HttpHeaders.Origin, origin)
                    header("X-CSRF-Token", csrf)
                }
                assertEquals(HttpStatusCode.Conflict, remind(cancelled).status, "cancelled")
                assertEquals(HttpStatusCode.Conflict, remind(pastDeadline).status, "answer deadline passed")
                assertEquals(0, outbox().size, "nothing queued by refused requests")
                assertEquals(HttpStatusCode.OK, remind(open).status, "the same coach may remind before a deadline that is still ahead")
            }
        } finally {
            sql { it.execute("DELETE FROM team_events WHERE id IN (?, ?, ?)", cancelled, pastDeadline, open) }
        }
    }
}
