package com.mycorrhizal.crm.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3114 (web brand-bar parity): top app bars use `brandTopAppBarColors()`, which paints the
 * **light** palette's primary in both modes. `topAppBarColors(containerColor =
 * MaterialTheme.colorScheme.primary, ...)` paints the dark palette's pastel primary in dark mode,
 * the full-bleed bright bar web avoids. Scans every module's `src/main/kotlin`;
 * `primaryContainer` (DashboardScreen's bar) and other roles are not flagged.
 */
class BrandTopAppBarTest {

    private val helper = "core/ui/src/main/kotlin/com/mycorrhizal/crm/ui/components/BrandTopAppBarColors.kt"

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile

    private fun File.invariantPath() = path.replace('\\', '/')

    private fun mainSources() = androidRoot.walkTopDown()
        .onEnter { dir -> dir.name != "build" && dir.name != ".gradle" }
        .filter { it.isFile && it.extension == "kt" && "/src/main/kotlin/" in it.invariantPath() }

    @Test
    fun `no top app bar is painted with the mode's own primary`() {
        val offenders = mainSources().flatMap { file ->
            val relative = file.relativeTo(androidRoot).invariantPath()
            TopAppBarScan.primaryBars(file.readText()).map { "$relative:$it" }
        }.toList()
        assertEquals(
            "topAppBarColors(containerColor = MaterialTheme.colorScheme.primary) is the dark " +
                "palette's primary in dark mode; use brandTopAppBarColors() " +
                "(${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `no brand bar content is painted with the mode's own onPrimary`() {
        val offenders = mainSources().flatMap { file ->
            val relative = file.relativeTo(androidRoot).invariantPath()
            TopAppBarScan.onPrimaryInBrandBarFile(file.readText()).map { "$relative:$it" }
        }.toList()
        assertEquals(
            "colorScheme.onPrimary is the dark palette's dark ink in dark mode, 2.1:1 on the " +
                "light-primary brand bar; use LocalBrandBarColors.current.content / " +
                "contentMuted (${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `no brand bar progress indicator relies on the default colour`() {
        val offenders = mainSources().flatMap { file ->
            val relative = file.relativeTo(androidRoot).invariantPath()
            TopAppBarScan.uncolouredProgressInBrandBars(file.readText()).map { "$relative:$it" }
        }.toList()
        assertEquals(
            "a progress indicator in a brandTopAppBarColors() bar defaults to colorScheme.primary " +
                "(1:1 on the light brand bar); set color = LocalBrandBarColors.current.content " +
                "(${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the progress scan flags only uncoloured indicators inside brand bars`() {
        val src = """
            TopAppBar(
                actions = {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp))
                    CircularProgressIndicator(color = LocalBrandBarColors.current.content)
                },
                colors = brandTopAppBarColors()
            )
            Column { CircularProgressIndicator() }
            TopAppBar(actions = { LinearProgressIndicator() }, colors = other())
        """.trimIndent()
        assertEquals(listOf(3), TopAppBarScan.uncolouredProgressInBrandBars(src))
    }

    @Test
    fun `the onPrimary scan only looks at files that use the brand bar`() {
        val bar = "colors = brandTopAppBarColors()\ntint = MaterialTheme.colorScheme.onPrimary\n" +
            "// color = MaterialTheme.colorScheme.onPrimary\n" +
            "tint = MaterialTheme.colorScheme.onPrimaryContainer"
        assertEquals(listOf(2), TopAppBarScan.onPrimaryInBrandBarFile(bar))
        assertEquals(
            emptyList<Int>(),
            TopAppBarScan.onPrimaryInBrandBarFile(
                "contentColor = MaterialTheme.colorScheme.onPrimary"
            )
        )
    }

    @Test
    fun `the helper exists and the app bars use it`() {
        val file = File(androidRoot, helper)
        assertTrue("$helper missing", file.exists())
        assertTrue("fun brandTopAppBarColors(" in file.readText())
        // 73 primary bars when #3114 was filed (the issue's 74 counts DashboardScreen's
        // primaryContainer bar too). Guards the guard: the bars were replaced, not removed.
        val uses = mainSources().sumOf {
            Regex("""(?<![\w.])brandTopAppBarColors\(\)""").findAll(it.readText()).count()
        }
        assertTrue("found only $uses brandTopAppBarColors() calls", uses >= 70)
    }

    @Test
    fun `the scan flags primary and spares other roles`() {
        val src = """
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.primary,
                titleContentColor = MaterialTheme.colorScheme.onPrimary
            )
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            )
            colors = brandTopAppBarColors()
            // topAppBarColors(containerColor = MaterialTheme.colorScheme.primary)
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.primary)
        """.trimIndent()
        assertEquals(listOf(1, 10), TopAppBarScan.primaryBars(src))
    }
}

/** Finds `topAppBarColors(` calls whose arguments set `containerColor` to the plain primary. */
internal object TopAppBarScan {
    private val call = Regex("""(?<![\w.])(?:TopAppBarDefaults\.)?topAppBarColors\(""")
    private val primary =
        Regex("""\bcontainerColor\s*=\s*MaterialTheme\.colorScheme\.primary(?!\w)""")

    /** Blanks `//` line comments so commented-out code cannot match. */
    private fun code(source: String) = source.lines().joinToString("\n") { line ->
        val i = line.indexOf("//")
        if (i >= 0) line.substring(0, i) else line
    }

    private val onPrimary = Regex("""\bcolorScheme\.onPrimary(?!\w)""")
    private val brandBar = Regex("""(?<![\w.])brandTopAppBarColors\(\)""")

    /**
     * Lines using the plain `onPrimary` role in a file that paints a brand bar. Such files hold
     * only bar content (titles, search fields, in-bar spinners, Save buttons); the primary FAB
     * (`BrandFab`) is in a file without a brand bar and is unaffected.
     */
    fun onPrimaryInBrandBarFile(source: String): List<Int> {
        val text = code(source)
        if (!brandBar.containsMatchIn(text)) return emptyList()
        return text.lines().mapIndexedNotNull { i, line ->
            if (onPrimary.containsMatchIn(
                    line
                )
            ) {
                i + 1
            } else {
                null
            }
        }
    }

    private val topBarCall = Regex("""(?<![\w.])\w*TopAppBar\(""")
    private val progress = Regex("""(?<![\w.])(?:Circular|Linear)ProgressIndicator\(""")

    private fun balancedEnd(text: String, open: Int): Int {
        var depth = 0
        var end = open
        while (end < text.length) {
            when (text[end]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return end
            }
            end++
        }
        return text.length
    }

    /** Lines of progress indicators with no explicit `color =` inside a brand top bar call. */
    fun uncolouredProgressInBrandBars(source: String): List<Int> {
        val text = code(source)
        val out = mutableListOf<Int>()
        for (bar in topBarCall.findAll(text)) {
            val end = balancedEnd(text, bar.range.last)
            val body = text.substring(bar.range.last, end)
            if (!brandBar.containsMatchIn(body)) continue
            for (p in progress.findAll(body)) {
                val argsEnd = balancedEnd(body, p.range.last)
                val args = body.substring(p.range.last, argsEnd.coerceAtMost(body.length))
                if (!Regex("""\bcolor\s*=""").containsMatchIn(args)) {
                    out += text.substring(
                        0,
                        bar.range.last + p.range.first
                    ).count { it == '\n' } + 1
                }
            }
        }
        return out
    }

    fun primaryBars(source: String): List<Int> {
        val text = code(source)
        return call.findAll(text).mapNotNull { m ->
            var depth = 0
            var end = m.range.last
            while (end < text.length) {
                when (text[end]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) break
                }
                end++
            }
            val args = text.substring(m.range.last + 1, end.coerceAtMost(text.length))
            if (primary.containsMatchIn(args)) {
                text.substring(0, m.range.first).count { it == '\n' } + 1
            } else {
                null
            }
        }.toList()
    }
}
