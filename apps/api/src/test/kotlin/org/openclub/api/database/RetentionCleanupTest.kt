package org.openclub.api.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.AuthSessions
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertIdentity
import org.openclub.api.support.insertMember
import org.openclub.api.support.openTestDatabase
import java.util.UUID

/** Retention rules approved on 2026-11-18 (ADR-0008): audit events 12 months, orphan accounts 2 years. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RetentionCleanupTest {
    private var source: HikariDataSource? = null
    private lateinit var db: DSLContext
    private val club = UUID.randomUUID()
    private val auditTarget = UUID.randomUUID()
    private val accounts = mutableListOf<UUID>()
    private val members = mutableListOf<UUID>()

    @BeforeAll
    fun open() {
        val url = System.getenv("DB_URL")
        assumeTrue(!url.isNullOrBlank(), "Requires PostgreSQL")
        source = HikariDataSource(HikariConfig().apply {
            jdbcUrl = url
            username = requireNotNull(System.getenv("DB_USER"))
            password = requireNotNull(System.getenv("DB_PASSWORD"))
            maximumPoolSize = 4
        })
        Flyway.configure().dataSource(source).load().migrate()
        db = DSL.using(source, SQLDialect.POSTGRES)
        db.insertClub(club, "Retention Club", "retention-$club")
    }

    @AfterAll
    fun close() {
        if (source == null) return
        db.execute("DELETE FROM audit_events WHERE target_member_id = ?", auditTarget)
        db.deleteMembers(members)
        db.deleteAccounts(accounts)
        db.deleteClub(club)
        source?.close()
        source = null
    }

    private fun account(daysSinceLogin: Int, linkedToMember: Boolean = false, identity: Boolean = false): UUID {
        val id = UUID.randomUUID()
        accounts += id
        db.execute("INSERT INTO accounts (id, last_login_at) VALUES (?, now() - make_interval(days => ?))", id, daysSinceLogin)
        if (identity) db.insertIdentity(id, "retention-$id")
        if (linkedToMember) {
            val member = UUID.randomUUID()
            members += member
            db.insertMember(member, "Retention", "Member", "DATE '1990-01-01'", accountId = id, email = "r@example.invalid", phone = "+41000000000")
        }
        return id
    }

    private fun exists(account: UUID) = db.fetchCount(DSL.table("accounts"), DSL.field("id").eq(account)) == 1
    private fun oldAudit(months: Int) = db.execute(
        """INSERT INTO audit_events (occurred_at, event_type, target_member_id)
           VALUES (now() - make_interval(months => ?, days => 1), 'MEMBER_CREATED', ?)""", months, auditTarget)
    private fun auditRows() = db.fetchCount(DSL.table("audit_events"), DSL.field("target_member_id").eq(auditTarget))

    @Test
    fun auditEventsAreDeletedAfterTwelveMonthsInBoundedBatches() {
        repeat(5) { oldAudit(12) } // 12 months and a day old: past retention
        db.execute("INSERT INTO audit_events (occurred_at, event_type, target_member_id) " +
            "VALUES (now() - interval '12 months' + interval '1 day', 'MEMBER_CREATED', ?)", auditTarget) // a day inside
        db.execute("INSERT INTO audit_events (event_type, target_member_id) VALUES ('MEMBER_CREATED', ?)", auditTarget)
        assertEquals(7, auditRows())

        assertEquals(2, RetentionCleanup.pruneBatch(db, batchSize = 2)[RetentionCleanup.AUDIT_EVENTS], "the batch limit holds")
        assertEquals(5, auditRows())
        assertEquals(2, RetentionCleanup.pruneBatch(db, batchSize = 2)[RetentionCleanup.AUDIT_EVENTS])
        assertEquals(1, RetentionCleanup.pruneBatch(db, batchSize = 2)[RetentionCleanup.AUDIT_EVENTS])
        assertEquals(2, auditRows(), "the event a day inside 12 months and the new one stay")
        assertEquals(0, RetentionCleanup.pruneBatch(db, batchSize = 2)[RetentionCleanup.AUDIT_EVENTS])
    }

    @Test
    fun onlyOldAccountsWithoutAMemberAreDeletedWithTheirIdentitiesAndSessions() {
        val old = account(daysSinceLogin = 760, identity = true) // beyond 2 years in any calendar
        val recent = account(daysSinceLogin = 0, identity = true) // a day inside 2 years
        db.execute("UPDATE accounts SET last_login_at = now() - interval '2 years' + interval '1 day' WHERE id = ?", recent)
        val linkedOld = account(daysSinceLogin = 1500, linkedToMember = true, identity = true)
        val oldWithSession = account(daysSinceLogin = 0)
        AuthSessions(db).create(oldWithSession)
        db.execute("UPDATE accounts SET last_login_at = now() - interval '800 days' WHERE id = ?", oldWithSession)
        assertEquals(1, db.fetchCount(DSL.table("auth_sessions"), DSL.field("account_id").eq(oldWithSession)))

        RetentionCleanup.pruneBatch(db)

        assertFalse(exists(old), "old orphan account deleted")
        assertFalse(exists(oldWithSession), "its leftover session is deleted with it")
        assertEquals(0, db.fetchCount(DSL.table("auth_sessions"), DSL.field("account_id").eq(oldWithSession)))
        assertEquals(0, db.fetchCount(DSL.table("account_identities"), DSL.field("account_id").eq(old)))
        assertTrue(exists(recent), "an account inside 2 years stays")
        assertTrue(exists(linkedOld), "an account linked to a member is never deleted, however old")
        assertEquals(linkedOld, db.fetchValue("SELECT account_id FROM members WHERE id = ?", members.last()),
            "the member keeps its link")
    }

    @Test
    fun anAccountLockedByAnotherTransactionIsSkippedNotDeleted() {
        val account = account(daysSinceLogin = 800)
        requireNotNull(source).connection.use { other ->
            other.autoCommit = false
            other.createStatement().use { it.execute("SELECT 1 FROM accounts WHERE id = '$account' FOR UPDATE") }
            RetentionCleanup.pruneBatch(db)
            assertTrue(exists(account), "a linking or recovery transaction holding the row wins")
            other.rollback()
        }
        RetentionCleanup.pruneBatch(db)
        assertFalse(exists(account), "once released, the old orphan is deleted")
    }

    @Test
    fun archivedMembersAreErasedTwentyFourMonthsAfterArchivingWithAnAuditEvent() {
        fun archived(monthsAgo: Int, days: Int = 1): UUID {
            val id = UUID.randomUUID()
            members += id
            db.execute(
                """INSERT INTO members (id, first_name, last_name, date_of_birth, archived_at)
                   VALUES (?, 'Retention', 'Archived', DATE '2012-01-01', now() - make_interval(months => ?, days => ?))""",
                id, monthsAgo, days)
            return id
        }
        val old = List(3) { archived(24) } // 24 months and a day: past retention
        val recent = archived(24, days = -1) // a day inside 24 months
        val active = UUID.randomUUID().also {
            members += it
            db.insertMember(it, "Retention", "Active", "DATE '2012-01-01'")
        }
        fun present(id: UUID) = db.fetchCount(DSL.table("members"), DSL.field("id").eq(id)) == 1

        assertEquals(2, RetentionCleanup.pruneBatch(db, batchSize = 2)[RetentionCleanup.ERASED_MEMBERS], "the batch limit holds")
        assertEquals(1, RetentionCleanup.pruneBatch(db, batchSize = 2)[RetentionCleanup.ERASED_MEMBERS])
        assertEquals(0, RetentionCleanup.pruneBatch(db, batchSize = 2)[RetentionCleanup.ERASED_MEMBERS])
        assertTrue(old.none(::present), "every member archived over 24 months ago is erased")
        assertTrue(present(recent), "an archive inside 24 months stays")
        assertTrue(present(active), "an active member is never touched")
        for (id in old) {
            val events = db.fetch("SELECT actor_account_id FROM audit_events WHERE event_type = 'MEMBER_ERASED' AND target_member_id = ?", id)
            assertEquals(1, events.size, "one event per erased member")
            assertNull(events[0].get(0), "the retention job is not a browser-session actor")
        }
        assertEquals(0, db.fetchCount(DSL.table("audit_events"),
            DSL.field("event_type").eq("MEMBER_ERASED").and(DSL.field("target_member_id").`in`(listOf(recent, active)))))
        db.execute("DELETE FROM audit_events WHERE target_member_id = ANY(?::uuid[])", old.toTypedArray())
    }

    @Test
    fun clubRecordsExpireAsTheControllerDecided() {
        // Controller decision C10 (2026-11-20): attendance 12 months after the event, events 24 months, fee periods
        // 24 months after the due date, announcements 6 months after show-until. Each just past and just inside.
        val team = UUID.randomUUID()
        val member = UUID.randomUUID().also { members += it }
        db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Retention team ${team.toString().take(8)}")
        db.insertMember(member, "Retention", "Records", "DATE '2012-01-01'")
        db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, member)
        // days = 1: a day past the period; days = -1: a day inside it.
        fun event(monthsAgo: Int, days: Int = 1): UUID = UUID.randomUUID().also {
            db.execute(
                """INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
                   VALUES (?, ?, 'TRAINING', 'Retention', now() - make_interval(months => ?, days => ?, hours => 2),
                           now() - make_interval(months => ?, days => ?))""", it, team, monthsAgo, days, monthsAgo, days)
            db.execute("INSERT INTO event_attendance (event_id, member_id, response) VALUES (?, ?, 'YES')", it, member)
            // A volunteer shift over the same hours, with the member signed up (since OpenAPI 1.16.0).
            val shift = UUID.randomUUID()
            db.execute("""INSERT INTO event_shifts (id, event_id, title, starts_at, ends_at, needed)
                          SELECT ?, id, 'Bar', starts_at, ends_at, 1 FROM team_events WHERE id = ?""", shift, it)
            db.execute("INSERT INTO shift_volunteers (shift_id, member_id) VALUES (?, ?)", shift, member)
            // A ride on the same event (since OpenAPI 1.21.0).
            db.execute("""INSERT INTO event_rides (id, event_id, driver_member_id, direction, seats, meeting_point, departs_at)
                          SELECT gen_random_uuid(), id, ?, 'THERE', 2, 'Station', starts_at FROM team_events WHERE id = ?""", member, it)
        }
        fun period(monthsAgo: Int, days: Int = 1): UUID = UUID.randomUUID().also {
            db.execute("""INSERT INTO fee_periods (id, name, due_date, amount_cents)
                          VALUES (?, ?, (CURRENT_DATE - make_interval(months => ?, days => ?))::date, 100)""", it, "Retention $it", monthsAgo, days)
            db.execute("INSERT INTO member_fees (period_id, member_id, amount_cents) VALUES (?, ?, 100)", it, member)
        }
        fun announcement(monthsAgo: Int, days: Int = 1): UUID = UUID.randomUUID().also {
            db.execute("""INSERT INTO announcements (id, title, body, show_until)
                          VALUES (?, 'Retention', 'x', (CURRENT_DATE - make_interval(months => ?, days => ?))::date)""", it, monthsAgo, days)
        }
        val expiredEvent = event(24); val keptEvent = event(24, days = -1)
        val answerOnly = event(12); val keptAnswer = event(12, days = -1)
        val expiredPeriod = period(24); val keptPeriod = period(24, days = -1)
        val expiredNews = announcement(6); val keptNews = announcement(6, days = -1)

        // Absences (since OpenAPI 1.20.0): 12 months after their last day.
        fun absence(monthsAgo: Int, days: Int = 1): UUID = UUID.randomUUID().also {
            db.execute("""INSERT INTO member_absences (id, member_id, from_date, to_date)
                          VALUES (?, ?, (CURRENT_DATE - make_interval(months => ?, days => ?))::date - 2,
                                  (CURRENT_DATE - make_interval(months => ?, days => ?))::date)""", it, member, monthsAgo, days, monthsAgo, days)
        }
        val expiredAbsence = absence(12); val keptAbsence = absence(12, days = -1)

        // Join requests (since OpenAPI 1.22.0): 60 days after they arrived.
        fun joinRequest(daysAgo: Int): UUID = UUID.randomUUID().also {
            db.execute("""INSERT INTO join_requests (id, kind, first_name, last_name, date_of_birth, email, phone, created_at)
                          VALUES (?, 'SELF', 'Retention', 'Applicant', DATE '1990-01-01', ?, '+41000000099', now() - make_interval(days => ?))""",
                it, "retention-$it@example.invalid", daysAgo)
        }
        val expiredRequest = joinRequest(61); val keptRequest = joinRequest(59)
        fun count(table: String, column: String, id: UUID) = db.fetchCount(DSL.table(table), DSL.field(column).eq(id))

        try {
            repeat(3) { RetentionCleanup.pruneBatch(db) }
            assertEquals(0, count("team_events", "id", expiredEvent), "an event over 24 months past is deleted")
            assertEquals(1, count("team_events", "id", keptEvent))
            assertEquals(1, count("team_events", "id", answerOnly), "the event itself stays for 24 months")
            assertEquals(0, count("event_attendance", "event_id", answerOnly), "its answers go after 12 months")
            assertEquals(1, count("event_attendance", "event_id", keptAnswer))
            fun volunteers(event: UUID) = db.fetchCount(DSL.table("shift_volunteers v JOIN event_shifts s ON s.id = v.shift_id"),
                DSL.field("s.event_id").eq(event))
            assertEquals(0, volunteers(answerOnly), "sign-ups go 12 months after the shift")
            assertEquals(0, count("event_rides", "event_id", answerOnly), "rides go 12 months after the event")
            assertEquals(1, count("event_rides", "event_id", keptAnswer))
            assertEquals(1, volunteers(keptAnswer))
            assertEquals(0, count("fee_periods", "id", expiredPeriod))
            assertEquals(0, count("member_fees", "period_id", expiredPeriod), "the fees go with the period")
            assertEquals(1, count("member_fees", "period_id", keptPeriod))
            assertEquals(0, count("announcements", "id", expiredNews))
            assertEquals(1, count("announcements", "id", keptNews))
            assertEquals(0, count("member_absences", "id", expiredAbsence))
            assertEquals(1, count("member_absences", "id", keptAbsence))
            assertEquals(0, count("join_requests", "id", expiredRequest))
            assertEquals(1, count("join_requests", "id", keptRequest))
            assertEquals(1, db.fetchCount(DSL.table("members"), DSL.field("id").eq(member)), "the member is untouched")
        } finally {
            db.deleteTeams(team)
            db.execute("DELETE FROM fee_periods WHERE id IN (?, ?)", expiredPeriod, keptPeriod)
            db.execute("DELETE FROM announcements WHERE id IN (?, ?)", expiredNews, keptNews)
            db.execute("DELETE FROM join_requests WHERE id IN (?, ?)", expiredRequest, keptRequest)
        }
    }

    @Test
    fun recordedAttendanceKeepsItsEventForTenYears() {
        // Decision 111 (2026-12-14): an event with recorded actual attendance stays 10 years after it ends, with
        // the attendance; its match squad still goes after 24 months; an event without attendance still goes after
        // 24 months.
        val team = UUID.randomUUID()
        val member = UUID.randomUUID().also { members += it }
        db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Presence team ${team.toString().take(8)}")
        db.insertMember(member, "Retention", "Presence", "DATE '2012-01-01'")
        db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, member)
        fun event(monthsAgo: Int, present: Boolean): UUID = UUID.randomUUID().also {
            db.execute(
                """INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
                   VALUES (?, ?, 'MATCH', 'Retention', now() - make_interval(months => ?, days => 1, hours => 2),
                           now() - make_interval(months => ?, days => 1))""", it, team, monthsAgo, monthsAgo)
            db.execute("INSERT INTO event_squads (event_id) VALUES (?)", it)
            db.execute("INSERT INTO squad_members (event_id, member_id) VALUES (?, ?)", it, member)
            if (present) db.execute("INSERT INTO event_presence (event_id, member_id, role) VALUES (?, ?, 'PARTICIPANT')", it, member)
        }
        val keptWithPresence = event(25, present = true)
        val lastKeptMonth = event(119, present = true)
        val expiredWithPresence = event(120, present = true)
        val expiredWithout = event(25, present = false)
        val recentSquad = event(23, present = true)
        fun count(table: String, id: UUID) = db.fetchCount(DSL.table(table), DSL.field("event_id").eq(id))
        fun eventRows(id: UUID) = db.fetchCount(DSL.table("team_events"), DSL.field("id").eq(id))

        try {
            repeat(3) { RetentionCleanup.pruneBatch(db) }
            assertEquals(1, eventRows(keptWithPresence), "an event with attendance stays past 24 months")
            assertEquals(1, count("event_presence", keptWithPresence), "and its attendance with it")
            assertEquals(0, count("event_squads", keptWithPresence), "its squad still goes after 24 months")
            assertEquals(0, count("squad_members", keptWithPresence))
            assertEquals(1, eventRows(lastKeptMonth))
            assertEquals(1, count("event_presence", lastKeptMonth))
            assertEquals(0, eventRows(expiredWithPresence), "after 10 years the event goes")
            assertEquals(0, count("event_presence", expiredWithPresence), "with its attendance")
            assertEquals(0, eventRows(expiredWithout), "an event without attendance still goes after 24 months")
            assertEquals(1, count("event_squads", recentSquad), "a squad inside 24 months stays")
            assertEquals(1, db.fetchCount(DSL.table("members"), DSL.field("id").eq(member)), "the member is untouched")
        } finally {
            db.deleteTeams(team)
        }
    }

    @Test
    fun anErasedMembersAttendanceGoesAndThenItsEvent() {
        // Decision 111: the 10 years end early when the member is erased (here 24 months after archiving); a kept
        // event over 24 months old that is left without attendance goes in the same run.
        val team = UUID.randomUUID()
        val leaver = UUID.randomUUID().also { members += it }
        db.execute("INSERT INTO teams (id, name) VALUES (?, ?)", team, "Erased team ${team.toString().take(8)}")
        db.insertMember(leaver, "Retention", "Leaver", "DATE '2012-01-01'", archivedAt = "now() - INTERVAL '25 months'")
        val event = UUID.randomUUID()
        db.execute(
            """INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at)
               VALUES (?, ?, 'TRAINING', 'Retention', now() - INTERVAL '30 months 2 hours', now() - INTERVAL '30 months')""",
            event, team)
        db.execute("INSERT INTO event_presence (event_id, member_id, role) VALUES (?, ?, 'PARTICIPANT')", event, leaver)

        try {
            RetentionCleanup.pruneBatch(db)
            assertEquals(0, db.fetchCount(DSL.table("members"), DSL.field("id").eq(leaver)), "the member is erased")
            assertEquals(0, db.fetchCount(DSL.table("event_presence"), DSL.field("member_id").eq(leaver)), "with their attendance")
            assertEquals(0, db.fetchCount(DSL.table("team_events"), DSL.field("id").eq(event)), "the event, now without attendance, goes")
        } finally {
            db.execute("DELETE FROM audit_events WHERE target_member_id = ?", leaver)
            db.deleteTeams(team)
        }
    }

    @Test
    fun invitationRecordsGoThirtyDaysAfterTheyEnded() {
        // 2026-12-03: accepted, revoked or expired more than 30 days ago is deleted (with the children it names); an
        // open invitation and one that ended 29 days ago stay.
        val people = List(5) { UUID.randomUUID().also { members += it } }
        people.forEach {
            db.insertMember(it, "Retention", "Invited", "DATE '2012-01-01'")
        }
        fun invitation(member: UUID, createdDaysAgo: Int, expiresInDays: Int, usedDaysAgo: Int? = null, revokedDaysAgo: Int? = null): UUID =
            UUID.randomUUID().also {
                db.execute(
                    """INSERT INTO member_invitations (id, member_id, secret_hash, created_at, expires_at, used_at, accepted_by_account_id, revoked_at)
                       VALUES (?, ?, ?, now() - make_interval(days => ?), now() + make_interval(days => ?),
                               now() - make_interval(days => ?::int), CASE WHEN ?::int IS NULL THEN NULL ELSE gen_random_uuid() END,
                               now() - make_interval(days => ?::int))""",
                    it, member, (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", ""),
                    createdDaysAgo, expiresInDays, usedDaysAgo, usedDaysAgo, revokedDaysAgo)
            }
        val acceptedLongAgo = invitation(people[0], 40, -33, usedDaysAgo = 38)
        db.execute("INSERT INTO member_invitation_minors (invitation_id, minor_member_id) VALUES (?, ?)", acceptedLongAgo, people[4])
        val acceptedRecently = invitation(people[0], 25, 2, usedDaysAgo = 20)
        // Accepted 31 days ago but expired only 10 days ago: the acceptance, not the expiry, decides.
        val acceptedBeforeItExpired = invitation(people[1], 40, -10, usedDaysAgo = 31)
        // Expired 40 days ago but retired (revoked) only 20 days ago: the revocation counts.
        val retiredAfterItExpired = invitation(people[2], 50, -40, revokedDaysAgo = 20)
        val revokedLongAgo = invitation(people[1], 35, -28, revokedDaysAgo = 31)
        val expiredLongAgo = invitation(people[2], 38, -31)
        val expiredRecently = invitation(people[3], 36, -29)
        val open = invitation(people[4], 1, 6)
        fun present(id: UUID) = db.fetchCount(DSL.table("member_invitations"), DSL.field("id").eq(id)) == 1
        repeat(2) { RetentionCleanup.pruneBatch(db) }
        assertEquals(listOf(false, true, false, true, false, false, true, true),
            listOf(acceptedLongAgo, acceptedRecently, acceptedBeforeItExpired, retiredAfterItExpired, revokedLongAgo, expiredLongAgo,
                expiredRecently, open).map(::present))
        assertEquals(0, db.fetchCount(DSL.table("member_invitation_minors"), DSL.field("invitation_id").eq(acceptedLongAgo)))
        assertEquals(5, db.fetchCount(DSL.table("members"), DSL.field("id").`in`(people)), "the members stay")
    }

    @Test
    fun signingInRecordsTheLastLogin() {
        val id = account(daysSinceLogin = 760)
        AuthSessions(db).create(id)
        val ageSeconds = db.fetchValue("SELECT extract(epoch FROM now() - last_login_at) FROM accounts WHERE id = ?", id)
            .toString().toDouble()
        assertTrue(ageSeconds in -5.0..30.0, "last_login_at was reset to now: $ageSeconds")
        db.execute("DELETE FROM auth_sessions WHERE account_id = ?", id)
    }

    @Test
    fun aRuleThatFailsDoesNotStopTheOthers() {
        openTestDatabase().use { runtime ->
            val old = account(daysSinceLogin = 760)
            // The first rule's table is away: the orphan account of a later rule still goes.
            db.execute("ALTER TABLE audit_events RENAME TO audit_events_away")
            val log = org.slf4j.LoggerFactory.getLogger("org.openclub.api.failures") as ch.qos.logback.classic.Logger
            val lines = ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>().apply { start() }
            log.addAppender(lines)
            try {
                kotlinx.coroutines.runBlocking { RetentionCleanup.runOnce(runtime) }
            } finally {
                log.detachAppender(lines)
                db.execute("ALTER TABLE audit_events_away RENAME TO audit_events")
            }
            assertTrue(lines.list.any { it.formattedMessage.startsWith("Retention cleanup of audit events failed (unexpected error)") }, "named in the log")
            assertEquals(0, (db.fetchValue("SELECT count(*) FROM accounts WHERE id = ?", old) as Number).toInt())
        }
    }
}
