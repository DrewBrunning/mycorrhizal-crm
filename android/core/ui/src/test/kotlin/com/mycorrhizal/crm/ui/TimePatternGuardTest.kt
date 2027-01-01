package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #4442: a screen that formats a time itself follows the locale or a fixed clock, not the
 * account's time format. Show an instant with `formatInstant` (`FormatInstant.kt`), or resolve
 * `LocalIs24Hour` and call `DateFormat`. A pattern that is never shown goes in [ALLOWED].
 */
class TimePatternGuardTest {

    private val androidRoot = File("../..").canonicalFile

    private fun sources(): List<File> = listOf("app", "core", "feature")
        .flatMap { File(androidRoot, it).walkTopDown().onEnter { dir -> dir.name != "build" } }
        .filter { it.extension == "kt" && "/src/main/" in it.path }
        .sortedBy { it.path }

    /** The offending lines of [file], as `path: code`. */
    private fun findings(file: File): List<String> {
        val path = file.relativeTo(androidRoot).path
        return file.readLines().map { it.trim() }
            .filterNot { it.startsWith("//") || it.startsWith("*") || it.startsWith("/*") }
            .filter { TIME_FORMATTER.containsMatchIn(it) }
            .map { "$path: $it" }
    }

    private val all by lazy {
        sources().filterNot { it.relativeTo(androidRoot).path == SHARED }.flatMap(::findings)
    }

    @Test
    fun `no source formats a time without the account's time format`() {
        assertEquals(
            "see this test's KDoc",
            emptyList<String>(),
            all.filterNot { it in ALLOWED }
        )
    }

    @Test
    fun `every allowed pattern still exists`() {
        assertEquals(emptyList<String>(), (ALLOWED.keys - all.toSet()).toList())
    }

    @Test
    fun `the scan reaches the app, the shared modules and the features`() {
        val paths = sources().map { it.relativeTo(androidRoot).path }
        assertTrue(SHARED in paths)
        assertTrue(paths.any { it.startsWith("app/") })
        val features = paths.filter { it.startsWith("feature/") }.map { it.split("/")[1] }.toSet()
        assertTrue("$features", features.size > MIN_FEATURES)
    }

    @Test
    fun `it finds times and leaves dates alone`() {
        listOf(
            "DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)",
            "DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)",
            "DateTimeFormatter.ofPattern(\"HH:mm\")",
            "DateTimeFormatter.ofPattern(\"d MMM, h:mm a\")",
            "SimpleDateFormat(\"yyyy-MM-dd'T'HH:mm:ss\")"
        ).forEach { assertTrue(it, TIME_FORMATTER.containsMatchIn(it)) }
        listOf(
            "DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)",
            "SimpleDateFormat(\"yyyy-MM-dd\", Locale.ROOT)"
        ).forEach { assertTrue(it, !TIME_FORMATTER.containsMatchIn(it)) }
    }

    private companion object {
        const val MIN_FEATURES = 10

        /** The shared formatter, whose callers pass the resolved 12/24-hour choice. */
        const val SHARED =
            "core/model/src/main/kotlin/com/mycorrhizal/crm/model/util/DateFormat.kt"

        private const val DATE_FIELD_VALUE =
            "core/model/src/main/kotlin/com/mycorrhizal/crm/model/util/DateFieldValue.kt"

        val TIME_FORMATTER =
            Regex("""\bofLocalized(DateTime|Time)\b|"[^"]*(?<![Hh])(HH?|hh?):mm[^"]*"""")

        /** `path: code` to the reason it may stay. */
        val ALLOWED = mapOf(
            "$DATE_FIELD_VALUE: private val RFC3339_OFFSET = " +
                "DateTimeFormatter.ofPattern(\"yyyy-MM-dd'T'HH:mm:ssXXX\")" to
                "the wire format of a date-time field, never shown",
            "$DATE_FIELD_VALUE: .ofPattern(if (is24Hour) \"HH:mm\" else \"h:mm a\", locale)" to
                "timeLabel, whose callers pass LocalIs24Hour"
        )
    }
}
