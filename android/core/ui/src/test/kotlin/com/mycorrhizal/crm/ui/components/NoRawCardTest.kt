package com.mycorrhizal.crm.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #3109: every card goes through [AppCard] (outlined, 20dp, theme `borderWidth`), so a raw
 * Material `Card(` / `OutlinedCard(` / `ElevatedCard(` brings back the filled, borderless card
 * and skips the high-contrast border. Scans every module's `src/main/kotlin` and
 * `src/debug/kotlin` (the theme gallery shows what the app renders); `AppSurface.kt` is the one
 * file allowed to use them.
 *
 * The neutral contact model is also called `Card` (`core/model`), and `Card(...)` constructs it
 * in several view models and mappers. So a bare `Card(` only counts in a file that imports the
 * Material symbol (or `androidx.compose.material3.*`); any import of the three Material symbols,
 * or a fully-qualified call, is flagged on its own.
 */
class NoRawCardTest {

    private val wrapper = "core/ui/src/main/kotlin/com/mycorrhizal/crm/ui/components/AppSurface.kt"

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile

    private fun File.invariantPath() = path.replace('\\', '/')

    private fun sources() = androidRoot.walkTopDown()
        .onEnter { dir -> dir.name != "build" && dir.name != ".gradle" }
        .filter {
            val path = it.invariantPath()
            it.isFile && it.extension == "kt" &&
                ("/src/main/kotlin/" in path || "/src/debug/kotlin/" in path)
        }

    @Test
    fun `no raw Material card outside AppSurface kt`() {
        val offenders = sources()
            .filter { it.relativeTo(androidRoot).invariantPath() != wrapper }
            .flatMap { file ->
                val relative = file.relativeTo(androidRoot).invariantPath()
                RawCardScan.offendingLines(file.readText()).map { "$relative:$it" }
            }
            .toList()
        assertEquals(
            "Raw Material cards bypass the outlined AppCard; use AppCard " +
                "(${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    @Test
    fun `the wrapper exists and defines AppCard and AppSurface`() {
        val file = File(androidRoot, wrapper)
        assertTrue("$wrapper missing", file.exists())
        val text = file.readText()
        assertTrue("$wrapper defines AppCard", "fun AppCard(" in text)
        assertTrue("$wrapper defines AppSurface", "fun AppSurface(" in text)
        assertTrue("$wrapper defines SurfaceVariant", "enum class SurfaceVariant" in text)
    }

    @Test
    fun `the app's cards go through AppCard`() {
        // Guards the guard: the replacement happened, not a deletion or a rename around the scan.
        // 42 Material cards in src/main + 3 in the debug gallery when #3109 was filed.
        val appCard = Regex("""(?<![\w.])AppCard\(""")
        val calls = sources().sumOf { f -> appCard.findAll(f.readText()).count() }
        assertTrue("found only $calls AppCard( calls", calls >= 40)
    }

    @Test
    fun `the scan flags Material cards and spares the contact model`() {
        val material = """
            import androidx.compose.material3.Card
            import androidx.compose.material3.CardDefaults
            fun A() {
                Card(modifier = Modifier) { }
                AppCard { }
                // Card( in a comment
            }
        """.trimIndent()
        assertEquals(listOf(1, 4), RawCardScan.offendingLines(material))

        val model = """
            import com.mycorrhizal.crm.model.contact.Card
            fun map(c: Card): Card = Card(uid = c.uid)
        """.trimIndent()
        assertEquals(emptyList<Int>(), RawCardScan.offendingLines(model))

        val aliased = "import androidx.compose.material3.OutlinedCard as Boxy\n"
        assertEquals(listOf(1), RawCardScan.offendingLines(aliased))

        val qualified = "val x = @Composable { androidx.compose.material3.ElevatedCard { } }\n" +
            "val y = @Composable { androidx.compose.material3.Card(onClick = {}) { } }\n"
        assertEquals(listOf(1, 2), RawCardScan.offendingLines(qualified))

        val wildcard = """
            import androidx.compose.material3.*
            fun B() { ElevatedCard(modifier = Modifier) { } }
        """.trimIndent()
        assertEquals(listOf(2), RawCardScan.offendingLines(wildcard))
    }
}

/** Source scan behind [NoRawCardTest]; returns 1-based offending line numbers. */
internal object RawCardScan {
    private const val NAMES = "Card|OutlinedCard|ElevatedCard"
    private val import = Regex(
        """^\s*import\s+androidx\.compose\.material3\.($NAMES)(\s+as\s+\w+)?\s*$"""
    )
    private val wildcard = Regex("""^\s*import\s+androidx\.compose\.material3\.\*\s*$""")
    private val qualified = Regex("""androidx\.compose\.material3\.($NAMES)\s*[({]""")
    private val bare = Regex("""(?<![\w.])($NAMES)\(""")

    private fun isComment(line: String): Boolean {
        val code = line.trimStart()
        return code.startsWith("//") || code.startsWith("*") || code.startsWith("/*")
    }

    fun offendingLines(source: String): List<Int> {
        val lines = source.lines()
        val importsMaterialCard = lines.any { import.matches(it) || wildcard.matches(it) }
        return lines.mapIndexedNotNull { i, line ->
            val hit = !isComment(line) && (
                import.matches(line) ||
                    qualified.containsMatchIn(line) ||
                    (importsMaterialCard && bare.containsMatchIn(line))
                )
            if (hit) i + 1 else null
        }
    }
}
