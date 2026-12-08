package org.openclub.api.teams

import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteTeams
import org.openclub.api.support.insertMember
import org.openclub.api.support.insertIdentity
import org.openclub.api.support.insertClub
import org.openclub.api.support.insertAccount
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.exception.DataAccessException
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.openclub.api.members.CapabilityGrants
import org.openclub.api.members.ClubCapabilityAccess
import java.util.UUID

class ArchivedActorAuthorizationTest {
    @Test
    fun archivedLinkedActorCannotRecoverPermissionsOrManageTeam() {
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
            val actor = UUID.randomUUID()
            val recipient = UUID.randomUUID()
            val team = UUID.randomUUID()
            try {
                db.insertClub(club, "Synthetic", "archived-actor-" + club)
                db.insertAccount(account)
                db.insertIdentity(account, UUID.randomUUID().toString())
                db.insertMember(actor, "Actor", "Synthetic", "DATE '1990-01-01'", accountId = account, email = "actor@example.invalid", phone = "+41000000000", role = "ADMIN")
                db.insertMember(recipient, "Recipient", "Synthetic", "DATE '1990-01-01'", email = "recipient@example.invalid", phone = "+41000000000")
                db.execute("INSERT INTO teams (id, name) VALUES (?, 'Team')", team)
                db.execute("""INSERT INTO club_capability_grants (member_id, capability) VALUES
                    (?, 'VIEW_TEAMS'), (?, 'MANAGE_TEAMS'), (?, 'MANAGE_PERMISSIONS')""",
                    actor, actor, actor)
                val access = ClubCapabilityAccess(db)
                val ops = TeamAssignments(db)
                val manage = ClubCapabilityAccess.Capability.MANAGE_TEAMS
                val permissions = ClubCapabilityAccess.Capability.MANAGE_PERMISSIONS
                assertTrue(access.has(account, manage))
                assertTrue(access.hasForTeam(account, team, manage))
                assertEquals(1, ops.list(account).size)
                assertTrue(ops.assign(account, team, recipient))
                // Database constraints also forbid archived ADMINs and linked accounts;
                // the archival trigger independently rejects retained grants.
                assertThrows(DataAccessException::class.java) {
                    db.execute("UPDATE members SET archived_at = NOW() WHERE id = ?", actor)
                }
                db.execute("DELETE FROM club_capability_grants WHERE member_id = ?", actor)
                db.execute("""UPDATE members SET account_id = NULL, role = 'MEMBER',
                              archived_at = NOW() WHERE id = ?""", actor)
                assertFalse(access.has(account, manage))
                assertFalse(access.has(account, permissions))
                assertFalse(access.hasForTeam(account, team, manage))
                assertTrue(ops.list(account).isEmpty())
                assertNull(ops.create(account, "Denied"))
                assertFalse(ops.rename(account, team, "Denied"))
                assertFalse(ops.remove(account, team))
                assertFalse(ops.assign(account, team, recipient))
                assertFalse(ops.unassign(account, team, recipient))
                assertEquals(CapabilityGrants.Change.DENIED,
                    CapabilityGrants(db).grant(account, recipient,
                        ClubCapabilityAccess.Capability.VIEW_TEAMS,
                        CapabilityGrants.Scope.CLUB))
                assertThrows(DataAccessException::class.java) {
                    db.execute("INSERT INTO club_capability_grants VALUES (?, 'MANAGE_TEAMS')", actor)
                }
            } finally {
                db.deleteTeams(team)
                db.execute("DELETE FROM members WHERE id IN (?, ?)", actor, recipient)
                db.deleteAccounts(account)
                db.deleteClub(club)
            }
        }
    }
}
