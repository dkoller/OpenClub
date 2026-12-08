package org.openclub.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The same rule for tests as for production code: what every HTTP test needs (the PostgreSQL connection, fake sessions,
 * the application under test with contract checks) and the rows every fixture needs (accounts, identities, clubs, members) lives once in `support/HttpTestSupport.kt` and is not copied into
 * each class (`support/Fixtures.kt` has the account, identity, club and member rows). The `pending` lists name the classes with
 * their own variant (extra columns, other receivers); they may only shrink.
 */
class TestHarnessIsSharedTest {
    private val pending = setOf(
        "HealthTest.kt",
        "PrivateRoutesRevocationTest.kt",
        "announcements/AnnouncementHttpTest.kt",
        "auth/SessionIdentityHttpTest.kt",
        "auth/SignInHttpTest.kt",
        "calendar/CalendarFeedHttpTest.kt",
        "club/ClubLookHttpTest.kt",
        "club/ClubSettingsHttpInputAndEscalationTest.kt",
        "club/SingleClubRoutesTest.kt",
        "database/ClubTimeZoneTest.kt",
        "database/ConnectionLimitsTest.kt",
        "fees/FeeGroupsAndPaymentsHttpTest.kt",
        "fees/FeeHttpTest.kt",
        "fees/HelperDutyHttpTest.kt",
        "fees/QrBillHttpTest.kt",
        "join/JoinRequestHttpTest.kt",
        "members/ArchivedMemberSearchHttpTest.kt",
        "members/ConcurrentLastManagerHttpTest.kt",
        "members/GrantHttpInputAndEscalationTest.kt",
        "members/GrantHttpRoutesTest.kt",
        "members/GuardianHttpTest.kt",
        "members/InvitationJourneyHttpTest.kt",
        "members/MemberDetailsAndErasureHttpTest.kt",
        "members/MemberExportHttpTest.kt",
        "members/MemberHttpInputAndEscalationTest.kt",
        "members/MemberHttpRoutesTest.kt",
        "members/MemberInvitationHttpTest.kt",
        "members/MemberListHttpTest.kt",
        "members/MemberReplaceAndReactivateHttpTest.kt",
        "members/MemberRoleHttpRoutesTest.kt",
        "members/MyProfileHttpTest.kt",
        "members/PublicMemberNamesTest.kt",
        "members/RoleHttpInputAndEscalationTest.kt",
        "notifications/EmailFailureHttpTest.kt",
        "notifications/NotificationsTest.kt",
        "notifications/PushHttpTest.kt",
        "teams/AbsenceHttpTest.kt",
        "teams/AnswerAllHttpTest.kt",
        "teams/AnswerNotesHttpTest.kt",
        "teams/BulkEventsHttpTest.kt",
        "teams/CoachMessageHttpTest.kt",
        "teams/EventPresenceHttpTest.kt",
        "teams/EventShiftHttpTest.kt",
        "teams/EventSquadHttpTest.kt",
        "teams/RideHttpTest.kt",
        "teams/TeamBulkAssignmentHttpTest.kt",
        "teams/TeamEventHttpTest.kt",
        "teams/TeamHttpInputAndEscalationTest.kt",
        "teams/TeamHttpRoutesTest.kt",
        "teams/TeamMemberHttpRoutesTest.kt",
        "venues/VenueHttpTest.kt",
    )

    private val pendingFixtures = setOf(
        "PrivateRoutesRevocationTest.kt",
        "auth/AuthRecordCleanupTest.kt",
        "auth/AuthSessionsTest.kt",
        "auth/SessionIdentityHttpTest.kt",
        "auth/VerifiedAccountsTest.kt",
        "calendar/CalendarFeedHttpTest.kt",
        "club/ClubSettingsHttpInputAndEscalationTest.kt",
        "club/FirstClubBootstrapTest.kt",
        "club/SingleClubRoutesTest.kt",
        "database/MigrationUpgradeTest.kt",
        "database/RetentionCleanupTest.kt",
        "fees/HelperDutyHttpTest.kt",
        "members/ConcurrentLastManagerHttpTest.kt",
        "members/GuardianHttpTest.kt",
        "members/MemberAccessTest.kt",
        "members/MemberRoleHttpRoutesTest.kt",
        "members/MemberSchemaTest.kt",
        "notifications/NotificationsTest.kt",
    )

    private val pendingMembers = setOf(
        "PrivateRoutesRevocationTest.kt",
        "club/SingleClubRoutesTest.kt",
        "database/MigrationUpgradeTest.kt",
        "database/RetentionCleanupTest.kt",
        "fees/FeeGroupsAndPaymentsHttpTest.kt",
        "members/ArchivedMemberSearchHttpTest.kt",
        "members/AuditEventsTest.kt",
        "members/CapabilityGrantsTest.kt",
        "members/ClubPolicyChangeTest.kt",
        "members/GrantHttpRoutesTest.kt",
        "members/GuardianHttpTest.kt",
        "members/InvitationJourneyHttpTest.kt",
        "members/MemberArchiveTest.kt",
        "members/MemberDetailsAndErasureHttpTest.kt",
        "members/MemberDetailsUpdateTest.kt",
        "members/MemberDirectoryTest.kt",
        "members/MemberExportHttpTest.kt",
        "members/MemberExportTest.kt",
        "members/MemberHttpRoutesTest.kt",
        "members/MemberInvitationsTest.kt",
        "members/MemberReplaceAndReactivateHttpTest.kt",
        "members/MemberSchemaTest.kt",
        "members/MyProfileHttpTest.kt",
        "members/PublicMemberNamesTest.kt",
        "teams/AnswerAllHttpTest.kt",
        "teams/TeamAssignmentsTest.kt",
        "teams/TeamHttpRoutesTest.kt",
        "teams/TeamMemberHttpRoutesTest.kt",
    )

    private val ownInsert = Regex("""INSERT INTO (accounts|account_identities|clubs) """)
    private val ownMemberInsert = Regex("""INSERT INTO members""")

    private val ownCopy = Regex("""object : BrowserSessionOperations|private fun app\(|System\.getenv\(\)""")

    private val root = File("src/test/kotlin/org/openclub/api")

    @Test
    fun testClassesUseTheSharedHarness() {
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" && "support" !in it.path.split('/') }
            .map { it.relativeTo(root).invariantSeparatorsPath to it }.toList()
        assertTrue(files.size > 80, "found the test files (${files.size})")
        val offenders = files.filter { (name, file) -> name != "TestHarnessIsSharedTest.kt" && ownCopy.containsMatchIn(file.readText()) }
            .map { it.first }.toSet()
        assertEquals(emptySet<String>(), offenders - pending, "own copy of the test harness: use support/HttpTestSupport.kt")
        assertEquals(emptySet<String>(), pending - offenders, "listed as pending but already converted: remove it from the list")
    }

    @Test
    fun fixtureRowsComeFromTheSharedHelpers() {
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" && "support" !in it.path.split('/') }
            .filter { it.name != "TestHarnessIsSharedTest.kt" && ownInsert.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        assertEquals(emptySet<String>(), offenders - pendingFixtures, "own account, identity or club insert: use support/Fixtures.kt")
        assertEquals(emptySet<String>(), pendingFixtures - offenders, "listed as pending but already converted: remove it from the list")
    }

    @Test
    fun memberRowsComeFromTheSharedHelper() {
        val offenders = root.walkTopDown().filter { it.isFile && it.extension == "kt" && "support" !in it.path.split('/') }
            .filter { it.name != "TestHarnessIsSharedTest.kt" && ownMemberInsert.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).invariantSeparatorsPath }.toSet()
        assertEquals(emptySet<String>(), offenders - pendingMembers, "own member insert: use insertMember in support/Fixtures.kt")
        assertEquals(emptySet<String>(), pendingMembers - offenders, "listed as pending but already converted: remove it from the list")
    }
}
