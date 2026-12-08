package org.openclub.api.notifications

import org.openclub.api.support.deleteTeams
import org.openclub.api.support.deleteClub
import org.openclub.api.support.deleteMembers
import org.openclub.api.support.deleteAccounts
import org.openclub.api.support.insertMember
import org.openclub.api.support.ADULT_BORN
import org.openclub.api.support.CHILD_BORN
import org.openclub.api.support.insertAccount
import org.openclub.api.support.insertClub
import org.openclub.api.support.testApp
import org.openclub.api.support.openTestDatabase
import org.openclub.api.support.FakeSessions
import org.openclub.api.support.sql
import io.ktor.server.testing.ApplicationTestBuilder
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInstance
import org.openclub.api.auth.AuthCookiePolicy
import org.openclub.api.database.DatabaseRuntime
import org.openclub.api.teams.TeamEvents
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * The people and the recording mailer the notification tests share: a player, a guardian with a child, a quiet member
 * with every switch off, an unlinked one, an outsider in another team and a team manager. Each test class gets its own
 * club and starts with an empty outbox.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal abstract class NotificationsFixture {
    var database: DatabaseRuntime? = null
    val club = UUID.randomUUID()
    val origin = "http://localhost:5173"
    val csrf = "x".repeat(43)
    val cookies = AuthCookiePolicy.localDevelopment()
    val accounts = mutableMapOf<String, UUID>()
    val memberOf = mutableMapOf<String, UUID>()
    val team = UUID.randomUUID()
    val otherTeam = UUID.randomUUID()
    val kid = UUID.randomUUID()
    val notifier = Notifier(requireNotNull(MailConfig.fromEnvironment(mapOf(
        "OPENCLUB_SMTP_HOST" to "mail.example.invalid", "OPENCLUB_SMTP_USERNAME" to "u", "OPENCLUB_SMTP_PASSWORD" to "p",
        "OPENCLUB_SMTP_FROM" to "club@example.invalid"))), origin)
    val sessions = FakeSessions(accounts, csrf)

    fun <T> sql(block: (DSLContext) -> T): T = database.sql(block)
    fun <T> tx(block: (DSLContext) -> T): T = sql { db -> db.transactionResult { c -> block(DSL.using(c)) } }

    @BeforeAll
    fun fixture() {
        database = openTestDatabase()
        sql { db ->
            db.insertClub(club, "Notify Club", "notify-$club")
            db.execute("INSERT INTO teams (id, name) VALUES (?, ?), (?, ?)",
                team, "Notify A ${team.toString().take(8)}", otherTeam, "Notify B ${otherTeam.toString().take(8)}")
            // player: in the team, signed in. guardian: the kid's guardian, English. quiet: in the team, every
            // switch off. unlinked: in the team, no sign-in. outsider: other team. manager: manages the team.
            for (handle in listOf("player", "guardian", "quiet", "unlinked", "outsider", "manager", "stranger")) {
                val account = if (handle == "unlinked") null else UUID.randomUUID().also { accounts[handle] = it }
                if (account != null) {
                    db.insertAccount(account, "notify-$account")
                }
                if (handle == "stranger") continue
                memberOf[handle] = UUID.randomUUID().also {
                    db.insertMember(it, handle, "Notify", ADULT_BORN, accountId = account, email = "$handle@example.invalid", phone = "+41000000050")
                }
            }
            for (handle in listOf("player", "quiet", "unlinked")) db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, memberOf.getValue(handle))
            db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", otherTeam, memberOf.getValue("outsider"))
            db.insertMember(kid, "Kiddo", "Notify", CHILD_BORN)
            db.execute("INSERT INTO member_team_assignments VALUES (?, ?)", team, kid)
            db.execute("INSERT INTO member_guardianships (minor_member_id, guardian_member_id) VALUES (?, ?)", kid, memberOf.getValue("guardian"))
            db.execute("INSERT INTO team_capability_grants (team_id, member_id, capability) VALUES (?, ?, 'MANAGE_TEAMS')", team, memberOf.getValue("manager"))
            db.execute("INSERT INTO notification_settings (member_id, language) VALUES (?, 'en')", memberOf.getValue("guardian"))
            db.execute("""INSERT INTO notification_settings (member_id, event_changes, new_events, announcements, shift_reminders, helpers_wanted, answer_reminders)
                          VALUES (?, FALSE, FALSE, FALSE, FALSE, FALSE, FALSE)""", memberOf.getValue("quiet"))
        }
    }

    @AfterAll
    fun cleanup() {
        val db = database ?: return
        runBlocking {
            db.onDatabaseThread { tx ->
                tx.execute("DELETE FROM announcements WHERE title LIKE 'Notify%'")
                tx.deleteTeams(team, otherTeam)
                tx.deleteMembers(memberOf.values + kid)
                tx.deleteAccounts(accounts.values)
                tx.deleteClub(club)
            }
        }
        db.close()
        database = null
    }

    @BeforeEach
    fun emptyOutbox() {
        if (database != null) sql { it.execute("DELETE FROM email_outbox WHERE member_id = ANY(?::uuid[])", (memberOf.values + kid).toTypedArray()) }
    }

    /** (handle, kind, subject, body) of every queued message for this class's members, ordered by handle. */
    fun outbox(): List<List<String>> = sql { db ->
        db.fetch("SELECT member_id, kind, subject, body FROM email_outbox WHERE member_id = ANY(?::uuid[])",
            (memberOf.values + kid).toTypedArray()).map { row ->
            val handle = memberOf.entries.first { it.value == row.get(0, UUID::class.java) }.key
            listOf(handle, row.get(1).toString(), row.get(2).toString(), row.get(3).toString())
        }.sortedBy { it[0] }
    }

    val start = OffsetDateTime.now(ZoneOffset.UTC).plusDays(4).withHour(16).withMinute(0).withSecond(0).withNano(0)
    fun input(title: String) = TeamEvents.Input(TeamEvents.Kind.TRAINING, title, start, start.plusMinutes(90), "Hall 3", "Bring water")

    fun teamEvent(title: String, at: OffsetDateTime, cancelled: Boolean = false): UUID = UUID.randomUUID().also {
        sql { db -> db.execute(
            """INSERT INTO team_events (id, team_id, kind, title, starts_at, ends_at, location, cancelled)
               VALUES (?, ?, 'TRAINING', ?, ?::timestamptz, ?::timestamptz, 'Hall 3', ?)""",
            it, team, title, at.toString(), at.plusHours(2).toString(), cancelled) }
    }

    fun app(block: suspend ApplicationTestBuilder.() -> Unit) = testApp(sessions, cookies, origin, database, block, notifier)
}
