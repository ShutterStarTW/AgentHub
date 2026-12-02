package com.shutterstar.agenthub

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * A Kotlin file stays under [LIMIT] lines, and a file that was already over it never grows (split it first, then add
 * the new code). The built-in review does not enforce this, so a test does.
 */
class SourceFileSizeTest {
    private fun lineCounts(): Map<String, Int> = listOf("src/main/kotlin", "src/test/kotlin").flatMap { root ->
        Files.walk(Path.of(root)).use { stream ->
            stream.filter { it.toString().endsWith(".kt") }
                .map { it.toString().replace('\\', '/') to newlines(it) }
                .toList()
        }
    }.toMap()

    /** Counts line breaks in the raw bytes (what `wc -l` reports), so a file in another encoding cannot break the scan. */
    private fun newlines(file: Path): Int = Files.readAllBytes(file).count { it == '\n'.code.toByte() }

    @Test fun `no Kotlin file is above the line limit and no oversize file has grown`() {
        val violations = sizeViolations(lineCounts(), LIMIT, OVERSIZE)

        assertTrue(violations.isEmpty(), "Split the file before adding code to it:\n" + violations.joinToString("\n"))
    }

    @Test fun `the oversize list names only files that still exist and are still above the limit`() {
        val counts = lineCounts()

        val stale = OVERSIZE.keys.filter { (counts[it] ?: 0) <= LIMIT }

        assertTrue(stale.isEmpty(), "Remove these from OVERSIZE, they are within the limit now (or gone): $stale")
    }

    @Test fun `the scan sees the sources, so an empty result cannot come from a wrong working directory`() {
        assertTrue(lineCounts().size > 100)
    }

    @Test fun `a new file above the limit is a violation`() {
        val violations = sizeViolations(mapOf("src/main/kotlin/A.kt" to LIMIT + 1, "src/main/kotlin/B.kt" to LIMIT), LIMIT, emptyMap())

        assertEquals(listOf("src/main/kotlin/A.kt has ${LIMIT + 1} lines (limit $LIMIT)"), violations)
    }

    @Test fun `an oversize file may stay or shrink but not grow`() {
        val oversize = mapOf("src/test/kotlin/Big.kt" to 1500)

        assertTrue(sizeViolations(mapOf("src/test/kotlin/Big.kt" to 1500), LIMIT, oversize).isEmpty())
        assertTrue(sizeViolations(mapOf("src/test/kotlin/Big.kt" to 1200), LIMIT, oversize).isEmpty())
        assertEquals(
            listOf("src/test/kotlin/Big.kt has 1501 lines (limit 1500, it was already over $LIMIT)"),
            sizeViolations(mapOf("src/test/kotlin/Big.kt" to 1501), LIMIT, oversize),
        )
    }

    private fun sizeViolations(counts: Map<String, Int>, limit: Int, oversize: Map<String, Int>): List<String> =
        counts.toSortedMap().mapNotNull { (path, lines) ->
            val allowed = oversize[path]
            when {
                allowed == null && lines > limit -> "$path has $lines lines (limit $limit)"
                allowed != null && lines > allowed -> "$path has $lines lines (limit $allowed, it was already over $limit)"
                else -> null
            }
        }

    companion object {
        private const val LIMIT = 1000

        /** Files that were over [LIMIT] when the rule was introduced (2026-11-29): they may not grow. Shrink one below the limit and drop its entry. */
        private val OVERSIZE = mapOf(
            "src/test/kotlin/com/shutterstar/agenthub/environment/skills/sync/SkillSyncEngineTest.kt" to 1371,
            "src/test/kotlin/com/shutterstar/agenthub/environment/skills/ui/SkillsPanelTest.kt" to 1376,
        )
    }
}
