package com.mycorrhizal.crm.ui.gallery

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gallery must live only in the debug source set (release builds contain neither it nor its manifest). */
class ThemeGalleryDebugOnlyTest {
    private val module = File(".").absoluteFile.let { if (it.name == ".") it.parentFile else it }

    @Test
    fun `gallery sources exist only under src debug`() {
        val debug = File(module, "src/debug/kotlin/com/mycorrhizal/crm/ui/gallery")
        assertTrue("gallery missing from src/debug", File(debug, "ThemeGalleryScreen.kt").exists())
        assertTrue(File(debug, "ThemeGalleryActivity.kt").exists())
        val inMain = File(module, "src/main").walkTopDown().filter { it.isFile }.filter { f ->
            f.name.contains(
                "ThemeGallery"
            ) || (f.extension in setOf("kt", "xml") && f.readText().contains("ThemeGallery"))
        }.toList()
        assertEquals("gallery referenced from src/main: $inMain", emptyList<File>(), inMain)
        assertTrue(
            File(
                module,
                "src/debug/AndroidManifest.xml"
            ).readText().contains("ThemeGalleryActivity")
        )
    }
}
