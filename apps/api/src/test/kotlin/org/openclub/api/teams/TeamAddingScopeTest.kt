package org.openclub.api.teams

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Decision 102 (OpenAPI 1.47.1, independent review 2026-12-04): a coach who runs some teams may add to them only members
 * in no team yet or in a team they also run. Otherwise they could add anyone, read the contacts a team manager sees and
 * remove them again. Club-wide MANAGE_TEAMS or EDIT_MEMBERS may add anyone.
 */
class TeamAddingScopeTest {
    @Test
    fun aTeamCoachAddsOnlyFreeMembersOrMembersOfTheirOwnTeams() {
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
            val coach = UUID.randomUUID()
            val (mine, foreign, alsoMine) = List(3) { UUID.randomUUID() }
            val (free, inForeign, inAlsoMine, secondFree) = List(4) { UUID.randomUUID() }
            val members = listOf(coach, free, inForeign, inAlsoMine, secondFree)
            val ops = TeamAssignments(db)
            fun teamOf(member: UUID): Set<UUID> =
                db.fetch("SELECT team_id FROM member_team_assignments WHERE member_id = ?", member)
                    .map { it.get(0, UUID::class.java) }.toSet()
            try {
                db.execute("INSERT INTO clubs (id, name, slug) VALUES (?, 'Synthetic', ?)", club, "adding-$club")
                db.execute("INSERT INTO accounts (id) VALUES (?)", account)
                db.execute("""INSERT INTO account_identities (id, account_id, issuer, subject)
                    VALUES (?, ?, 'https://issuer.example.invalid', ?)""", UUID.randomUUID(), account, "adding-$account")
                members.forEachIndexed { index, id ->
                    db.execute("""INSERT INTO members (id, account_id, first_name, last_name, date_of_birth, email, phone)
                        VALUES (?, ?, 'Person', ?, DATE '1990-01-01', ?, '+41000000000')""",
                        id, if (id == coach) account else null, "N$index", "adding$index-$club@example.invalid")
                }
                db.execute("INSERT INTO teams (id, name) VALUES (?, 'Mine'), (?, 'Foreign'), (?, 'Also mine')",
                    mine, foreign, alsoMine)
                db.execute("""INSERT INTO team_capability_grants (team_id, member_id, capability)
                    VALUES (?, ?, 'MANAGE_TEAMS'), (?, ?, 'MANAGE_TEAMS')""", mine, coach, alsoMine, coach)
                db.execute("INSERT INTO member_team_assignments (team_id, member_id) VALUES (?, ?), (?, ?)",
                    foreign, inForeign, alsoMine, inAlsoMine)

                assertTrue(ops.mayAdd(account, free))
                assertTrue(ops.assign(account, mine, free), "a member in no team yet")
                assertTrue(ops.assign(account, mine, inAlsoMine), "a member of another team the coach runs")
                assertFalse(ops.mayAdd(account, inForeign))
                assertFalse(ops.assign(account, mine, inForeign), "a member of a team the coach does not run")
                assertEquals(setOf(foreign), teamOf(inForeign))

                val bulk = ops.bulk(account, mine, listOf(inForeign, secondFree), null)!!
                assertEquals(1, bulk.added, "the free member is added")
                assertEquals(1, bulk.skipped, "the other team's member is skipped")
                assertEquals(setOf(foreign), teamOf(inForeign))

                // Club-wide member editing may add anyone.
                db.execute("INSERT INTO club_capability_grants (member_id, capability) VALUES (?, 'EDIT_MEMBERS')", coach)
                assertTrue(ops.mayAdd(account, inForeign))
                assertTrue(ops.assign(account, mine, inForeign))
            } finally {
                db.execute("DELETE FROM teams WHERE id IN (?, ?, ?)", mine, foreign, alsoMine)
                db.execute("DELETE FROM members WHERE id = ANY(?::uuid[])", members.toTypedArray())
                db.execute("DELETE FROM accounts WHERE id = ?", account)
                db.execute("DELETE FROM clubs WHERE id = ?", club)
            }
        }
    }
}
