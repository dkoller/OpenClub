package org.openclub.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Separation of concerns, enforced: route files (`*Route*.kt`, `Main.kt`, `Application.kt`) parse requests, map results to
 * status codes and write JSON. They hold no SQL, no `DSLContext`, no jOOQ and no transaction: every query and every
 * decision about data lives in a service class that a route calls with one line (see `apps/api/AGENTS.md`).
 */
class RouteFilesAreHttpOnlyTest {
    private val forbidden = Regex(
        """DSLContext|org\.jooq|\bDSL\.|\.transaction|\.fetch(One|Value)?\(|\.execute\(|"(SELECT|INSERT|UPDATE|DELETE|WITH) |""\"\s*(SELECT|INSERT|UPDATE|DELETE|WITH)\b""")

    private val root = File("src/main/kotlin/org/openclub/api")

    private fun routeFiles() = root.walkTopDown()
        .filter { it.isFile && it.extension == "kt" && (it.name.contains("Route") || it.name in setOf("Main.kt", "Application.kt")) }
        .map { it.relativeTo(root).invariantSeparatorsPath to it }
        .toList()

    /**
     * The containers run in UTC: `LocalDate.now()` without a zone and the server's own zone (`ZoneId.systemDefault()`)
     * give the server's day, not the club's (021 FR-004). `ZonedDateTime.now(…)` is refused too, so the club's day
     * always comes from `DatabaseRuntime.today()` or `DSLContext.clubToday()`.
     */
    @Test
    fun noCodeAsksTheServerForToday() {
        val serverDay = Regex("""LocalDate(Time)?\.now\(\)|ZoneId\.systemDefault\(\)|ZonedDateTime\.now\(""")
        val offenders = root.walkTopDown().filter { it.extension == "kt" && serverDay.containsMatchIn(it.readText()) }
        assertEquals(emptyList<String>(), offenders.map { it.name }.toList(), "use DatabaseRuntime.today() or DSLContext.clubToday()")
    }

    @Test
    fun routeFilesHoldNoDatabaseAccess() {
        val files = routeFiles()
        assertTrue(files.size > 25, "found the route files (${files.size})")
        val offenders = files.filter { (_, file) -> forbidden.containsMatchIn(file.readText()) }.map { it.first }.toSet()
        assertEquals(emptySet<String>(), offenders, "route files with SQL, DSLContext or a transaction: move it into a service")
    }
}
