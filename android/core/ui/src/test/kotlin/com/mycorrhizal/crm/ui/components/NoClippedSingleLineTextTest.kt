package com.mycorrhizal.crm.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #4605: a `Text(maxLines = 1)` with no `overflow` is cut mid-letter at large font scales or in
 * long languages. Scans every module's `src/main/kotlin`.
 */
class NoClippedSingleLineTextTest {

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile

    /** Two initials in a fixed circle: an ellipsis would replace a letter. */
    private val allowed = setOf("InitialsAvatar.kt")

    private val call = Regex("""(?<![\w.])Text\(""")

    @Test
    fun `every single-line Text says how it overflows`() {
        val offenders = androidRoot.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter {
                it.extension == "kt" && it.name !in allowed &&
                    "/src/main/kotlin/" in it.path.replace('\\', '/')
            }
            .flatMap { file ->
                val source = file.readText()
                call.findAll(source)
                    .map { it.range.last to arguments(source, it.range.last) }
                    .filter { (_, args) -> "maxLines = 1" in args && "overflow" !in args }
                    .map { (start, _) ->
                        val line = source.take(start).count { it == '\n' } + 1
                        "${file.relativeTo(androidRoot)}:$line"
                    }
            }
            .toList()
        assertEquals(
            "Text(maxLines = 1) without overflow (${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }

    private fun arguments(source: String, open: Int): String {
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return source.substring(open, i + 1)
            }
        }
        return source.substring(open)
    }
}
