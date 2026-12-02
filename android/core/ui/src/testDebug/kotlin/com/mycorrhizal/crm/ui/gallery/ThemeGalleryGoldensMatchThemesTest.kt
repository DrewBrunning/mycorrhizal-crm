package com.mycorrhizal.crm.ui.gallery

import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3112: the committed `theme_gallery_*` goldens are exactly [GeneratedThemes] keys x
 * {light, dark}. Roborazzi's verify only compares the goldens a test captures, so on its own it
 * would not notice a golden left behind by a removed or renamed theme; and a new theme without
 * recorded goldens should fail loudly here as well as in [ThemeGalleryScreenshotTest].
 *
 * The name format is spelled out here, not shared with the screenshot test, so a change to the
 * naming in one place fails this test.
 */
class ThemeGalleryGoldensMatchThemesTest {

    @Test
    fun `committed gallery goldens are exactly every theme in light and dark`() {
        val expected = GeneratedThemes.keys
            .flatMap { id -> listOf(goldenName(id, "light"), goldenName(id, "dark")) }
            .toSortedSet()
        val committed = GOLDEN_DIR.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.startsWith(PREFIX) }
            .map { it.name }
            .toSortedSet()

        val missing = expected - committed
        val orphaned = committed - expected
        assertTrue(
            "theme gallery goldens in ${GOLDEN_DIR.path} do not match GeneratedThemes x {light, dark}.\n" +
                "Missing (record with ./gradlew :core:ui:recordRoborazziDebug): $missing\n" +
                "Orphaned (no such theme; delete them): $orphaned",
            missing.isEmpty() && orphaned.isEmpty()
        )
    }

    private companion object {
        const val PREFIX = "theme_gallery_"

        /** `theme_gallery_<id>_<mode>.png`, the #3112 golden name. */
        fun goldenName(id: String, mode: String) = "$PREFIX${id}_$mode.png"

        /** Relative to the module directory, which is the test task's working directory. */
        val GOLDEN_DIR = File("src/test/screenshots")
    }
}
