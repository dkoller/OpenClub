package org.openclub.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Separation of concerns, enforced: route files (`*Route*.kt`, `Main.kt`, `Application.kt`) parse requests, map results to
 * status codes and write JSON. They hold no SQL, no `DSLContext`, no jOOQ and no transaction: every query and every
 * decision about data lives in a service class that a route calls with one line (see `apps/api/AGENTS.md`).
 *
 * [pending] lists the route files not converted yet. An entry must still break the rule (so the list can only shrink),
 * and a file that is not listed must not.
 */
class RouteFilesAreHttpOnlyTest {
    private val pending = setOf(
        "announcements/AnnouncementHttpRoutes.kt",
        "members/GrantHttpRoutes.kt", "members/GuardianHttpRoutes.kt", "members/MemberHttpRoutes.kt",
        "members/MemberListHttpRoutes.kt", "members/MemberRoleHttpRoutes.kt", "members/MyProfileHttpRoutes.kt",
        "teams/EventAnswerHttpRoutes.kt", "teams/RideHttpRoutes.kt", "teams/TeamEventHttpRoutes.kt",
        "teams/TeamHttpRoutes.kt", "teams/TeamMemberHttpRoutes.kt",
    )

    private val forbidden = Regex(
        """DSLContext|org\.jooq|\bDSL\.|\.transaction|\.fetch(One|Value)?\(|\.execute\(|"(SELECT|INSERT|UPDATE|DELETE|WITH) |""\"\s*(SELECT|INSERT|UPDATE|DELETE|WITH)\b""")

    private val root = File("src/main/kotlin/org/openclub/api")

    private fun routeFiles() = root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" && (it.name.contains("Route") || it.name in setOf("Main.kt", "Application.kt")) }
        .map { it.relativeTo(root).invariantSeparatorsPath to it }
        .toList()

    @Test
    fun routeFilesHoldNoDatabaseAccessExceptThePendingOnes() {
        val files = routeFiles()
        assertTrue(files.size > 25, "found the route files (${files.size})")
        val offenders = files.filter { (_, file) -> forbidden.containsMatchIn(file.readText()) }.map { it.first }.toSet()
        assertEquals(emptySet<String>(), offenders - pending, "route files with SQL, DSLContext or a transaction: move it into a service")
        assertEquals(emptySet<String>(), pending - offenders, "listed as pending but already clean: remove them from the list")
    }
}
