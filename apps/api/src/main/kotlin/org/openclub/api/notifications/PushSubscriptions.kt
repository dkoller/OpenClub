package org.openclub.api.notifications

import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.openclub.api.members.ActorSql
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/** A member's own push subscriptions and the messages their devices fetch when woken (OpenAPI 1.33.0). */
internal class PushSubscriptions(private val database: DSLContext) {
    data class Item(val kind: String, val subject: String, val createdAt: OffsetDateTime)

    private val me = "SELECT m.id FROM members m WHERE m.account_id = ? AND ${ActorSql.activeVerified("m")}"

    fun count(actor: UUID): Int? = database.fetchOne(
        "SELECT (SELECT count(*) FROM push_subscriptions ps WHERE ps.member_id = me.id) FROM ($me) me", actor)
        ?.let { (it.get(0) as Number).toInt() }

    /** Adds or moves [endpoint] to the actor (a device belongs to whoever signed in last); at most [MAX] per member. */
    fun add(actor: UUID, endpoint: String): Boolean? = database.transactionResult { config ->
        val db = DSL.using(config)
        val member = db.fetchOne("$me FOR UPDATE OF m", actor)?.get(0, UUID::class.java) ?: return@transactionResult null
        db.execute(
            """INSERT INTO push_subscriptions (id, member_id, endpoint) VALUES (?, ?, ?)
               ON CONFLICT (endpoint) DO UPDATE SET member_id = EXCLUDED.member_id, created_at = now(),
                   failures = 0, retries = 0, retry_at = NULL""",
            UUID.randomUUID(), member, endpoint)
        // Keep the newest few; older devices of this member must subscribe again.
        db.execute(
            """DELETE FROM push_subscriptions WHERE member_id = ? AND id NOT IN (
                 SELECT id FROM push_subscriptions WHERE member_id = ? ORDER BY created_at DESC, id LIMIT $MAX)""",
            member, member)
        true
    }

    fun remove(actor: UUID, endpoint: String): Boolean = database.fetchOne(me, actor)?.let { row ->
        database.execute("DELETE FROM push_subscriptions WHERE member_id = ? AND endpoint = ?", row.get(0, UUID::class.java), endpoint)
        true
    } ?: false

    /** The actor's messages queued after [since] in the last two days, newest first, at most 10: kind and subject. */
    fun inbox(actor: UUID, since: OffsetDateTime): List<Item>? {
        val member = database.fetchOne(me, actor)?.get(0, UUID::class.java) ?: return null
        return database.fetch(
            """SELECT kind, subject, created_at FROM email_outbox
               WHERE member_id = ? AND kind <> 'INVITATION' AND created_at > ?::timestamptz AND created_at > now() - INTERVAL '2 days'
               ORDER BY created_at DESC, id LIMIT 10""", member, since.toString()).map {
            Item(it.get("kind", String::class.java), it.get("subject", String::class.java),
                it.get("created_at", OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.UTC))
        }
    }

    companion object {
        const val MAX = 5
    }
}
