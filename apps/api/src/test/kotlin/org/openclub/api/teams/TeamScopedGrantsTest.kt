package org.openclub.api.teams

import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertMember
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertIdentity
import org.openclub.api.support.insertClub
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.exception.DataAccessException
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.openclub.api.members.ClubCapabilityAccess
import java.util.UUID

class TeamScopedGrantsTest {
    @Test
    fun scopedGrantRestrictsTeamReadsAndAssignmentsAndRevokesImmediately() {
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
            val coachAccount = UUID.randomUUID()
            val outsider = UUID.randomUUID()
            val coach = UUID.randomUUID()
            val player = UUID.randomUUID()
            val juniors = UUID.randomUUID()
            val adults = UUID.randomUUID()
            val access = ClubCapabilityAccess(db)
            val ops = TeamAssignments(db)
            val view = ClubCapabilityAccess.Capability.VIEW_TEAMS
            val manage = ClubCapabilityAccess.Capability.MANAGE_TEAMS
            try {
                db.insertClub(club, "Synthetic", "scoped-" + club)
                db.insertAccount(coachAccount)
                db.insertAccount(outsider)
                db.insertMember(coach, "Coach", "Example", "DATE '1990-01-01'", accountId = coachAccount, email = "coach@example.invalid", phone = "+41000000000")
                db.insertMember(player, "Player", "Example", "DATE '1990-01-01'", email = "player@example.invalid", phone = "+41000000000")
                db.execute("INSERT INTO teams (id, name) VALUES (?, 'Juniors'), (?, 'Adults')",
                    juniors, adults)

                assertFalse(access.hasForTeam(coachAccount, juniors, view))
                assertFalse(access.hasForTeam(coachAccount, juniors, manage))
                assertFalse(access.hasForTeam(outsider, juniors, view))
                assertThrows(IllegalArgumentException::class.java) {
                    access.hasForTeam(coachAccount, juniors,
                        ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS)
                }
                db.execute("""INSERT INTO team_capability_grants
                    (team_id, member_id, capability) VALUES (?, ?, 'VIEW_TEAMS')""", juniors, coach)
                assertFalse(access.hasForTeam(coachAccount, juniors, view))
                assertTrue(ops.list(coachAccount).isEmpty())
                db.insertIdentity(coachAccount, "team-scope-" + coachAccount)
                assertTrue(access.hasForTeam(coachAccount, juniors, view))
                assertFalse(access.hasForTeam(coachAccount, juniors, manage))
                assertFalse(access.hasForTeam(coachAccount, adults, view))
                assertEquals(listOf(juniors), ops.list(coachAccount).map { it.id })
                assertFalse(ops.assign(coachAccount, juniors, player))

                db.execute("""INSERT INTO team_capability_grants
                    (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')""", juniors, coach)
                assertTrue(access.hasForTeam(coachAccount, juniors, manage))
                // Scope-specific management does not grant club-wide team authority.
                assertFalse(access.has(coachAccount, manage))
                assertFalse(access.has(coachAccount, view))
                assertFalse(access.hasForTeam(coachAccount, adults, manage))
                assertTrue(ops.assign(coachAccount, juniors, player))
                assertFalse(ops.assign(coachAccount, adults, player))
                assertFalse(ops.unassign(coachAccount, adults, player))
                assertFalse(ops.rename(coachAccount, juniors, "Renamed"))
                assertFalse(ops.remove(coachAccount, juniors))
                assertNull(ops.create(coachAccount, "New team"))
                assertEquals(1, ops.list(coachAccount).single().memberCount)

                assertThrows(DataAccessException::class.java) {
                    db.execute("""INSERT INTO team_capability_grants
                        (team_id, member_id, capability)
                        VALUES (?, ?, 'MANAGE_PERMISSIONS')""", juniors, coach)
                }
                assertThrows(DataAccessException::class.java) {
                    db.execute("""INSERT INTO team_capability_grants
                        (team_id, member_id, capability)
                        VALUES (?, ?, 'MANAGE_TEAMS')""", juniors, coach)
                }
                assertThrows(DataAccessException::class.java) {
                    db.execute("""INSERT INTO team_capability_grants
                        (team_id, member_id, capability)
                        VALUES (?, ?, 'VIEW_TEAMS')""", UUID.randomUUID(), coach)
                }

                db.execute("DELETE FROM team_capability_grants WHERE team_id = ?", juniors)
                assertFalse(access.hasForTeam(coachAccount, juniors, view))
                assertFalse(ops.unassign(coachAccount, juniors, player))
                assertTrue(ops.list(coachAccount).isEmpty())

                // Club-wide read authority must not imply any team mutation authority.
                db.execute("INSERT INTO club_capability_grants VALUES (?, 'VIEW_TEAMS')", coach)
                assertTrue(access.hasForTeam(coachAccount, juniors, view))
                assertTrue(access.hasForTeam(coachAccount, adults, view))
                assertFalse(access.hasForTeam(coachAccount, juniors, manage))
                assertEquals(2, ops.list(coachAccount).size)
                assertFalse(ops.assign(coachAccount, juniors, player))
                db.execute("""DELETE FROM club_capability_grants
                    WHERE member_id = ? AND capability = 'VIEW_TEAMS'""", coach)
                assertTrue(ops.list(coachAccount).isEmpty())

                db.execute("INSERT INTO club_capability_grants VALUES (?, 'MANAGE_TEAMS')", coach)
                assertEquals(2, ops.list(coachAccount).size)
                assertTrue(ops.unassign(coachAccount, juniors, player))
                db.execute("DELETE FROM club_capability_grants WHERE member_id = ?", coach)
                assertFalse(access.hasForTeam(coachAccount, juniors, manage))
                db.execute("""INSERT INTO team_capability_grants
                    (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')""", adults, coach)
                db.execute("UPDATE members SET account_id = NULL WHERE id = ?", coach)
                assertFalse(access.hasForTeam(coachAccount, adults, manage))
                assertFalse(ops.assign(coachAccount, adults, player))
                assertTrue(ops.list(coachAccount).isEmpty())
                // Link restored: the stored scoped grant is active until the member is deleted.
                db.execute("UPDATE members SET account_id = ? WHERE id = ?", coachAccount, coach)
                assertTrue(access.hasForTeam(coachAccount, adults, manage))
                db.execute("DELETE FROM account_identities WHERE account_id = ?", coachAccount)
                assertFalse(access.hasForTeam(coachAccount, adults, manage))
                assertFalse(ops.assign(coachAccount, adults, player))
                assertTrue(ops.list(coachAccount).isEmpty())
                // Deleting the local member must cascade the grant immediately.
                db.deleteMembers(coach)
                assertEquals(0L, db.fetchValue(
                    "SELECT COUNT(*) FROM team_capability_grants WHERE member_id = ?", coach))
                assertFalse(access.hasForTeam(coachAccount, adults, manage))
                // Independently prove that deleting a team cascades its remaining grants.
                db.execute("""INSERT INTO team_capability_grants
                    (team_id, member_id, capability) VALUES (?, ?, 'VIEW_TEAMS')""", adults, player)
                assertEquals(1L, db.fetchValue(
                    "SELECT COUNT(*) FROM team_capability_grants WHERE team_id = ?", adults))
                db.deleteTeams(adults)
                assertEquals(0, db.fetchOne(
                    "SELECT COUNT(*) AS total FROM team_capability_grants"
                )?.get("total", Int::class.java))
            } finally {
                db.deleteTeams(juniors, adults)
                db.execute("DELETE FROM members WHERE id IN (?, ?)", coach, player)
                db.deleteAccounts(coachAccount, outsider)
                db.deleteClub(club)
            }
        }
    }
}
