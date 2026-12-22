package org.openclub.api.join

import org.jooq.DSLContext
import org.jooq.exception.DataAccessException
import org.jooq.impl.DSL
import org.openclub.api.database.AuditEvents
import org.openclub.api.database.executeNamed
import org.openclub.api.database.fetchOneNamed
import org.openclub.api.members.ActorSql
import org.openclub.api.members.AgeSql
import org.openclub.api.members.ClubCapabilityAccess
import org.openclub.api.members.ClubCapabilityAccess.Capability
import org.openclub.api.members.InvitationMail
import org.openclub.api.members.MemberCreation
import org.openclub.api.members.MemberFieldValidation
import org.openclub.api.members.MemberInvitations
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Join requests (OpenAPI 1.22.0, ADR-0008 addendum 26). The public form works only while the club has switched it on
 * (`clubs.join_requests_open`, off by default). An adult applies for themselves, a parent for a child; the age is
 * checked against the club's adult age. At most [MAX_OPEN] open requests exist, the same person (address, first
 * name, birth date) at most once. Holders of `EDIT_MEMBERS` list, accept (creating the member with the usual
 * checks and the `MEMBER_CREATED` audit event, plus the wished team) or decline them. No IP address is stored.
 * Since 1.45.0 (decisions 90 and 92) accepting invites the new adult by email, and for a child finds the parent by
 * address or creates them from the parent's birth date and invites them as guardian. Since 1.52.0 (decision 118) a
 * child's application must name the parent's birth date, and a child is accepted only when its parent is known.
 * Open requests are deleted after 60 days.
 */
internal class JoinRequests(private val database: DSLContext) {
    enum class Kind { SELF, CHILD }

    data class Application(
        val kind: Kind, val firstName: String, val lastName: String, val dateOfBirth: LocalDate, val email: String,
        val phone: String, val parentFirstName: String?, val parentLastName: String?, val teamId: UUID?, val message: String?,
        /** CHILD only, required since 1.52.0: accepting creates the parent's member record when none has the address. */
        val parentDateOfBirth: LocalDate? = null,
    )

    data class Request(
        val id: UUID, val createdAt: OffsetDateTime, val application: Application, val teamName: String?,
        /** CHILD only (1.47.0): what accepting would do about the parent; null for an adult's own application. */
        val parent: ParentPreview? = null,
    )

    /** How accepting a child's application finds its parent (1.47.0, decision 101), shown before *Accept*. */
    enum class ParentStatus { MEMBER, NEW, NONE, SEVERAL }

    /** [member] is set for [ParentStatus.MEMBER]: the one active adult member with the application's email address. */
    data class ParentPreview(val status: ParentStatus, val member: ParentMember? = null)
    data class ParentMember(val id: UUID, val firstName: String, val lastName: String, val email: String?, val signsIn: Boolean)

    enum class Submitted { ACCEPTED, CLOSED, FULL, INVALID }

    sealed interface Accepted {
        /** [parentMemberId]: the parent found or created for a child (1.45.0); [emailed]: an invitation was emailed. */
        data class Done(val memberId: UUID, val parentMemberId: UUID? = null, val emailed: Boolean = false) : Accepted
        data object NotFound : Accepted
        data object Denied : Accepted

        /** The member could not be created as requested, e.g. the child has come of age meanwhile. */
        data object Rejected : Accepted

        /**
         * A child without a known parent (1.52.0, decision 118): [several] members share the address, or none does and
         * the application has no parent's birth date. Nothing is created.
         */
        data class NoParent(val several: Boolean) : Accepted
    }

    /** Whether the form is open, and then the teams one may wish for (names only). */
    fun publicForm(): Pair<Boolean, List<Pair<UUID, String>>> {
        val open = database.fetchValue("SELECT bool_or(join_requests_open) FROM clubs") as Boolean? ?: false
        if (!open) return false to emptyList()
        return true to database.fetch("SELECT id, name FROM teams ORDER BY name, id")
            .map { it.get(0, UUID::class.java) to it.get(1, String::class.java) }
    }

    fun submit(application: Application): Submitted = database.transactionResult { config ->
        val db = org.jooq.impl.DSL.using(config)
        // The club row is locked, so concurrent submissions count one after the other and the cap of MAX_OPEN holds
        // (security review 2026-11-26).
        val open = db.fetchOneNamed(
            """SELECT c.join_requests_open, (SELECT count(*) FROM join_requests) AS open_requests,
                      CASE WHEN :kind::text = 'SELF' THEN :birthDate::date <= (CURRENT_DATE - make_interval(years => c.adult_age_years))::date
                           ELSE :birthDate::date > (CURRENT_DATE - make_interval(years => c.adult_age_years))::date
                                AND (:parentBirthDate::date IS NULL OR :parentBirthDate::date <= (CURRENT_DATE - make_interval(years => c.adult_age_years))::date)
                      END AS age_fits,
                      (:team::uuid IS NULL OR EXISTS (SELECT 1 FROM teams WHERE id = :team::uuid)) AS team_fits
               FROM clubs c LIMIT 1 FOR NO KEY UPDATE OF c""",
            "kind" to application.kind.name, "birthDate" to application.dateOfBirth.toString(),
            "parentBirthDate" to application.parentDateOfBirth?.toString(), "team" to application.teamId?.toString()) ?: return@transactionResult Submitted.CLOSED
        if (open.get(0, Boolean::class.java) != true) return@transactionResult Submitted.CLOSED
        if (open.get(1, Int::class.java) >= MAX_OPEN) return@transactionResult Submitted.FULL
        if (open.get(2, Boolean::class.java) != true || open.get(3, Boolean::class.java) != true) return@transactionResult Submitted.INVALID
        // The same person already has an open request: answer as if accepted, revealing nothing.
        db.executeNamed(
            """INSERT INTO join_requests (id, kind, first_name, last_name, date_of_birth, email, phone,
                   parent_first_name, parent_last_name, team_id, message, parent_date_of_birth)
               VALUES (:id, :kind, :firstName, :lastName, :birthDate::date, :email, :phone,
                   :parentFirstName, :parentLastName, :team::uuid, :message, :parentBirthDate::date) ON CONFLICT DO NOTHING""",
            "id" to UUID.randomUUID(), "kind" to application.kind.name, "firstName" to application.firstName,
            "lastName" to application.lastName, "birthDate" to application.dateOfBirth.toString(),
            "email" to application.email, "phone" to application.phone, "parentFirstName" to application.parentFirstName,
            "parentLastName" to application.parentLastName, "team" to application.teamId?.toString(),
            "message" to application.message, "parentBirthDate" to application.parentDateOfBirth?.toString())
        Submitted.ACCEPTED
    }

    /** Null without `EDIT_MEMBERS`. */
    fun list(actor: UUID): List<Request>? {
        if (!ClubCapabilityAccess(database).has(actor, Capability.EDIT_MEMBERS)) return null
        return database.fetch(
            """SELECT r.*, t.name AS team_name, p.id AS match_id, p.first_name AS match_first_name,
                      p.last_name AS match_last_name, p.email AS match_email, p.signs_in AS match_signs_in, p.matches
               FROM join_requests r LEFT JOIN teams t ON t.id = r.team_id
               LEFT JOIN LATERAL (
                   SELECT m.id, m.first_name, m.last_name, m.email, m.account_id IS NOT NULL AS signs_in,
                          count(*) OVER () AS matches
                   FROM members m CROSS JOIN clubs c
                   WHERE r.kind = 'CHILD' AND ${parentMatch("r.email")}
                   ORDER BY m.id LIMIT 1) p ON TRUE
               WHERE ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS)}
               ORDER BY r.created_at, r.id LIMIT $MAX_OPEN""", actor).map {
            val child = it.get("kind", String::class.java) == Kind.CHILD.name
            val matches = (it.get("matches") as Number?)?.toInt() ?: 0
            val parent = when {
                !child -> null
                matches == 1 -> ParentPreview(ParentStatus.MEMBER, ParentMember(it.get("match_id", UUID::class.java),
                    it.get("match_first_name", String::class.java), it.get("match_last_name", String::class.java),
                    it.get("match_email", String::class.java), it.get("match_signs_in", Boolean::class.java)))
                matches > 1 -> ParentPreview(ParentStatus.SEVERAL)
                it.get("parent_date_of_birth") != null -> ParentPreview(ParentStatus.NEW)
                else -> ParentPreview(ParentStatus.NONE)
            }
            Request(it.get("id", UUID::class.java),
                it.get("created_at", OffsetDateTime::class.java).withOffsetSameInstant(ZoneOffset.UTC),
                Application(Kind.valueOf(it.get("kind", String::class.java)), it.get("first_name", String::class.java),
                    it.get("last_name", String::class.java), it.get("date_of_birth", LocalDate::class.java),
                    it.get("email", String::class.java), it.get("phone", String::class.java),
                    it.get("parent_first_name", String::class.java), it.get("parent_last_name", String::class.java),
                    it.get("team_id", UUID::class.java), it.get("message", String::class.java),
                    it.get("parent_date_of_birth", LocalDate::class.java)),
                it.get("team_name", String::class.java), parent)
        }
    }

    /**
     * Creates the member from the request and deletes it, in one transaction: an adult with the given contacts, a child
     * without contacts. The wished team is assigned if it still exists. Since 1.45.0 (decisions 90 and 92), with [mail]
     * an adult applicant is emailed an invitation; for a child, the parent is the one active adult member with the
     * same address, or is created when the application names the parent's date of birth; otherwise (several members
     * share the address, or none does and the birth date is missing) nothing is created (1.52.0, decision 118). A
     * parent who already signs in becomes the child's guardian at once; one who does not is invited (by email with
     * [mail]) as the child's guardian. The accepting editor attests the relationship.
     */
    fun accept(actor: UUID, requestId: UUID, mail: InvitationMail? = null): Accepted = try {
        database.transactionResult { configuration ->
            val db = DSL.using(configuration)
            // Locked: a guardianship written below stays covered by the editor's right (security review 2026-12-03).
            if (!ActorSql.holdsClubWide(db, actor, Capability.EDIT_MEMBERS, lock = true)) return@transactionResult Accepted.Denied
            val row = db.fetchOne("SELECT * FROM join_requests WHERE id = ? FOR UPDATE", requestId)
                ?: return@transactionResult Accepted.NotFound
            val child = row.get("kind", String::class.java) == Kind.CHILD.name
            // 1.52.0 (decision 118): a child is accepted only when its parent is known: exactly one member with the
            // address (share-locked, so it is not archived meanwhile), or none and the parent's birth date to create
            // them. Checked before anything is written.
            val matches = if (!child) emptyList() else db.fetch(
                "SELECT m.id FROM members m CROSS JOIN clubs c WHERE ${parentMatch("?")} ORDER BY m.id LIMIT 2 FOR SHARE OF m",
                row.get("email", String::class.java)).map { it.get(0, UUID::class.java) }
            if (matches.size > 1) return@transactionResult Accepted.NoParent(several = true)
            if (child && matches.isEmpty() && row.get("parent_date_of_birth") == null) {
                return@transactionResult Accepted.NoParent(several = false)
            }
            val member = MemberCreation(db).create(actor, MemberCreation.Input(
                row.get("first_name", String::class.java), row.get("last_name", String::class.java),
                row.get("date_of_birth", LocalDate::class.java),
                email = if (child) null else row.get("email", String::class.java),
                phone = if (child) null else row.get("phone", String::class.java),
            )) ?: return@transactionResult Accepted.Denied
            row.get("team_id", UUID::class.java)?.let {
                db.execute("INSERT INTO member_team_assignments (team_id, member_id) SELECT id, ? FROM teams WHERE id = ?", member, it)
            }
            db.execute("DELETE FROM join_requests WHERE id = ?", requestId)
            if (!child) {
                val emailed = mail != null && invite(db, actor, member, emptyList(), mail)
                return@transactionResult Accepted.Done(member, emailed = emailed)
            }
            val parent = matches.singleOrNull() ?: newParent(db, actor, row)
            val linked = db.fetchValue("SELECT account_id IS NOT NULL FROM members WHERE id = ?", parent) as Boolean
            if (linked) {
                db.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?) ON CONFLICT DO NOTHING",
                    member, parent)
                AuditEvents.record(db, AuditEvents.Type.GUARDIAN_LINKED, actor, member, relatedMemberId = parent)
                return@transactionResult Accepted.Done(member, parent)
            }
            Accepted.Done(member, parent, emailed = invite(db, actor, parent, listOf(member), mail))
        }
    } catch (failure: DataAccessException) {
        // A database rule refused the member (for example a child who has come of age needs contacts).
        val state = failure.sqlState()
        if (state.startsWith("22") || state.startsWith("23") || state == "P0001") Accepted.Rejected else throw failure
    } catch (_: IllegalArgumentException) {
        Accepted.Rejected
    }

    /**
     * A new parent member for a child's request that no member's address matches: the parent's names and birth date
     * (checked before) and the request's contacts. A refusal undoes the whole acceptance.
     */
    private fun newParent(db: DSLContext, actor: UUID, row: org.jooq.Record): UUID = MemberCreation(db).create(actor,
        MemberCreation.Input(row.get("parent_first_name", String::class.java), row.get("parent_last_name", String::class.java),
            row.get("parent_date_of_birth", LocalDate::class.java), email = row.get("email", String::class.java),
            phone = row.get("phone", String::class.java)))
        ?: throw IllegalArgumentException("The parent could not be created")

    /**
     * Invites [memberId] as guardian of [minors]: the children are added to an open invitation, or, with [mail], a new
     * invitation is emailed. Answers whether an email went out.
     */
    private fun invite(db: DSLContext, actor: UUID, memberId: UUID, minors: List<UUID>, mail: InvitationMail?): Boolean {
        val open = db.fetchValue(
            """SELECT id FROM member_invitations
               WHERE member_id = ? AND used_at IS NULL AND revoked_at IS NULL AND expires_at > now()""", memberId) as UUID?
        if (open != null) {
            minors.forEach {
                // The accepting editor attests this child, not whoever created the invitation (security review 2026-12-03).
                db.execute("""INSERT INTO member_invitation_minors (invitation_id, minor_member_id, attested_by_account_id)
                              VALUES (?, ?, ?) ON CONFLICT DO NOTHING""", open, it, actor)
            }
            return false
        }
        // Without email nobody would ever see the one-time link, so the editor invites from Members instead.
        if (mail == null) return false
        val result = MemberInvitations(db).create(actor, memberId, MemberInvitations.Options(true, minors), mail)
        return result is MemberInvitations.CreateResult.Created && result.emailed
    }

    /** Declines (deletes) a request; null without `EDIT_MEMBERS`, false for an unknown ID. */
    fun decline(actor: UUID, requestId: UUID): Boolean? {
        val deleted = database.execute(
            "DELETE FROM join_requests WHERE id = ? AND ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS)}",
            requestId, actor) == 1
        if (deleted) return true
        return if (ClubCapabilityAccess(database).has(actor, Capability.EDIT_MEMBERS)) false else null
    }

    /** The club-wide switch; null without `EDIT_MEMBERS`. */
    fun settings(actor: UUID): Boolean? =
        if (!ClubCapabilityAccess(database).has(actor, Capability.EDIT_MEMBERS)) null
        else database.fetchValue("SELECT bool_or(join_requests_open) FROM clubs") as Boolean? ?: false

    /** Switches the form on or off; false without `EDIT_MEMBERS`. */
    fun setOpen(actor: UUID, open: Boolean): Boolean = database.execute(
        "UPDATE clubs SET join_requests_open = ? WHERE ${ActorSql.holdsClubCapability(Capability.EDIT_MEMBERS)}",
        open, actor) >= 1

    companion object {
        const val MAX_OPEN = 200

        /**
         * The members a child's application can take as its parent: active adults whose email address is [email]
         * (an SQL expression: `?` binds the address, `r.email` reads it from the application), ignoring case. Needs
         * `members m` and `clubs c`. Shared by accepting and by the preview in the list (1.47.0), so they agree.
         */
        fun parentMatch(email: String) = "lower(m.email) = lower($email) AND m.archived_at IS NULL AND ${AgeSql.adult("m")}"

        /** Applies the shared field rules to a form as sent; null for anything invalid. [today] is the club's day. */
        fun validate(form: Application, today: LocalDate): Application? = try {
            val self = form.kind == Kind.SELF
            val parentFirst = form.parentFirstName?.let(MemberFieldValidation::name)
            val parentLast = form.parentLastName?.let(MemberFieldValidation::name)
            // A child's application names the parent and their birth date, so the parent can be created (decision 118);
            // an adult's own names none of them.
            require(listOf(parentFirst, parentLast, form.parentDateOfBirth).all { (it == null) == self })
            val text = form.message?.trim()?.ifEmpty { null }
            require(text == null || (text.length <= 500 && text.none { Character.isISOControl(it) && it != '\n' }))
            form.copy(
                firstName = MemberFieldValidation.name(form.firstName), lastName = MemberFieldValidation.name(form.lastName),
                dateOfBirth = MemberFieldValidation.birthDate(form.dateOfBirth, today),
                email = requireNotNull(MemberFieldValidation.email(form.email)),
                phone = requireNotNull(MemberFieldValidation.phone(form.phone)),
                parentFirstName = parentFirst, parentLastName = parentLast, message = text,
                parentDateOfBirth = form.parentDateOfBirth?.let { MemberFieldValidation.birthDate(it, today) },
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** At most [limit] submissions per client address per hour, kept only in memory (never stored). */
internal class JoinRequestLimiter(private val limit: Int = 5, private val windowMillis: Long = 3_600_000) {
    private val seen = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<Long>>()

    @Volatile private var purgedAt = Long.MIN_VALUE / 2

    private companion object {
        const val MAX_KEY = 64
        const val MAX_KEYS = 50_000
    }

    fun allow(client: String, now: Long = System.currentTimeMillis()): Boolean {
        // An address is at most 45 characters. A client that can choose its own X-Forwarded-For (no proxy that replaces
        // it) must not make this map grow without limit: longer keys are refused, and so are new ones when it is full.
        if (client.length > MAX_KEY) return false
        // Cleaning scans the whole map, so do it at most once a minute, not on every request of a flood.
        if (seen.size > 10_000 && now - purgedAt >= 60_000) { purgedAt = now; seen.entries.removeIf { (_, times) -> synchronized(times) { times.all { now - it > windowMillis } } } }
        if (seen.size >= MAX_KEYS && !seen.containsKey(client)) return false
        val times = seen.computeIfAbsent(client) { ArrayDeque() }
        synchronized(times) {
            while (times.isNotEmpty() && now - times.first() > windowMillis) times.removeFirst()
            if (times.size >= limit) return false
            times.addLast(now)
            return true
        }
    }
}
