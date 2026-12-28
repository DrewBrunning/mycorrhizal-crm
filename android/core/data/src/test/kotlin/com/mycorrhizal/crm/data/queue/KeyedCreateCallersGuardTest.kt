package com.mycorrhizal.crm.data.queue

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Issue #4328 (ADR 0052): a note or activity create without an `Idempotency-Key` makes a second
 * entry when it is retried after a lost answer. Every production call must pass one. The
 * interaction flusher sends through `sendQueuedCreate`, whose key is a required parameter.
 */
class KeyedCreateCallersGuardTest {

    private val androidRoot: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    private val call = Regex(
        """(\.(createNote|createUnassignedNote|createActivity)""" +
            """|\b(noteRepository|activityRepository|notes|activities)\s*\.\s*""" +
            """(create|createUnassigned))\("""
    )

    private val keyArgument = Regex("""(formKey|idempotencyKey|\bkey)\s*,?\s*$""")

    /** The text between the parenthesis at [open] and its partner. */
    private fun arguments(source: String, open: Int): String {
        var depth = 0
        for (index in open until source.length) {
            if (source[index] == '(') depth++
            if (source[index] == ')' && --depth == 0) return source.substring(open + 1, index)
        }
        return ""
    }

    @Test
    fun `every note and activity create passes a key`() {
        val calls = androidRoot.walkTopDown()
            .onEnter { it.name != "build" }
            .filter { it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }
            .flatMap { file ->
                val source = file.readLines()
                    .filterNot { COMMENT.containsMatchIn(it) }
                    .joinToString("\n")
                call.findAll(source).map { match ->
                    file.name to arguments(source, match.range.last).trim()
                }
            }
            .toList()

        assertEquals(
            emptyList<Pair<String, String>>(),
            calls.filterNot { (_, args) -> keyArgument.containsMatchIn(args) }
        )
        // The scan still sees the callers it exists for.
        assertEquals(
            setOf(
                "ActivityFormViewModel.kt",
                "ActivityRepositoryImpl.kt",
                "NoteFormViewModel.kt",
                "NoteRepositoryImpl.kt",
                "QuickCaptureFormState.kt",
                "UnsentRepositoryImpl.kt"
            ),
            calls.map { it.first }.toSet()
        )
    }

    private companion object {
        val COMMENT = Regex("""^\s*(//|\*|/\*)""")
    }
}
