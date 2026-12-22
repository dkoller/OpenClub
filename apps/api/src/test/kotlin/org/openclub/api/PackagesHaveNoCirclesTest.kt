package org.openclub.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The packages under `org.openclub.api` never depend on each other in a circle (see "Package boundaries" in
 * `apps/api/AGENTS.md`), so each can be read and changed knowing only the ones below it. A dependency is any mention of
 * `org.openclub.api.<package>.`, which every import is. The files of the root package are left out: the HTTP helpers there
 * (`HttpAnswers.kt`, `JsonRequestBodies.kt`) serve every package, `Application.kt` uses every package to wire the routes,
 * and `PublicRoutes.kt` (`club`, `members`, `database`) and `Main.kt` (`auth`, `database`, `notifications`) use some.
 */
class PackagesHaveNoCirclesTest {
    private val root = File("src/main/kotlin/org/openclub/api")
    private val mention = Regex("""\borg\.openclub\.api\.([a-z]+)\.""")

    /** Per package, the packages it uses and one file that does. */
    private fun dependencies(): Map<String, Map<String, String>> {
        val packages = root.listFiles { file -> file.isDirectory }.orEmpty().sortedBy { it.name }
        val names = packages.map { it.name }.toSet()
        return packages.associate { directory ->
            directory.name to directory.walkTopDown().filter { it.extension == "kt" }.sortedBy { it.name }.flatMap { file ->
                mention.findAll(file.readText()).map { it.groupValues[1] to file.name }
            }.filter { (used, _) -> used in names && used != directory.name }.toList().reversed().toMap()
        }
    }

    /** The first circle found, as the packages along it with the first one repeated at the end, or null. */
    private fun circle(uses: Map<String, Set<String>>): List<String>? {
        val clear = mutableSetOf<String>()
        fun follow(path: List<String>): List<String>? {
            val here = path.last()
            return when {
                path.indexOf(here) < path.lastIndex -> path.drop(path.indexOf(here))
                here in clear -> null
                else -> uses[here].orEmpty().firstNotNullOfOrNull { follow(path + it) }.also { if (it == null) clear += here }
            }
        }
        return uses.keys.firstNotNullOfOrNull { follow(listOf(it)) }
    }

    @Test
    fun packagesDependOnEachOtherInOneDirectionOnly() {
        val uses = dependencies()
        assertTrue(uses.size >= 11 && "members" in uses.getValue("teams"), "read the packages and their imports: $uses")
        val found = circle(uses.mapValues { it.value.keys })
        val steps = found.orEmpty().zipWithNext { from, to -> "$from uses $to (${uses.getValue(from).getValue(to)})" }
        assertNull(found, "packages depend on each other in a circle: ${steps.joinToString(", ")}. Remove an unused import, " +
            "move the shared piece into the lower package, or let the upper one pass what the lower one needs.")
    }

    @Test
    fun aCircleIsFoundAndNamed() {
        assertEquals(listOf("b", "c", "b"), circle(mapOf("a" to setOf("b"), "b" to setOf("c"), "c" to setOf("b"))))
        assertNull(circle(mapOf("a" to setOf("b", "c"), "b" to setOf("c"), "c" to emptySet())))
    }
}
