package org.openclub.api.fees

import org.jooq.DSLContext
import org.jooq.exception.DataAccessException
import org.jooq.impl.DSL
import org.openclub.api.database.AuditEvents
import org.openclub.api.database.executeNamed
import org.openclub.api.members.ActorSql
import org.openclub.api.members.AgeSql
import org.openclub.api.members.ClubCapabilityAccess.Capability
import java.time.LocalDate
import java.util.UUID

/**
 * Membership fees (OpenAPI 1.12.0, ADR-0008 addendum 15). Tracking only. Every change needs the club-wide
 * `MANAGE_FEES` capability, and each write transaction first takes a share lock on the actor's live grant (and their
 * member row), so a revocation either waits for the write or is seen by it. Every change to one member's fee is
 * audited with identifiers only: FEE_ASSIGNED, FEE_CHANGED, FEE_PAID, FEE_UNPAID, FEE_REMOVED; and every change to a period
 * (FEE_PERIOD_CREATED, FEE_PERIOD_CHANGED, FEE_PERIOD_DELETED, V56) against the treasurer's own member row.
 */
internal class MembershipFees(private val database: DSLContext) {
    /** [childAmountCents] and [playerAmountCents]: the group amounts the period was created with (1.46.0), or null. */
    data class Period(
        val id: UUID, val name: String, val dueDate: LocalDate, val amountCents: Int,
        val members: Int, val paid: Int, val totalCents: Long, val paidCents: Long,
        val childAmountCents: Int? = null, val playerAmountCents: Int? = null,
    )

    /** The fee groups of a new period (1.46.0, decision 96); a null group pays the base amount, 0 means no fee. */
    data class Amounts(val base: Int, val children: Int? = null, val players: Int? = null)

    /** What reading a bank file did (1.46.0, decision 97). */
    sealed interface Payments {
        data class Done(val marked: Int, val alreadyPaid: Int, val unknown: Int) : Payments
        data object NotFound : Payments
        data object Denied : Payments
    }

    /**
     * One member's fee in a period; [amountCents] is null when the active member is excluded. [reference] is the QR bill
     * payment reference (1.26.0), null when excluded or while the club has no payment details.
     */
    data class Fee(
        val memberId: UUID, val firstName: String, val lastName: String, val archived: Boolean,
        val amountCents: Int?, val paidOn: LocalDate?, val reference: String? = null,
    )

    data class MyFee(
        val periodId: UUID, val periodName: String, val dueDate: LocalDate, val amountCents: Int, val paidOn: LocalDate?,
        val forId: UUID, val forFirstName: String, val qrBill: Boolean = false,
    )

    enum class Filter { ALL, OPEN, PAID, EXCLUDED }

    enum class Change { DONE, NOT_FOUND, CONFLICT, DENIED }

    sealed interface Listing {
        data class Found(val fees: List<Fee>) : Listing
        data object NotFound : Listing
        data object Denied : Listing
    }

    sealed interface Created {
        data class Done(val id: UUID) : Created
        data object Conflict : Created
        data object Denied : Created
    }

    /** Locks the actor's live MANAGE_FEES grant and member row for the rest of the transaction; false without one. */
    private fun lockManager(db: DSLContext, actor: UUID): Boolean = ActorSql.holdsClubWide(db, actor, Capability.MANAGE_FEES, lock = true)

    private fun audit(db: DSLContext, type: String, actor: UUID, member: UUID) = db.execute(
        "INSERT INTO audit_events (event_type, actor_account_id, target_member_id) VALUES (?, ?, ?)", type, actor, member)

    /** A period change: the trail needs a member, so it is recorded against the treasurer's own member row. */
    private fun auditPeriod(db: DSLContext, type: AuditEvents.Type, actor: UUID) = db.execute(
        """INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
           SELECT ?, ?, m.id FROM members m WHERE m.account_id = ? AND m.archived_at IS NULL""", type.name, actor, actor)

    fun periods(actor: UUID): List<Period>? = database.transactionResult { configuration ->
        val db = DSL.using(configuration)
        if (!lockManager(db, actor)) return@transactionResult null
        db.fetch(
            """SELECT p.id, p.name, p.due_date, p.amount_cents, p.child_amount_cents, p.player_amount_cents,
                      count(f.member_id) AS members, count(f.paid_on) AS paid,
                      COALESCE(sum(f.amount_cents), 0) AS total_cents,
                      COALESCE(sum(f.amount_cents) FILTER (WHERE f.paid_on IS NOT NULL), 0) AS paid_cents
               FROM fee_periods p LEFT JOIN member_fees f ON f.period_id = p.id
               GROUP BY p.id ORDER BY p.due_date DESC, p.name, p.id""").map {
            Period(it.get("id", UUID::class.java), it.get("name", String::class.java), it.get("due_date", LocalDate::class.java),
                it.get("amount_cents", Int::class.java), it.get("members", Int::class.java), it.get("paid", Int::class.java),
                it.get("total_cents", Long::class.java), it.get("paid_cents", Long::class.java),
                it.get("child_amount_cents", Int::class.javaObjectType), it.get("player_amount_cents", Int::class.javaObjectType))
        }
    }

    /**
     * Creates the period and includes every active member at their group's amount, all in one transaction: children
     * under the adult age, adult players, everyone else at the base amount (1.46.0). A group whose amount is 0 pays no
     * fee and is not included; it can still be included one by one.
     */
    fun create(actor: UUID, name: String, dueDate: LocalDate, amounts: Amounts): Created = try {
        database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            if (!lockManager(db, actor)) return@transactionResult Created.Denied
            val id = UUID.randomUUID()
            db.executeNamed(
                """INSERT INTO fee_periods (id, name, due_date, amount_cents, child_amount_cents, player_amount_cents)
                   VALUES (:id, :name, :dueDate::date, :amount, :childAmount::int, :playerAmount::int)""",
                "id" to id, "name" to name, "dueDate" to dueDate.toString(), "amount" to amounts.base,
                "childAmount" to amounts.children, "playerAmount" to amounts.players)
            db.executeNamed(
                """WITH included AS (
                     INSERT INTO member_fees (period_id, member_id, amount_cents)
                     SELECT :period, m.id, a.amount FROM members m CROSS JOIN clubs c
                     CROSS JOIN LATERAL (SELECT CASE WHEN ${AgeSql.minor("m")} THEN COALESCE(:childAmount::int, :amount::int)
                                                     WHEN m.is_player THEN COALESCE(:playerAmount::int, :amount::int)
                                                     ELSE :amount::int END AS amount) a
                     WHERE m.archived_at IS NULL AND a.amount > 0
                     RETURNING member_id)
                   INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
                   SELECT 'FEE_ASSIGNED', :actor, member_id FROM included""",
                "period" to id, "childAmount" to amounts.children, "playerAmount" to amounts.players, "amount" to amounts.base,
                "actor" to actor)
            auditPeriod(db, AuditEvents.Type.FEE_PERIOD_CREATED, actor)
            Created.Done(id)
        }
    } catch (failure: DataAccessException) {
        if (failure.sqlState() == "23505") Created.Conflict else throw failure
    }

    fun rename(actor: UUID, periodId: UUID, name: String, dueDate: LocalDate): Change = try {
        database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            if (!lockManager(db, actor)) return@transactionResult Change.DENIED
            val changed = db.execute("UPDATE fee_periods SET name = ?, due_date = ?::date WHERE id = ?",
                name, dueDate.toString(), periodId) == 1
            if (changed) auditPeriod(db, AuditEvents.Type.FEE_PERIOD_CHANGED, actor)
            if (changed) Change.DONE else Change.NOT_FOUND
        }
    } catch (failure: DataAccessException) {
        if (failure.sqlState() == "23505") Change.CONFLICT else throw failure
    }

    /** Deletes the period and every fee in it once [confirmation] repeats its name; each removed fee is audited. */
    fun delete(actor: UUID, periodId: UUID, confirmation: String): Change = database.transactionResult { configuration ->
        val db = DSL.using(configuration)
        if (!lockManager(db, actor)) return@transactionResult Change.DENIED
        val name = db.fetchOne("SELECT name FROM fee_periods WHERE id = ? FOR UPDATE", periodId)
            ?.get(0, String::class.java) ?: return@transactionResult Change.NOT_FOUND
        if (name != confirmation) return@transactionResult Change.CONFLICT
        db.execute(
            """INSERT INTO audit_events (event_type, actor_account_id, target_member_id)
               SELECT 'FEE_REMOVED', ?, member_id FROM member_fees WHERE period_id = ?""", actor, periodId)
        db.execute("DELETE FROM fee_periods WHERE id = ?", periodId)
        auditPeriod(db, AuditEvents.Type.FEE_PERIOD_DELETED, actor)
        Change.DONE
    }

    /** The fees of one period; EXCLUDED lists active members without a fee. */
    fun fees(actor: UUID, periodId: UUID, filter: Filter): Listing = database.transactionResult { configuration ->
        val db = DSL.using(configuration)
        if (!lockManager(db, actor)) return@transactionResult Listing.Denied
        val periodNo = db.fetchOne("SELECT reference_no FROM fee_periods WHERE id = ?", periodId)
            ?.get(0, Int::class.java) ?: return@transactionResult Listing.NotFound
        val iban = QrBills.stored(db)?.iban
        val condition = when (filter) {
            Filter.ALL -> "f.member_id IS NOT NULL"
            Filter.OPEN -> "f.member_id IS NOT NULL AND f.paid_on IS NULL"
            Filter.PAID -> "f.paid_on IS NOT NULL"
            Filter.EXCLUDED -> "f.member_id IS NULL AND m.archived_at IS NULL"
        }
        Listing.Found(db.fetch(
            """SELECT m.id, m.first_name, m.last_name, m.archived_at IS NOT NULL AS archived, f.amount_cents, f.paid_on,
                      f.reference_no
               FROM members m LEFT JOIN member_fees f ON f.member_id = m.id AND f.period_id = ?
               WHERE $condition
               ORDER BY m.last_name, m.first_name, m.id""", periodId).map {
            Fee(it.get("id", UUID::class.java), it.get("first_name", String::class.java), it.get("last_name", String::class.java),
                // Nullable for an excluded member: the boxed type, so jOOQ does not turn NULL into 0.
                it.get("archived", Boolean::class.java), it.get("amount_cents", Int::class.javaObjectType),
                it.get("paid_on", LocalDate::class.java),
                it.get("reference_no", Int::class.javaObjectType)?.let { fee -> iban?.let { account -> SwissPayments.reference(account, periodNo, fee) } })
        })
    }

    /**
     * Sets one member's amount and payment, including them if they were excluded (active members only; an archived
     * member's existing fee can still be marked paid). Audits each kind of change separately.
     */
    fun set(actor: UUID, periodId: UUID, memberId: UUID, amountCents: Int, paidOn: LocalDate?): Change =
        database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            if (!lockManager(db, actor)) return@transactionResult Change.DENIED
            // FOR NO KEY UPDATE serializes changes within one period (two first-time sets cannot both insert), without
            // blocking the foreign-key checks of the fee rows.
            if (db.fetchOne("SELECT 1 FROM fee_periods WHERE id = ? FOR NO KEY UPDATE", periodId) == null) return@transactionResult Change.NOT_FOUND
            val member = db.fetchOne("SELECT archived_at IS NOT NULL FROM members WHERE id = ? FOR SHARE", memberId)
                ?: return@transactionResult Change.NOT_FOUND
            val current = db.fetchOne(
                "SELECT amount_cents, paid_on FROM member_fees WHERE period_id = ? AND member_id = ? FOR UPDATE", periodId, memberId)
            if (current == null) {
                if (member.get(0, Boolean::class.java)) return@transactionResult Change.CONFLICT
                db.executeNamed("INSERT INTO member_fees (period_id, member_id, amount_cents, paid_on) VALUES (:period, :member, :amount, :paidOn::date)",
                    "period" to periodId, "member" to memberId, "amount" to amountCents, "paidOn" to paidOn?.toString())
                audit(db, "FEE_ASSIGNED", actor, memberId)
                if (paidOn != null) audit(db, "FEE_PAID", actor, memberId)
                return@transactionResult Change.DONE
            }
            val oldAmount = current.get(0, Int::class.java)
            val oldPaid = current.get(1, LocalDate::class.java)
            db.executeNamed("UPDATE member_fees SET amount_cents = :amount, paid_on = :paidOn::date WHERE period_id = :period AND member_id = :member",
                "amount" to amountCents, "paidOn" to paidOn?.toString(), "period" to periodId, "member" to memberId)
            if (oldAmount != amountCents) audit(db, "FEE_CHANGED", actor, memberId)
            if (oldPaid != paidOn) audit(db, if (paidOn == null) "FEE_UNPAID" else "FEE_PAID", actor, memberId)
            Change.DONE
        }

    /**
     * Marks open fees of the period paid from a bank file (1.46.0, decision 97): each payment names a QR or creditor
     * reference (spaces and case ignored) and its booking date. Either reference form of a fee matches, so bills
     * printed before the club changed its account still count. Fees paid already and unknown references only count.
     */
    fun markPaid(actor: UUID, periodId: UUID, payments: List<Pair<String, LocalDate>>): Payments =
        database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            if (!lockManager(db, actor)) return@transactionResult Payments.Denied
            val periodNo = db.fetchOne("SELECT reference_no FROM fee_periods WHERE id = ? FOR NO KEY UPDATE", periodId)
                ?.get(0, Int::class.java) ?: return@transactionResult Payments.NotFound
            val fees = db.fetch(
                "SELECT member_id, reference_no, paid_on FROM member_fees WHERE period_id = ? FOR UPDATE", periodId)
            val byReference = fees.flatMap { fee ->
                val number = fee.get("reference_no", Int::class.java)
                listOf(SwissPayments.qrReference(periodNo, number), SwissPayments.creditorReference(periodNo, number)).map { it to fee }
            }.toMap()
            var marked = 0; var alreadyPaid = 0; var unknown = 0
            val seen = mutableSetOf<UUID>()
            payments.forEach { (reference, paidOn) ->
                val fee = byReference[reference.filterNot(Char::isWhitespace).uppercase()]
                val member = fee?.get("member_id", UUID::class.java)
                when {
                    fee == null || member == null -> unknown++
                    fee.get("paid_on") != null || !seen.add(member) -> alreadyPaid++
                    else -> {
                        db.execute("UPDATE member_fees SET paid_on = ?::date WHERE period_id = ? AND member_id = ?",
                            paidOn.toString(), periodId, member)
                        audit(db, "FEE_PAID", actor, member)
                        marked++
                    }
                }
            }
            Payments.Done(marked, alreadyPaid, unknown)
        }

    /** Excludes the member from the period; excluding someone without a fee is a success that audits nothing. */
    fun remove(actor: UUID, periodId: UUID, memberId: UUID): Change = database.transactionResult { configuration ->
        val db = DSL.using(configuration)
        if (!lockManager(db, actor)) return@transactionResult Change.DENIED
        if (db.fetchOne("SELECT 1 FROM fee_periods WHERE id = ? FOR SHARE", periodId) == null) return@transactionResult Change.NOT_FOUND
        if (db.execute("DELETE FROM member_fees WHERE period_id = ? AND member_id = ?", periodId, memberId) == 1) {
            audit(db, "FEE_REMOVED", actor, memberId)
        }
        Change.DONE
    }

    /** Whether the actor is an active member with a current verified identity. */
    fun isActiveMember(actor: UUID): Boolean =
        database.fetchOne("SELECT 1 FROM members m WHERE m.account_id = ? AND ${ActorSql.activeVerified("m")}", actor) != null

    /** The actor's own fees and those of their current minors (the *My children* rule); null for a non-member. */
    fun mine(actor: UUID): List<MyFee>? {
        if (!isActiveMember(actor)) return null
        return database.fetch(
            """WITH me AS (SELECT m.id, m.first_name FROM members m WHERE m.account_id = ? AND ${ActorSql.activeVerified("m")}),
                    people AS (
                      SELECT me.id, me.first_name FROM me
                      UNION
                      SELECT minor.id, minor.first_name
                      FROM me JOIN member_guardianships gs ON gs.guardian_member_id = me.id
                      JOIN members guardian ON guardian.id = gs.guardian_member_id
                      JOIN members minor ON minor.id = gs.minor_member_id
                      JOIN clubs c ON TRUE
                      WHERE ${AgeSql.adult("guardian")} AND minor.archived_at IS NULL AND ${AgeSql.minor("minor")})
               SELECT p.id, p.name, p.due_date, f.amount_cents, f.paid_on, people.id AS for_id, people.first_name AS for_name,
                      (f.paid_on IS NULL AND f.amount_cents > 0 AND EXISTS (SELECT 1 FROM club_payment_details)) AS qr_bill
               FROM people JOIN member_fees f ON f.member_id = people.id JOIN fee_periods p ON p.id = f.period_id
               ORDER BY p.due_date DESC, p.name, people.first_name, people.id""", actor).map {
            MyFee(it.get("id", UUID::class.java), it.get("name", String::class.java), it.get("due_date", LocalDate::class.java),
                it.get("amount_cents", Int::class.java), it.get("paid_on", LocalDate::class.java),
                it.get("for_id", UUID::class.java), it.get("for_name", String::class.java),
                it.get("qr_bill", Boolean::class.java))
        }
    }
}
