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
 * include `onClick` (a clickable card); a display-only card is not focusable. A call written
 * with its `androidx.compose.material3.` package counts too (#4018).
 *
 * A button's ring must also have the button's shape (#4017): `buttonFocusRing()` for the default
 * pill, or `focusRing(` of the button's own `shape =` expression. The same holds for the shape
 * of a segmented button and a floating action button, and a menu item takes
 * `menuItemFocusRing()` (#4018).
 *
 * The shared components (`AccessibleIconButton`, `LabelledDropdown`, `RowAction`,
 * `RowOverflowMenu`, `BrandFab`, `DateField`, `ChipListEditor`, the theme picker) are covered
 * because they are built from these same calls.
 *
 * A second scan covers rings on hand-built controls: `.focusRing(` must come before the
 * `.clickable(` (or other focus-target modifier) in the chain, or the ring never draws. Every
 * such modifier needs one, apart from the reasoned [ALLOWED] files.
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
    fun `every hand-built focusable element applies focusRing`() {
        val offenders = sources()
            .flatMap { file ->
                val relative = file.relativeTo(androidRoot).invariantPath()
                FocusRingScan.unringed(file.readText()).map { relative to it }
            }
            .filterNot { (file, _) -> file.substringAfterLast('/') in ALLOWED }
            .map { (file, line) -> "$file:$line" }
            .toList()
        assertEquals(
            "clickable() and similar without focusRing() before it (${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `every focusable toggle rings its visible control, not its touch target`() {
        val offenders = sources()
            .flatMap { file ->
                val relative = file.relativeTo(androidRoot).invariantPath()
                FocusRingScan.oversized(file.readText()).map { "$relative:${it.line} ${it.name}(" }
            }
            .toList()
        assertEquals(
            "Toggles without focusRing(FocusRingControl.<name>) (${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the toggle scan accepts the matching control and ignores untargetable toggles`() {
        val src = """
            Switch(checked = on, onCheckedChange = set, modifier = Modifier.focusRing(CircleShape))
            Switch(checked = on, onCheckedChange = set, modifier = Modifier.focusRing(FocusRingControl.SWITCH))
            Checkbox(checked = c, onCheckedChange = set, modifier = Modifier.focusRing(FocusRingControl.SWITCH))
            Checkbox(checked = c, onCheckedChange = null, modifier = Modifier.focusRing())
            RadioButton(selected = s, onClick = null, modifier = Modifier.focusRing())
            RadioButton(selected = s, onClick = pick, modifier = Modifier.focusRing())
            Button(onClick = go, modifier = Modifier.focusRing())
        """.trimIndent()
        assertEquals(
            listOf("Switch" to 1, "Checkbox" to 3, "RadioButton" to 6),
            FocusRingScan.oversized(src).map { it.name to it.line }
        )
    }

    @Test
    fun `every control's ring has the control's shape`() {
        val offenders = sources()
            .flatMap { file ->
                val relative = file.relativeTo(androidRoot).invariantPath()
                FocusRingScan.misshapen(file.readText()).map { "$relative:${it.line} ${it.name}(" }
            }
            .toList()
        assertEquals(
            "Controls whose ring is not their shape (${offenders.size}): use " +
                "buttonFocusRing(), menuItemFocusRing() or focusRing(<the control's shape>): " +
                "$offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the shape scan wants a pill ring, or the button's own shape`() {
        val src = """
            Button(onClick = go, modifier = Modifier.buttonFocusRing()) { }
            Button(onClick = go, modifier = Modifier.focusRing()) { }
            TextButton(onClick = go, modifier = Modifier.padding(4.dp).focusRing(CircleShape)) { }
            Button(onClick = go, shape = RoundedCornerShape(12.dp), modifier = Modifier.focusRing(RoundedCornerShape(12.dp))) { }
            Button(onClick = go, shape = RoundedCornerShape(12.dp), modifier = Modifier.buttonFocusRing()) { }
            OutlinedButton(onClick = go, shape = square, modifier = Modifier.focusRing()) { }
            IconButton(onClick = go, modifier = Modifier.focusRing(CircleShape)) { }
            ElevatedButton(onClick = go, modifier = Modifier.buttonFocusRing()) { }
        """.trimIndent()
        assertEquals(
            listOf("Button" to 2, "TextButton" to 3, "Button" to 5, "OutlinedButton" to 6),
            FocusRingScan.misshapen(src).map { it.name to it.line }
        )
        assertEquals(emptyList<FocusRingScan.Call>(), FocusRingScan.missing(src))
    }

    @Test
    fun `the scan covers menu items, chips, segments, FABs, tabs, rail items and sliders`() {
        val controls = listOf(
            "DropdownMenuItem", "InputChip", "SuggestionChip", "SegmentedButton",
            "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton",
            "ExtendedFloatingActionButton", "Tab", "NavigationRailItem", "NavigationBarItem",
            "Slider"
        )
        val bare = controls.joinToString("\n") { "$it(onClick = {}) { }" }
        assertEquals(controls, FocusRingScan.missing(bare).map { it.name })
        val ringed =
            controls.joinToString("\n") { "$it(onClick = {}, modifier = Modifier.focusRing()) { }" }
        assertEquals(emptyList<FocusRingScan.Call>(), FocusRingScan.missing(ringed))
    }

    @Test
    fun `the scan sees fully qualified names`() {
        val src = """
            androidx.compose.material3.TextButton(onClick = go) { }
            androidx.compose.material3.TextButton(onClick = go, modifier = Modifier.buttonFocusRing()) { }
            androidx.compose.material3.AssistChip(onClick = go)
            other.library.TextButton(onClick = go) { }
        """.trimIndent()
        assertEquals(
            listOf("TextButton" to 1, "AssistChip" to 3),
            FocusRingScan.missing(src).map { it.name to it.line }
        )
    }

    @Test
    fun `the shape scan covers menu items, segments and FABs`() {
        val src = """
            DropdownMenuItem(text = a, onClick = go, modifier = Modifier.menuItemFocusRing())
            DropdownMenuItem(text = a, onClick = go, modifier = Modifier.focusRing())
            SegmentedButton(selected = s, onClick = go, shape = itemShape, modifier = Modifier.focusRing(itemShape, FocusRingPlacement.Inside)) { }
            SegmentedButton(selected = s, onClick = go, shape = itemShape, modifier = Modifier.focusRing()) { }
            FloatingActionButton(onClick = go, shape = CircleShape, modifier = Modifier.focusRing(CircleShape)) { }
            FloatingActionButton(onClick = go, modifier = Modifier.focusRing(CircleShape)) { }
            Button(onClick = go, shape = square, modifier = Modifier.focusRing(squarer)) { }
        """.trimIndent()
        assertEquals(
            listOf(
                "DropdownMenuItem" to 2,
                "SegmentedButton" to 4,
                "FloatingActionButton" to 6,
                "Button" to 7
            ),
            FocusRingScan.misshapen(src).map { it.name to it.line }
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
            listOf(
                "Button" to 1,
                "ElevatedButton" to 10,
                "Card" to 12,
                "Switch" to 13,
                "Checkbox" to 18
            ),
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

    @Test
    fun `the missing-ring scan reads the element's own chain`() {
        val src = """
            Text("a", Modifier.clickable { go() })
            Text("b", Modifier.focusRing().clickable { go() })
            Row(
                Modifier
                    .focusRing(shape)
                    // a comment inside the chain
                    .semantics { role = Role.Button }
                    .toggleable(value = on, onValueChange = set)
            ) { Box(Modifier.selectable(selected = on, onClick = set)) }
            Row(Modifier.then(if (on) Modifier.clickable { go() } else Modifier).focusRing()) { }
            Row(Modifier.then(if (on) Modifier.focusRing().clickable { go() } else Modifier)) { }
            Row(modifier.let { if (on) it.combinedClickable(onClick = go) else it }) { }
        """.trimIndent()
        assertEquals(listOf(1, 9, 10, 12), FocusRingScan.unringed(src))
    }

    private companion object {
        /** Files whose focus target deliberately has no ring, with the reason. */
        val ALLOWED = mapOf(
            "ScreenTitle.kt" to "a heading focused in code so TalkBack reads it; not a control"
        )
    }
}

/** Source scan behind [FocusRingCoverageTest]. */
internal object FocusRingScan {
    data class Call(val name: String, val line: Int, val args: String)

    private val names = listOf(
        "Button", "OutlinedButton", "TextButton", "FilledTonalButton", "ElevatedButton",
        "IconButton", "Card",
        "NavigationDrawerItem", "FilterChip", "AssistChip", "Switch", "Checkbox", "RadioButton",
        "DropdownMenuItem", "InputChip", "SuggestionChip", "SegmentedButton",
        "FloatingActionButton", "SmallFloatingActionButton", "LargeFloatingActionButton",
        "ExtendedFloatingActionButton", "Tab", "NavigationRailItem", "NavigationBarItem", "Slider"
    )
    private val call = Regex(
        """(?<![\w.])(?:androidx\.compose\.material3\.)?(${names.joinToString("|")})\("""
    )
    private val ring = Regex("""\.(focusRing|buttonFocusRing|menuItemFocusRing)\(""")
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

    /** The names of the calls the modifier call at [dot] (its leading `.`) is chained onto. */
    private fun chainBefore(text: String, dot: Int): Sequence<String> = sequence {
        var i = dot
        while (true) {
            i = skipSpaceBack(text, i)
            while (i > 0 && text[i - 1] in ")}") i = skipSpaceBack(text, openOf(text, i - 1))
            val end = i
            while (i > 0 && (text[i - 1].isLetterOrDigit() || text[i - 1] == '_')) i--
            if (i == end) break
            yield(text.substring(i, end))
            i = skipSpaceBack(text, i)
            if (i == 0 || text[i - 1] != '.') break
            i--
        }
    }

    private fun skipSpaceBack(text: String, from: Int): Int {
        var i = from
        while (i > 0 && text[i - 1].isWhitespace()) i--
        return i
    }

    /** The index of the bracket opening the one closed at [close], or 0. */
    private fun openOf(text: String, close: Int): Int {
        val closing = text[close]
        val opening = if (closing == ')') '(' else '{'
        var depth = 0
        for (k in close downTo 0) {
            when (text[k]) {
                closing -> depth++
                opening -> if (--depth == 0) return k
            }
        }
        return 0
    }

    /** Lines of focus-target modifiers with no `.focusRing(` earlier in their own chain. */
    fun unringed(source: String): List<Int> {
        val text = code(source)
        return focusTarget.findAll(text)
            .filter { m -> "focusRing" !in chainBefore(text, m.range.first) }
            .map { m -> text.substring(0, m.range.first).count { it == '\n' } + 1 }
            .toList()
    }

    private val toggles = mapOf(
        "Switch" to "SWITCH",
        "Checkbox" to "CHECKBOX",
        "RadioButton" to "RADIO_BUTTON"
    )

    /** A toggle with a null handler is not focusable: its row takes focus and rings. */
    private val noHandler = Regex("""\b(onCheckedChange|onClick)\s*=\s*null\b""")

    /** Focusable toggles whose ring would wrap the 48dp touch target (#4016). */
    fun oversized(source: String): List<Call> = calls(source).filter { call ->
        val control = toggles[call.name]
        control != null &&
            !noHandler.containsMatchIn(call.args) &&
            !Regex("""\.focusRing\(\s*FocusRingControl\.$control\s*\)""").containsMatchIn(call.args)
    }

    private val buttons =
        setOf("Button", "OutlinedButton", "TextButton", "FilledTonalButton", "ElevatedButton")

    /** Controls with no pill default: their ring takes the same `shape =` they are given. */
    private val shaped = setOf(
        "SegmentedButton",
        "FloatingActionButton",
        "SmallFloatingActionButton",
        "LargeFloatingActionButton",
        "ExtendedFloatingActionButton"
    )
    private val shapeArgument = Regex("""\bshape\s*=\s*([\w.]+(\([\w.]*\))?)""")

    /**
     * Ringed controls whose ring is not their shape (#4017, #4018). A button with no `shape =` is
     * a pill and takes `buttonFocusRing()`; one with its own, and every segmented or floating
     * action button, takes `focusRing(` of that same expression. A menu item takes
     * `menuItemFocusRing()`.
     */
    fun misshapen(source: String): List<Call> = calls(source).filter { call ->
        if (!ring.containsMatchIn(call.args)) return@filter false
        if (call.name == "DropdownMenuItem") return@filter ".menuItemFocusRing(" !in call.args
        if (call.name !in buttons && call.name !in shaped) return@filter false
        val shape = shapeArgument.find(call.args)?.groupValues?.get(1)
        when {
            shape != null ->
                !Regex("""\.focusRing\(\s*${Regex.escape(shape)}\s*[,)]""").containsMatchIn(
                    call.args
                )

            call.name in buttons -> ".buttonFocusRing(" !in call.args

            else -> true
        }
    }

    fun missing(source: String): List<Call> =
        calls(source).filterNot { ring.containsMatchIn(it.args) }
}
