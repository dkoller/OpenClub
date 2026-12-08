package org.openclub.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The same rule for tests as for production code: what every HTTP test needs (the PostgreSQL connection, fake sessions,
 * the application under test with contract checks) lives once in `support/HttpTestSupport.kt` and is not copied into
 * each class. [pending] lists the classes with their own variant that are not converted yet; it may only shrink.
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
}
