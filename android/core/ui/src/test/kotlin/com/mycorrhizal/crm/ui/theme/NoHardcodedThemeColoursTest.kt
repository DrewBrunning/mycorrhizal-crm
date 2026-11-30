package com.mycorrhizal.crm.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3041: the web build forbids colour literals outside `src/themes/` with an
 * ESLint rule. Android has no equivalent lint, so this source scan is the
 * guard that the hand-pinned `MycorrhizalColors` palette does not come back.
 *
 * Scan every module's `src/main` Kotlin, not just `core:ui`: a feature screen
 * hard-coding a brand colour would regress theming just as surely. The two
 * exemptions are deliberate and documented here rather than silently skipped.
 */
class NoHardcodedThemeColoursTest {

    /** Generated from assets/themes; the one place hex belongs. */
    private val generatedPalette = "core/ui/src/main/kotlin/com/mycorrhizal/crm/ui/theme/GeneratedThemes.kt"

    /**
     * Nextcloud/DAV circles carry a server-provided colour *name* ("red",
     * "teal"), which is data, not a theme role. Mapping that name to a fixed
     * swatch is correct; it must not follow the user's theme.
     */
    private val dataDrivenCircleColours =
        "feature/circles/src/main/kotlin/com/mycorrhizal/crm/feature/circles/CircleTimelineFormat.kt"

    private val exemptions = setOf(generatedPalette, dataDrivenCircleColours)
    private val colourLiteral = Regex("""Color\(0x[0-9A-Fa-f]{6,8}\)""")

    private fun repoRoot(): File {
        var dir = File(".").absoluteFile.canonicalFile
        while (!File(dir, "android/settings.gradle.kts").exists()) {
            dir = dir.parentFile
                ?: error(
                    "could not find android/settings.gradle.kts above the test working directory"
                )
        }
        return dir
    }

    private fun offendingLine(relative: String, index: Int, line: String): String? =
        if (colourLiteral.containsMatchIn(line)) "$relative:${index + 1}: ${line.trim()}" else null

    @Test
    fun `main sources contain no colour literals outside the generated palette`() {
        val android = File(repoRoot(), "android")
        val srcMain = "${File.separator}src${File.separator}main${File.separator}"
        val offenders = android.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.path.contains(srcMain) }
            .mapNotNull { file ->
                val relative = file.relativeTo(android).path.replace(File.separatorChar, '/')
                if (relative in exemptions) return@mapNotNull null
                file.useLines { lines ->
                    lines.mapIndexedNotNull { index, line -> offendingLine(relative, index, line) }
                        .toList()
                }
            }
            .flatten()
            .toList()

        assertEquals(
            "Colour literals in src/main bypass the theme (exempt: $exemptions): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the generated palette really does contain the literals the guard skips`() {
        // If this stops being true the exemption is stale and should be removed.
        val generated = File(repoRoot(), "android/$generatedPalette")
        assertTrue("generated palette missing", generated.exists())
        assertTrue(generated.readText().contains("Color(0xFF"))
    }
}
