package com.mycorrhizal.crm

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.8.0 regression: the release APK lost every `theme_*` string, so the
 * Settings picker showed raw ids ("high-contrast") and no descriptions. The
 * names are resolved dynamically by `ThemeCatalog`, so the resource shrinker
 * cannot see them and must be told to keep them.
 *
 * The keep file has to live in the app module: a library's `res/raw/keep.xml`
 * has the same resource name and is replaced when it is merged into the app,
 * which is why the earlier `core:ui` copy had no effect.
 */
class ThemeResourceKeepTest {

    @Test
    fun `the app keep file protects every dynamically looked-up theme string`() {
        val keep = File("src/main/res/raw/keep.xml")
        assertTrue("missing app resource keep file: ${keep.path}", keep.exists())

        val rules = keep.readText()
        assertTrue(
            "res/raw/keep.xml must keep @string/theme_* or release builds strip theme names and descriptions",
            rules.contains("@string/theme_*")
        )
    }
}
