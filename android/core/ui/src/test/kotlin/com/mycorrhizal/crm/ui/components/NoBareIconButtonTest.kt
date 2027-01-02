package com.mycorrhizal.crm.ui.components

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #4601: a bare Material `IconButton` reports 40dp accessibility bounds, so every icon button
 * goes through [AccessibleIconButton], which is 48dp and carries the focus ring. Scans every
 * module's `src/main/kotlin` and `src/debug/kotlin`.
 */
class NoBareIconButtonTest {

    // Tests run with the module directory (android/core/ui) as the working directory.
    private val androidRoot = File("../..").canonicalFile
    private val bare = Regex("""(?<![\w.])(androidx\.compose\.material3\.)?IconButton\(""")

    @Test
    fun `no bare IconButton outside AccessibleIconButton kt`() {
        val offenders = androidRoot.walkTopDown()
            .onEnter { it.name != "build" && it.name != ".gradle" }
            .filter { file ->
                val path = file.path.replace('\\', '/')
                file.extension == "kt" && file.name != "AccessibleIconButton.kt" &&
                    ("/src/main/kotlin/" in path || "/src/debug/kotlin/" in path)
            }
            .flatMap { file ->
                file.readLines().withIndex()
                    .filter { (_, line) ->
                        val code = line.trimStart()
                        !code.startsWith("//") && !code.startsWith("*") &&
                            bare.containsMatchIn(line)
                    }
                    .map { "${file.relativeTo(androidRoot)}:${it.index + 1}" }
            }
            .toList()
        assertEquals(
            "Use AccessibleIconButton (${offenders.size}): $offenders",
            emptyList<String>(),
            offenders
        )
    }
}
