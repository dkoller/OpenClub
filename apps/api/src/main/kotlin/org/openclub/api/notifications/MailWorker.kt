package org.openclub.api.notifications

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.members.ActorSql
import java.util.UUID
import org.openclub.api.logFailure
import org.openclub.api.logWarning

/**
 * Sends the email outbox (OpenAPI 1.19.0, ADR-0008 addendum 23) once a minute: queues due shift reminders, helper calls and answer reminders, sends up
 * to [BATCH] messages ([PARALLEL] at a time) and deletes old rows. Rows are locked with `SKIP LOCKED`, so two API instances never send the
 * same message. The address is read when sending; a member who is no longer active and verified, or has no
 * address, gets nothing. A sent message keeps its text for the 7 days it is kept (owner decision 2026-12-18), except an
 * invitation, whose text carries its one-time link and is cleared once sent. A failed message is tried again with growing waits for about 16 hours ([MAX_ATTEMPTS] attempts); email is sent without holding a database connection. Sent rows
 * are deleted after 7 days and unsent ones after 2 days. Failures are logged without addresses or content.
 */
internal object MailWorker {
    const val BATCH = 60
    const val PARALLEL = 8
    const val MAX_FAILURES = 10

    suspend fun run(database: DatabaseRuntime, notifier: Notifier, mailer: Mailer?, pusher: PushSender? = null) = coroutineScope {
        // Push runs in its own loop, so slow push services never hold up email (security review 2026-11-26).
        if (pusher != null) launch {
            while (isActive) {
                try {
                    wakeDevices(database, pusher)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    logFailure("Push run", failure)
                }
                delay(30_000)
            }
        }
        while (isActive) {
            try {
                database.onDatabaseThread { db -> db.transaction { configuration -> notifier.queueShiftReminders(DSL.using(configuration)) } }
                database.onDatabaseThread { db -> db.transaction { configuration -> notifier.queueHelperCalls(DSL.using(configuration)) } }
                database.onDatabaseThread { db -> db.transaction { configuration -> notifier.queueAnswerReminders(DSL.using(configuration)) } }
                if (mailer != null) sendDue(database, mailer)
                database.onDatabaseThread { cleanup(it) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                logFailure("Email outbox run", failure)
            }
            delay(60_000)
        }
    }

    data class Outcome(val sent: Int, val failed: Int, val skipped: Int)

    /** A claimed message; [address] is null when the member may no longer receive email. */
    data class Claimed(val id: UUID, val subject: String, val body: String, val attempts: Int, val address: String?)

    /** Minutes to wait after the n-th failed attempt: about 16 hours in all before the message is given up. */
    private val backoff = listOf(5, 15, 30, 60, 120, 240, 480)
    val MAX_ATTEMPTS = backoff.size + 1

    /**
     * Claims up to [limit] due messages in a short transaction (backend review 2026-11-29): each counts an attempt and is
     * leased for 30 minutes, so no connection is held while the mail server answers, and a crash resends at most the
     * messages that were in flight, once the lease ends.
     */
    fun claim(db: DSLContext, limit: Int = BATCH): List<Claimed> = db.fetch(
        """WITH due AS (SELECT id FROM email_outbox
                        WHERE sent_at IS NULL AND failed_at IS NULL AND attempts < ? AND next_attempt_at <= now()
                        ORDER BY next_attempt_at, id LIMIT ? FOR UPDATE SKIP LOCKED)
           UPDATE email_outbox o SET attempts = o.attempts + 1, next_attempt_at = now() + INTERVAL '30 minutes'
           FROM due, members m WHERE o.id = due.id AND m.id = o.member_id
           -- An invitation (1.45.0) goes to a member who has no sign-in yet, while active and still unlinked.
           RETURNING o.id, o.subject, o.body, o.attempts,
                     CASE WHEN o.kind = 'INVITATION' THEN (CASE WHEN m.archived_at IS NULL AND m.account_id IS NULL THEN m.email END)
                          WHEN ${ActorSql.activeVerified("m")} THEN m.email END AS address""",
        MAX_ATTEMPTS, limit).map {
        Claimed(it.get("id", UUID::class.java), it.get("subject", String::class.java), it.get("body", String::class.java),
            it.get("attempts", Int::class.java), it.get("address", String::class.java))
    }.sortedBy { it.id }

    enum class Result { SENT, FAILED, SKIPPED }

    /** Sends one claimed message; no database work, so it runs off the database threads. */
    fun deliver(mailer: Mailer, message: Claimed): Result {
        // The member left, lost their sign-in or their address, or gets push only: nothing to send.
        if (message.address == null || message.body.isEmpty()) return Result.SKIPPED
        return try {
            mailer.send(message.address, message.subject, message.body)
            Result.SENT
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            logFailure("Email delivery", failure)
            Result.FAILED
        }
    }

    /**
     * Records what [deliver] did. A sent message keeps its text until [cleanup] deletes it after 7 days, except an
     * invitation, which keeps only its subject; a skipped one is not tried again and loses its text; a failed one waits per [backoff], and after [MAX_ATTEMPTS] it is given up and its text cleared.
     */
    fun settle(db: DSLContext, message: Claimed, result: Result) {
        when (result) {
            // An invitation's text carries its one-time link (1.45.0), so it never outlives sending.
            Result.SENT -> db.execute(
                "UPDATE email_outbox SET sent_at = now(), body = CASE WHEN kind = 'INVITATION' THEN '' ELSE body END WHERE id = ?",
                message.id)
            Result.SKIPPED -> db.execute("UPDATE email_outbox SET attempts = ?, body = '' WHERE id = ?", MAX_ATTEMPTS, message.id)
            Result.FAILED -> if (message.attempts >= MAX_ATTEMPTS) {
                db.execute("UPDATE email_outbox SET failed_at = now(), body = '' WHERE id = ?", message.id)
            } else {
                db.execute("UPDATE email_outbox SET next_attempt_at = now() + make_interval(mins => ?) WHERE id = ?",
                    backoff[message.attempts - 1], message.id)
            }
        }
    }

    /** One run: claim, send off the database threads, record each result as soon as it is known. */
    suspend fun sendDue(database: DatabaseRuntime, mailer: Mailer, limit: Int = BATCH): Outcome {
        val due = database.onDatabaseThread { claim(it, limit) }
        // At most PARALLEL sends at a time, so one slow mail server does not hold up the rest of the batch.
        val results = coroutineScope {
            val slots = Semaphore(PARALLEL)
            due.map { message ->
                async {
                    slots.withPermit {
                        val result = withContext(Dispatchers.IO) { deliver(mailer, message) }
                        database.onDatabaseThread { settle(it, message, result) }
                        result
                    }
                }
            }.awaitAll()
        }
        return report(due, results)
    }

    /** The same without coroutines, for tests: every statement on [db]. */
    fun sendBatch(db: DSLContext, mailer: Mailer, limit: Int = BATCH): Outcome {
        val due = claim(db, limit)
        val results = due.map { message -> deliver(mailer, message).also { settle(db, message, it) } }
        return report(due, results)
    }

    private fun report(due: List<Claimed>, results: List<Result>): Outcome {
        val failed = results.count { it == Result.FAILED }
        val givenUp = due.indices.count { results[it] == Result.FAILED && due[it].attempts >= MAX_ATTEMPTS }
        if (failed > givenUp) logWarning("Email outbox: ${failed - givenUp} message(s) failed and will be retried")
        if (givenUp > 0) logWarning("Email outbox: $givenUp message(s) given up after $MAX_ATTEMPTS attempts")
        return Outcome(results.count { it == Result.SENT }, failed, results.count { it == Result.SKIPPED })
    }

    /**
     * Push (OpenAPI 1.33.0): for messages queued in the last day and not yet pushed, wakes each recipient's devices
     * once with an empty push; the app then fetches the text from this server. Rows are marked first (`SKIP LOCKED`),
     * and the HTTP calls run outside the transaction. A subscription the push service reports gone (404, 410) is
     * deleted, and so is one that failed 10 times in a row. Failures are counted, never logged with endpoints.
     */
    suspend fun wakeDevices(database: DatabaseRuntime, pusher: PushSender, limit: Int = 200): Int {
        val endpoints = database.onDatabaseThread { db -> dueEndpoints(db, limit) }
        // At most PARALLEL calls at a time, each bounded by the sender's own timeouts.
        val statuses = coroutineScope {
            val slots = Semaphore(PARALLEL)
            endpoints.map { endpoint -> async(Dispatchers.IO) { slots.withPermit { endpoint to pusher.send(endpoint) } } }.awaitAll()
        }
        val failed = statuses.count { (_, status) -> status !in 200..299 && status != 404 && status != 410 }
        database.onDatabaseThread { db -> statuses.forEach { (endpoint, status) -> record(db, endpoint, status) } }
        if (failed > 0) logWarning("Push: $failed device(s) could not be woken")
        return endpoints.size
    }

    /**
     * Success resets the failure count; 404/410 (gone) deletes the subscription; any other answer, or none, counts a
     * failure, and the [MAX_FAILURES]th in a row deletes it.
     */
    fun record(db: DSLContext, endpoint: String, status: Int) {
        when {
            status in 200..299 ->
                db.execute("UPDATE push_subscriptions SET last_pushed_at = now(), failures = 0 WHERE endpoint = ?", endpoint)
            status == 404 || status == 410 -> db.execute("DELETE FROM push_subscriptions WHERE endpoint = ?", endpoint)
            else -> {
                db.execute("UPDATE push_subscriptions SET failures = failures + 1 WHERE endpoint = ?", endpoint)
                db.execute("DELETE FROM push_subscriptions WHERE endpoint = ? AND failures >= ?", endpoint, MAX_FAILURES)
            }
        }
    }

    /** Marks up to [limit] queued messages as pushed and answers the endpoints of their recipients' devices. */
    fun dueEndpoints(database: DSLContext, limit: Int = 200): List<String> = database.transactionResult { configuration ->
        val tx = DSL.using(configuration)
        val members = tx.fetch(
            """WITH due AS (SELECT id FROM email_outbox
                            WHERE NOT push_done AND created_at > now() - INTERVAL '1 day'
                            ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED),
                    marked AS (UPDATE email_outbox o SET push_done = TRUE FROM due WHERE o.id = due.id RETURNING o.member_id)
               SELECT DISTINCT member_id FROM marked""", limit).map { it.get(0, UUID::class.java) }
        if (members.isEmpty()) emptyList() else tx.fetch(
            "SELECT endpoint FROM push_subscriptions WHERE member_id = ANY(?::uuid[]) ORDER BY endpoint",
            members.map(UUID::toString).toTypedArray()).map { it.get(0, String::class.java) }
    }

    /**
     * Deletes old outbox rows (answers how many) and the coach-message log rows whose event was deleted, once they no
     * longer count for the daily limit.
     */
    fun cleanup(database: DSLContext): Int {
        database.execute("DELETE FROM coach_messages WHERE event_id IS NULL AND sent_at < now() - INTERVAL '1 day'")
        return database.execute(
            """DELETE FROM email_outbox
               WHERE (sent_at IS NOT NULL AND sent_at < now() - INTERVAL '7 days')
                  OR (sent_at IS NULL AND failed_at IS NULL AND created_at < now() - INTERVAL '2 days')
                  OR (failed_at IS NOT NULL AND failed_at < now() - INTERVAL '30 days')""")
    }
}
