package org.openclub.api.members

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.exception.DataAccessException
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.openclub.api.teams.TeamAssignments
import java.time.LocalDate
import java.util.UUID

class MemberArchiveTest {
    @Test
    fun archivesOrdinaryMembersEndingTheirSignInAndRevokesActiveAccessAtomically() {
        val url = System.getenv("DB_URL")
        assumeTrue(!url.isNullOrBlank(), "Requires PostgreSQL")
        HikariDataSource(HikariConfig().apply {
            jdbcUrl = url
            username = requireNotNull(System.getenv("DB_USER"))
            password = requireNotNull(System.getenv("DB_PASSWORD"))
        }).use { source ->
            Flyway.configure().dataSource(source).load().migrate()
            val db = DSL.using(source, SQLDialect.POSTGRES)
            val club = UUID.randomUUID()
            val account = UUID.randomUUID()
            val linkedAccount = UUID.randomUUID()
            val outsider = UUID.randomUUID()
            val editor = UUID.randomUUID()
            val linkedMember = UUID.randomUUID()
            val archived = UUID.randomUUID()
            val admin = UUID.randomUUID()
            val team = UUID.randomUUID()
            try {
                db.execute("INSERT INTO clubs (id, name, slug) VALUES (?, 'Synthetic', ?)",
                    club, "archive-" + club)
                db.execute("INSERT INTO accounts (id) VALUES (?), (?)", account, linkedAccount)
                db.execute("""INSERT INTO members
                    (id, account_id, first_name, last_name, date_of_birth, email, phone)
                    VALUES (?, ?, 'Editor', 'Synthetic', DATE '1990-01-01',
                            'editor@example.invalid', '+41000000000'),
                           (?, ?, 'Linked', 'Synthetic', DATE '1990-01-01',
                            'linked@example.invalid', '+41000000000')""",
                    editor, account, linkedMember, linkedAccount)
                db.execute("""INSERT INTO members
                    (id, first_name, last_name, date_of_birth, email, phone, role)
                    VALUES (?, 'Target', 'Synthetic', DATE '1990-01-01',
                            'target@example.invalid', '+41000000000', 'MEMBER'),
                           (?, 'Admin', 'Synthetic', DATE '1990-01-01',
                            'admin@example.invalid', '+41000000000', 'ADMIN')""",
                    archived, admin)
                db.execute("INSERT INTO teams (id, name) VALUES (?, 'Synthetic Team')", team)
                db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, archived)
                db.execute("""INSERT INTO club_capability_grants VALUES
                    (?, 'EDIT_MEMBERS'), (?, 'VIEW_MEMBER_DIRECTORY'),
                    (?, 'MANAGE_TEAMS'), (?, 'VIEW_TEAMS')""",
                    editor, editor, editor, archived)
                db.execute("INSERT INTO team_capability_grants VALUES (?, ?, 'VIEW_TEAMS')",
                    team, archived)

                val archive = MemberArchive(db)
                assertFalse(archive.archive(account, archived),
                    "An edit grant without a verified identity cannot archive")
                db.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                    VALUES (?, ?, 'https://issuer.example.invalid', ?)""",
                    UUID.randomUUID(), account, "archive-" + account)
                assertFalse(archive.archive(outsider, archived))
                assertFalse(archive.archive(account, admin))
                assertFalse(archive.archive(account, editor), "nobody archives themself")
                // A member who signs in is archived too (decision 94): sessions, devices and the link end with it.
                val session = UUID.randomUUID().toString().replace("-", "").repeat(2)
                db.execute("""INSERT INTO auth_sessions (session_hash, account_id, csrf_token, idle_expires_at, absolute_expires_at)
                    VALUES (?, ?, ?, CURRENT_TIMESTAMP + INTERVAL '1 hour', CURRENT_TIMESTAMP + INTERVAL '12 hours')""",
                    session, linkedAccount, "c".repeat(43))
                db.execute("INSERT INTO push_subscriptions (id, member_id, endpoint) VALUES (?, ?, ?)",
                    UUID.randomUUID(), linkedMember, "https://push.example.invalid/" + linkedMember)
                assertTrue(archive.archive(account, linkedMember))
                assertNull(db.fetchValue("SELECT account_id FROM members WHERE id = ?", linkedMember))
                assertNotNull(db.fetchValue("SELECT archived_at FROM members WHERE id = ?", linkedMember))
                assertEquals(0, db.fetchValue("SELECT COUNT(*) FROM auth_sessions WHERE account_id = ?", linkedAccount)?.toString()?.toInt())
                assertEquals(0, db.fetchValue("SELECT COUNT(*) FROM push_subscriptions WHERE member_id = ?", linkedMember)?.toString()?.toInt())
                assertEquals(listOf("ACCOUNT_UNLINKED", "MEMBER_ARCHIVED"), db.fetch(
                    "SELECT event_type FROM audit_events WHERE target_member_id = ? ORDER BY id", linkedMember)
                    .map { it.get(0, String::class.java) })
                assertNull(db.fetchValue("SELECT archived_at FROM members WHERE id = ?", archived))
                // Direct SQL cannot archive a member while grants/assignments remain.
                assertThrows(DataAccessException::class.java) {
                    db.execute("UPDATE members SET archived_at = CURRENT_TIMESTAMP WHERE id = ?", archived)
                }
                db.execute("DELETE FROM account_identities WHERE account_id = ?", account)
                assertFalse(archive.archive(account, archived),
                    "Revocation must deny archive even when the grant remains")
                db.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                    VALUES (?, ?, 'https://issuer.example.invalid', ?)""",
                    UUID.randomUUID(), account, "restored-archive-" + account)
                assertTrue(archive.archive(account, archived))
                assertFalse(archive.archive(account, archived))
                assertNotNull(db.fetchValue("SELECT archived_at FROM members WHERE id = ?", archived))
                // Bypass attempts by direct SQL are rejected even without the service.
                assertThrows(DataAccessException::class.java) {
                    db.execute("INSERT INTO club_capability_grants VALUES (?, 'VIEW_TEAMS')", archived)
                }
                assertThrows(DataAccessException::class.java) {
                    db.execute("INSERT INTO team_capability_grants VALUES (?, ?, 'VIEW_TEAMS')",
                        team, archived)
                }
                assertThrows(DataAccessException::class.java) {
                    db.execute("INSERT INTO member_team_assignments VALUES (?, ?)",
                        team, archived)
                }
                assertEquals(0, db.fetchValue(
                    "SELECT COUNT(*) FROM club_capability_grants WHERE member_id = ?", archived)?.toString()?.toInt())
                assertEquals(0, db.fetchValue(
                    "SELECT COUNT(*) FROM team_capability_grants WHERE member_id = ?", archived)?.toString()?.toInt())
                assertEquals(0, db.fetchValue(
                    "SELECT COUNT(*) FROM member_team_assignments WHERE member_id = ?", archived)?.toString()?.toInt())
                assertTrue(MemberDirectory(db).search(account, "Target").members.isEmpty())
                assertFalse(TeamAssignments(db).assign(account, team, archived))
                assertFalse(MemberDetailsUpdate(db).replace(db, account, archived,
                    MemberDetailsUpdate.Input("Changed", "Synthetic", LocalDate.of(1990, 1, 1),
                        "changed@example.invalid", "+41000000000")))
                assertEquals("Target", db.fetchValue(
                    "SELECT first_name FROM members WHERE id = ?", archived))
                assertThrows(DataAccessException::class.java) {
                    db.execute("UPDATE members SET account_id = ? WHERE id = ?", linkedAccount, archived)
                }
                assertThrows(DataAccessException::class.java) {
                    db.execute("UPDATE members SET role = 'ADMIN' WHERE id = ?", archived)
                }
                val reactivation = MemberReactivation(db)
                assertFalse(reactivation.reactivate(outsider, archived))
                db.execute("DELETE FROM account_identities WHERE account_id = ?", account)
                assertFalse(reactivation.reactivate(account, archived),
                    "Internal reactivation also requires a current identity")
                db.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                    VALUES (?, ?, 'https://issuer.example.invalid', ?)""",
                    UUID.randomUUID(), account, "reactivate-" + account)
                assertTrue(reactivation.reactivate(account, archived))
                assertFalse(reactivation.reactivate(account, archived))
                assertNull(db.fetchValue("SELECT archived_at FROM members WHERE id = ?", archived))
                assertEquals(listOf(archived),
                    MemberDirectory(db).search(account, "Target").members.map { it.id })
                assertEquals(0, db.fetchValue(
                    "SELECT COUNT(*) FROM club_capability_grants WHERE member_id = ?", archived)
                    ?.toString()?.toInt())
                assertEquals(0, db.fetchValue(
                    "SELECT COUNT(*) FROM team_capability_grants WHERE member_id = ?", archived)
                    ?.toString()?.toInt())
                assertEquals(0, db.fetchValue(
                    "SELECT COUNT(*) FROM member_team_assignments WHERE member_id = ?", archived)
                    ?.toString()?.toInt())
            } finally {
                db.execute("DELETE FROM audit_events WHERE target_member_id = ?", linkedMember)
                db.execute("DELETE FROM teams WHERE id = ?", team)
                db.execute("DELETE FROM members WHERE id IN (?, ?, ?, ?)",
                    editor, linkedMember, archived, admin)
                db.execute("DELETE FROM accounts WHERE id IN (?, ?)", account, linkedAccount)
                db.execute("DELETE FROM clubs WHERE id = ?", club)
            }
        }
    }
}
