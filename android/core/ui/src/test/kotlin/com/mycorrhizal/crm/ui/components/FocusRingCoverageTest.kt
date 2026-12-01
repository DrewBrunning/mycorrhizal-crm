package com.mycorrhizal.crm.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3108: every focusable Material control in `src/main/kotlin` carries [focusRing], so a
 * hardware-keyboard, Chromebook or switch-access user can see where focus is. The scan finds
 * each call of a listed composable and fails when its argument list (the parenthesised part,
 * not a trailing content lambda) has no `.focusRing(`. `Card(` counts only when its arguments
 * include `onClick` (a clickable card); a display-only card is not focusable.
 *
 * The shared components (`AccessibleIconButton`, `LabelledDropdown`, `RowAction`,
 * `RowOverflowMenu`, `BrandFab`, `DateField`, `ChipListEditor`, the theme picker) are covered
 * because they are built from these same calls.
 */
class FocusRingCoverageTest {

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile

    private fun File.invariantPath() = path.replace('\\', '/')

    @Test
    fun `every focusable Material control applies focusRing`() {
        val offenders = androidRoot.walkTopDown()
            .onEnter { dir -> dir.name != "build" && dir.name != ".gradle" }
            .filter {
                it.isFile && it.extension == "kt" &&
                    (
                        "/src/main/kotlin/" in it.invariantPath() ||
                            "/src/debug/kotlin/" in it.invariantPath()
                        )
            }
            .flatMap { file ->
                val relative = file.relativeTo(androidRoot).invariantPath()
                FocusRingScan.missing(file.readText()).map { "$relative:${it.line} ${it.name}(" }
            }
            .toList()
        assertEquals(
            "Focusable controls without Modifier.focusRing() (${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the scan sees the app's controls`() {
        // Guards the guard: a broken walk or pattern would pass vacuously.
        val calls = androidRoot.walkTopDown()
            .onEnter { dir -> dir.name != "build" && dir.name != ".gradle" }
            .filter {
                it.isFile && it.extension == "kt" &&
                    (
                        "/src/main/kotlin/" in it.invariantPath() ||
                            "/src/debug/kotlin/" in it.invariantPath()
                        )
            }
            .sumOf { FocusRingScan.calls(it.readText()).size }
        assertTrue("found only $calls controls", calls > 300)
    }

    @Test
    fun `the scan flags missing rings and accepts present ones`() {
        val src = """
            Button(onClick = {}) { Text("a") }
            Button(onClick = {}, modifier = Modifier.focusRing()) { Text("b") }
            OutlinedButton(
                onClick = { save(listOf(1, 2)) },
                modifier = Modifier
                    .padding(4.dp)
                    .focusRing(CircleShape)
            ) { Text("c") }
            AccessibleIconButton(onClick = {}) { }
            ElevatedButton(onClick = {}) { }
            Card(modifier = Modifier.padding(4.dp)) { }
            Card(onClick = {}) { }
            Switch(checked = on, onCheckedChange = { on = it })
            // Button(onClick = {}) in a comment
            val label = "IconButton(not code)"
            val quote = '"'
            val paren = '('
            Checkbox(checked = c, onCheckedChange = null)
        """.trimIndent()
        assertEquals(
            listOf("Button" to 1, "Card" to 12, "Switch" to 13, "Checkbox" to 18),
            FocusRingScan.missing(src).map { it.name to it.line }
        )
    }
}

/** Source scan behind [FocusRingCoverageTest]. */
internal object FocusRingScan {
    data class Call(val name: String, val line: Int, val args: String)

    private val names = listOf(
        "Button", "OutlinedButton", "TextButton", "FilledTonalButton", "IconButton", "Card",
        "NavigationDrawerItem", "FilterChip", "AssistChip", "Switch", "Checkbox", "RadioButton"
    )
    private val call = Regex("""(?<![\w.])(${names.joinToString("|")})\(""")
    private val ring = Regex("""\.focusRing\(""")
    private val onClick = Regex("""\bonClick\b""")

    /** Blanks comments, string literals and char literals (keeping newlines) so they cannot match. */
    private fun code(source: String): String {
        val out = StringBuilder(source)
        var i = 0
        while (i < source.length) {
            val end = skippedEnd(source, i)
            if (end == i) {
                i++
            } else {
                for (k in i until end) if (out[k] != '\n') out[k] = ' '
                i = end
            }
        }
        return out.toString()
    }

    /** The index after a comment or literal starting at [i], or [i] when none starts there. */
    private fun skippedEnd(source: String, i: Int): Int = when {
        source.startsWith(
            "//",
            i
        ) ->
            source.indexOf('\n', i).let { if (it < 0) source.length else it }

        source.startsWith("/*", i) -> closeAfter(source, "*/", i + 2)

        source.startsWith("\"\"\"", i) -> closeAfter(source, "\"\"\"", i + 3)

        source[i] == '"' -> closeAfter(source, "\"", i + 1, escapes = true)

        // A char literal ('"', '(', '\n') must not open a string or move the paren depth.
        source[i] == '\'' -> closeAfter(source, "'", i + 1, escapes = true)

        else -> i
    }

    private fun closeAfter(
        source: String,
        close: String,
        from: Int,
        escapes: Boolean = false
    ): Int {
        var k = from
        while (k < source.length && !source.startsWith(close, k)) {
            k += if (escapes && source[k] == '\\') 2 else 1
        }
        return (k + close.length).coerceAtMost(source.length)
    }

    fun calls(source: String): List<Call> {
        val text = code(source)
        return call.findAll(text).mapNotNull { m ->
            val open = m.range.last
            var depth = 0
            var end = open
            while (end < text.length) {
                when (text[end]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) break
                }
                end++
            }
            val args = text.substring(open + 1, end.coerceAtMost(text.length))
            val name = m.groupValues[1]
            val isDefinition = text.substring(0, m.range.first).trimEnd().endsWith("fun")
            val displayOnlyCard = name == "Card" && !onClick.containsMatchIn(args)
            if (isDefinition || displayOnlyCard) {
                null
            } else {
                Call(name, text.substring(0, m.range.first).count { it == '\n' } + 1, args)
            }
        }.toList()
    }

    fun missing(source: String): List<Call> =
        calls(source).filterNot { ring.containsMatchIn(it.args) }
}
