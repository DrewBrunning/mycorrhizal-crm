package com.mycorrhizal.crm.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3107: every outlined text field goes through [ThemedOutlinedTextField], which draws the
 * outline at the theme's `borderWidth`/`focusRingWidth` (2dp/3dp in the high-contrast tier).
 * A raw Material `OutlinedTextField(` keeps M3's fixed 1dp/2dp, so the high-contrast theme
 * silently stops applying to that field. Scans every module's `src/main/kotlin` and `src/debug/kotlin`; the wrapper
 * itself is the one file allowed to call it.
 */
class NoRawOutlinedTextFieldTest {

    private val wrapper = "core/ui/src/main/kotlin/com/mycorrhizal/crm/ui/components/ThemedOutlinedTextField.kt"
    private val rawCall = Regex("""(?<![\w.])OutlinedTextField\(""")

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile

    private fun File.invariantPath() = path.replace('\\', '/')

    private fun mainSources() = androidRoot.walkTopDown()
        .onEnter { dir -> dir.name != "build" && dir.name != ".gradle" }
        .filter {
            val path = it.invariantPath()
            it.isFile && it.extension == "kt" &&
                ("/src/main/kotlin/" in path || "/src/debug/kotlin/" in path)
        }

    @Test
    fun `no raw OutlinedTextField call outside ThemedOutlinedTextField`() {
        val offenders = mainSources()
            .filter { it.relativeTo(androidRoot).invariantPath() != wrapper }
            .flatMap { file ->
                val relative = file.relativeTo(androidRoot).invariantPath()
                file.readLines().mapIndexedNotNull { i, line ->
                    val code = line.trimStart()
                    val isComment = code.startsWith(
                        "//"
                    ) || code.startsWith("*") || code.startsWith("/*")
                    if (!isComment && rawCall.containsMatchIn(line)) "$relative:${i + 1}" else null
                }
            }
            .toList()
        assertEquals(
            "Raw OutlinedTextField( bypasses the theme's border widths; use ThemedOutlinedTextField " +
                "(${offenders.size} calls): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the wrapper exists and is the one raw call site`() {
        // If the wrapper moves, update [wrapper]; a stale exemption would hide nothing but
        // would let the guard pass with no wrapper at all.
        val file = File(androidRoot, wrapper)
        assertTrue("$wrapper missing", file.exists())
        assertTrue(
            "$wrapper defines ThemedOutlinedTextField",
            "fun ThemedOutlinedTextField(" in file.readText()
        )
    }

    @Test
    fun `the pattern matches raw calls only`() {
        assertTrue(rawCall.containsMatchIn("    OutlinedTextField(value = v,"))
        assertTrue(rawCall.containsMatchIn("x = { OutlinedTextField("))
        listOf(
            "ThemedOutlinedTextField(value = v,",
            "AutofillOutlinedTextField(",
            "OutlinedTextFieldDefaults.colors(",
            "import androidx.compose.material3.OutlinedTextField"
        ).forEach { assertTrue(it, !rawCall.containsMatchIn(it)) }
    }
}
