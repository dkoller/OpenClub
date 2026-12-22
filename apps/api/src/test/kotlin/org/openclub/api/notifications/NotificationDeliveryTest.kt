package org.openclub.api.notifications

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.openclub.api.support.sql
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** Sending the outbox: parallelism limit, retries, skipped rows and cleanup. No SMTP server: a recording mailer stands in. */
internal class NotificationDeliveryTest : NotificationsFixture() {
    @Test
    fun sendDueSendsInParallelButNeverMoreThanTheLimitAndSettlesEveryMessage() {
        val player = memberOf.getValue("player")
        sql { db -> repeat(20) { db.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Parallel', 'Body')", player) } }
        val running = java.util.concurrent.atomic.AtomicInteger()
        val peak = java.util.concurrent.atomic.AtomicInteger()
        val outcome = runBlocking {
            MailWorker.sendDue(requireNotNull(database), Mailer { _, _, _ ->
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                Thread.sleep(50)
                running.decrementAndGet()
            }, limit = 1000)
        }
        assertTrue(outcome.sent >= 20)
        assertTrue(peak.get() in 2..MailWorker.PARALLEL, "peak ${peak.get()}")
        assertEquals(0, sql { it.fetchValue("SELECT count(*) FROM email_outbox WHERE subject = 'Parallel' AND sent_at IS NULL") as Long }.toInt())
    }

    @Test
    fun theOutboxSendsRetriesSkipsAndCleansUp() {
        val sent = mutableListOf<Pair<String, String>>()
        val player = memberOf.getValue("player")
        val outsider = memberOf.getValue("outsider")
        sql { db ->
            db.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Notify one', 'Body')", player)
            db.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Notify two', 'Body')", outsider)
        }
        // The outsider loses their sign-in: their message is dropped, not sent.
        val identities = sql { it.fetch("DELETE FROM account_identities WHERE account_id = ? RETURNING id, issuer, subject", accounts.getValue("outsider")) }
        try {
            val outcome = sql { MailWorker.sendBatch(it, Mailer { to, subject, _ -> sent += to to subject }, limit = 1000) }
            assertTrue(("player@example.invalid" to "Notify one") in sent)
            assertFalse(sent.any { it.first == "outsider@example.invalid" })
            assertTrue(outcome.sent >= 1 && outcome.skipped >= 1)
            // FR-004: a sent message keeps its text for its 7 days.
            assertEquals("Body", sql { it.fetchValue("SELECT body FROM email_outbox WHERE subject = 'Notify one' AND member_id = ?", player) })
        } finally {
            sql { db -> identities.forEach {
                db.execute("INSERT INTO account_identities (id, account_id, issuer, subject) VALUES (?, ?, ?, ?)",
                    it.get(0), accounts.getValue("outsider"), it.get(1), it.get(2))
            } }
        }
        sql { it.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Notify three', 'Body')", player) }
        sql { MailWorker.sendBatch(it, Mailer { _, _, _ -> throw IllegalStateException("SMTP down") }, limit = 1000) }
        val retry = sql { it.fetchOne("SELECT attempts, next_attempt_at > now() FROM email_outbox WHERE subject = 'Notify three' AND member_id = ?", player) }!!
        assertEquals(1, retry.get(0, Int::class.java))
        assertTrue(retry.get(1, Boolean::class.java), "tried again later")

        // A claimed message whose run died before recording a result is leased, not sent twice at once.
        sql { it.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Notify four', 'Body')", player) }
        val claimed = sql { MailWorker.claim(it, 1000) }.filter { it.subject == "Notify four" }
        assertEquals(1, claimed.size)
        assertTrue(sql { MailWorker.claim(it, 1000) }.none { it.subject == "Notify four" }, "leased")
        // The last attempt fails: the message is given up and its text cleared, not dropped silently.
        sql { it.execute("UPDATE email_outbox SET attempts = ?, next_attempt_at = now() WHERE subject = 'Notify four' AND member_id = ?", MailWorker.MAX_ATTEMPTS - 1, player) }
        val last = sql { MailWorker.sendBatch(it, Mailer { _, _, _ -> throw IllegalStateException("SMTP down") }, limit = 1000) }
        assertTrue(last.failed >= 1)
        val givenUp = sql { it.fetchOne("SELECT failed_at IS NOT NULL, body, attempts FROM email_outbox WHERE subject = 'Notify four' AND member_id = ?", player) }!!
        assertEquals(true, givenUp.get(0, Boolean::class.java))
        assertEquals("", givenUp.get(1, String::class.java))
        assertEquals(MailWorker.MAX_ATTEMPTS, givenUp.get(2, Int::class.java))
        assertTrue(sql { MailWorker.claim(it, 1000) }.none { it.subject == "Notify four" }, "never tried again")

        // An invitation's text carries its one-time link: it is cleared once sent.
        val invitation = java.util.UUID.randomUUID()
        sql { db ->
            db.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (?, ?, 'INVITATION', 'Invite', 'Link')", invitation, player)
            MailWorker.settle(db, MailWorker.Claimed(invitation, "Invite", "Link", 1, "player@example.invalid"), MailWorker.Result.SENT)
            assertEquals("", db.fetchValue("SELECT body FROM email_outbox WHERE id = ?", invitation))
            db.execute("DELETE FROM email_outbox WHERE id = ?", invitation)
        }

        // Rows just inside their window survive the cleanup (FR-004: sent 7 days, unsent 2 days, given up 30 days).
        sql { db ->
            db.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body, sent_at) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Keep sent', 'Body', now() - INTERVAL '6 days 23 hours')", player)
            db.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body, created_at, next_attempt_at) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Keep unsent', 'Body', now() - INTERVAL '1 day 23 hours', now() + INTERVAL '1 day')", player)
            db.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body, attempts, failed_at) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Keep failed', '', ?, now() - INTERVAL '29 days')", player, MailWorker.MAX_ATTEMPTS)
        }
        sql { db ->
            db.execute("UPDATE email_outbox SET sent_at = now() - INTERVAL '8 days' WHERE subject = 'Notify one' AND member_id = ?", player)
            db.execute("UPDATE email_outbox SET created_at = now() - INTERVAL '3 days' WHERE subject IN ('Notify three', 'Notify four') AND member_id = ?", player)
            // A given-up message stays 30 days for the editors' list (1.43.0).
            db.execute("UPDATE email_outbox SET failed_at = now() - INTERVAL '31 days' WHERE subject = 'Notify four' AND member_id = ?", player)
            MailWorker.cleanup(db)
        }
        assertEquals(listOf("Keep failed", "Keep sent", "Keep unsent"), outbox().filter { it[0] == "player" }.map { it[2] }.sorted(),
            "old rows are deleted, rows inside their window stay")
    }

    /** The incident this prevents: one reminder that cannot be prepared stopped every email (backend review 2026-12-22). */
    @Test
    fun aReminderThatFailsHoldsUpNeitherTheOthersNorSending() {
        val player = memberOf.getValue("player")
        fun queue() = sql { it.execute("INSERT INTO email_outbox (id, member_id, kind, subject, body) VALUES (gen_random_uuid(), ?, 'ANNOUNCEMENT', 'Still sent', 'Body')", player) }
        for (table in listOf("shift_reminders_sent", "helper_calls_sent", "answer_reminders")) {
            queue()
            val sent = java.util.concurrent.ConcurrentLinkedQueue<String>()
            // Due for an answer reminder, the last of the three to be prepared.
            val due = teamEvent("Due without $table", OffsetDateTime.now(ZoneOffset.UTC).plusHours(30))
            sql { it.execute("ALTER TABLE $table RENAME TO ${table}_away") }
            try {
                runBlocking { MailWorker.runOnce(requireNotNull(database), notifier, Mailer { _, subject, _ -> sent += subject }) }
            } finally {
                sql { it.execute("ALTER TABLE ${table}_away RENAME TO $table") }
            }
            assertTrue("Still sent" in sent, "without $table")
            val reminded = sql { it.fetchOne("SELECT 1 FROM answer_reminders WHERE event_id = ? AND automatic", due) } != null
            assertEquals(table != "answer_reminders", reminded, "the other reminders without $table")
        }
    }
}
