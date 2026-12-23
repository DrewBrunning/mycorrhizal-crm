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
 *
 * A second scan covers rings on hand-built controls: `.focusRing(` must come before the
 * `.clickable(` (or other focus-target modifier) in the chain, or the ring never draws.
 */
class FocusRingCoverageTest {

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile

    private fun File.invariantPath() = path.replace('\\', '/')

    private fun sources(): Sequence<File> = androidRoot.walkTopDown()
        .onEnter { dir -> dir.name != "build" && dir.name != ".gradle" }
        .filter {
            it.isFile && it.extension == "kt" &&
                (
                    "/src/main/kotlin/" in it.invariantPath() ||
                        "/src/debug/kotlin/" in it.invariantPath()
                    )
        }

    @Test
    fun `every focusable Material control applies focusRing`() {
        val offenders = sources()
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
    fun `focusRing comes before the modifier that makes the element focusable`() {
        val offenders = sources()
            .flatMap { file ->
                val relative = file.relativeTo(androidRoot).invariantPath()
                FocusRingScan.misordered(file.readText()).map { "$relative:$it" }
            }
            .toList()
        assertEquals(
            "focusRing() chained after clickable() never draws (${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the scan sees the app's controls`() {
        // Guards the guard: a broken walk or pattern would pass vacuously.
        val calls = sources()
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

    @Test
    fun `the order scan flags a ring after the focus target and accepts one before`() {
        val src = """
            Text("a", Modifier.clickable(onClick = { go(1) }).focusRing())
            Text("b", Modifier.focusRing().clickable(onClick = onClick))
            Text("c", Modifier.clickable { go() }.focusRing())
            Text("d", Modifier.clickable(role = Role.Button) { go() }.padding(4.dp).focusRing())
            Row(
                Modifier
                    .combinedClickable(onClick = onClick, onLongClick = { menu(1) })
                    // .focusRing() in a comment does not end the chain
                    .testTag("e")
                    .focusRing(shape)
            ) { }
            Row(
                Modifier
                    .focusRing(shape)
                    .combinedClickable(onClick = onClick)
            ) { }
            Row(Modifier.clickable(onClick = onClick)) { Box(Modifier.focusRing()) }
            Row(Modifier.toggleable(value = on, onValueChange = set).focusRing()) { }
            Row(Modifier.selectable(selected = on, onClick = set).focusRing()) { }
            Box(Modifier.focusable().focusRing())
        """.trimIndent()
        assertEquals(listOf(1, 3, 4, 7, 18, 19, 20), FocusRingScan.misordered(src))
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
    private val focusTarget = Regex(
        """\.(clickable|combinedClickable|selectable|toggleable|triStateToggleable|""" +
            """focusable|focusTarget)\b(?=\s*[({])"""
    )
    private val arguments = Regex("""[ \t]*[({]""")
    private val chained = Regex("""\s*\??\.\s*(\w+)""")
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
            val args = text.substring(open + 1, closeOf(text, open))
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

    /** The index of the bracket closing the one at [open], or the text's length. */
    private fun closeOf(text: String, open: Int): Int {
        val opening = text[open]
        val closing = if (opening == '(') ')' else '}'
        var depth = 0
        for (k in open until text.length) {
            when (text[k]) {
                opening -> depth++
                closing -> if (--depth == 0) return k
            }
        }
        return text.length
    }

    /** The names of the calls chained onto the modifier call whose name ends before [from]. */
    private fun chainAfter(text: String, from: Int): Sequence<String> = sequence {
        var i = from
        while (true) {
            // The call's own argument list and/or trailing lambda.
            var bracket = arguments.matchAt(text, i)
            while (bracket != null) {
                i = (closeOf(text, bracket.range.last) + 1).coerceAtMost(text.length)
                bracket = arguments.matchAt(text, i)
            }
            val next = chained.matchAt(text, i) ?: break
            yield(next.groupValues[1])
            i = next.range.last + 1
        }
    }

    /** Lines of focus-target modifiers that have `.focusRing(` chained after them. */
    fun misordered(source: String): List<Int> {
        val text = code(source)
        return focusTarget.findAll(text)
            .filter { m -> "focusRing" in chainAfter(text, m.range.last + 1) }
            .map { m -> text.substring(0, m.range.first).count { it == '\n' } + 1 }
            .toList()
    }

    fun missing(source: String): List<Call> =
        calls(source).filterNot { ring.containsMatchIn(it.args) }
}
