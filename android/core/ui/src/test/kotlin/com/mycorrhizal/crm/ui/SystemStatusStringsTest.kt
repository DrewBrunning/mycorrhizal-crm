package com.mycorrhizal.crm.ui

import com.mycorrhizal.crm.model.MoshiProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #3903: the system status texts are the web app's `systemStatus.*`, word for word in every
 * locale. Read from the web's own locale files, so neither copy can drift unnoticed. A nested key
 * is joined with underscores: `version.buildDate` is `settings_system_status_version_build_date`.
 */
class SystemStatusStringsTest {

    private val required = listOf(
        "title",
        "overall",
        "refresh",
        "status.healthy",
        "status.degraded",
        "status.unhealthy",
        "status.ok",
        "status.not_configured",
        "version.title",
        "version.version",
        "version.commit",
        "version.buildDate",
        "version.startedAt",
        "version.uptime",
        "health.title",
        "health.facets.database",
        "health.facets.migrations",
        "health.facets.integrity_check",
        "health.facets.data_integrity",
        "health.facets.restore_drill",
        "health.facets.background_jobs",
        "migration.applied",
        "migration.latest",
        "migration.pending",
        "migration.dirty",
        "migration.dirtyYes",
        "migration.dirtyNo",
        "config.title",
        "config.validationTitle",
        "config.validationPass",
        "database.sqliteVersion",
        "database.journalMode",
        "database.walBytes",
        "storage.title",
        "storage.databaseSize",
        "storage.growth30d",
        "storage.projectedFull",
        "storage.thresholdWarning",
        "storage.thresholdCritical",
        "storage.images",
        "storage.imagesTotal",
        "storage.imagesActivity",
        "storage.imagesNote",
        "storage.imagesContact",
        "features.carddav",
        "features.caldav",
        "features.oidc",
        "features.email",
        "features.metrics",
        "features.db_integrity_check",
        "features.db_restore_drill",
        "feature.on",
        "feature.off",
        "update.title",
        "update.available"
    )

    /**
     * Web texts that are only compared when the app has them. The app does without:
     * the page and health-table introductions and their column headings (`description`,
     * `health.description`/`facet`/`status`/`reason`, `config.field`/`message`,
     * `storage.path`/`size`: the app shows lines, not tables); the two section titles it merges
     * into "Database & migrations"; the integrations group label (web does not show it either);
     * `storage.files`, a column heading that the app words as a plural count; and `storage.grew`,
     * because the app has a labelled row per growth window.
     */
    private val optional = listOf(
        "description",
        "health.description",
        "health.facet",
        "health.status",
        "health.reason",
        "health.facets.integrations",
        "migration.title",
        "config.field",
        "config.message",
        "config.features",
        "database.title",
        "storage.filesystem",
        "storage.usedOf",
        "storage.free",
        "storage.directories",
        "storage.path",
        "storage.size",
        "storage.files",
        "storage.approx",
        "storage.grew",
        "update.upToDate",
        "update.current",
        "update.latest",
        "update.checkedAt"
    )

    private fun androidName(webKey: String) = "settings_system_status_" +
        webKey.replace('.', '_').replace(Regex("[A-Z]")) { "_" + it.value.lowercase() }

    private fun flatten(value: Any?, key: String): Map<String, String> = when (value) {
        is Map<*, *> -> value.entries.fold(emptyMap()) { all, (name, child) ->
            all + flatten(child, if (key.isEmpty()) "$name" else "$key.$name")
        }

        else -> mapOf(key to "$value")
    }

    /** A literal percent sign has to be doubled in a formatted Android string. */
    private fun String.asAndroidFormat() = replace("%", "%%")
        .replace("{{percent}}", "%1\$d")
        .replace("{{used}}", "%1\$s")
        .replace("{{total}}", "%2\$s")
        .replace("{{bytes}}", "%1\$s")
        .replace("{{version}}", "%1\$s")

    private fun webTexts(locale: String): Map<String, String> {
        val json = File("../../../frontend/src/i18n/locales/$locale.json").readText()
        val all = MoshiProvider.get().adapter(Any::class.java).fromJson(json) as Map<*, *>
        return flatten(all["systemStatus"], "").mapValues { it.value.asAndroidFormat() }
    }

    private fun androidTexts(valuesDir: String): Map<String, String> =
        Regex("""<string name="([^"]+)"[^>]*>([\s\S]*?)</string>""")
            .findAll(File("src/main/res/$valuesDir/strings.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].unescaped() }

    private fun String.unescaped() =
        replace("\\'", "'").replace("\\\"", "\"").replace("&amp;", "&").trim()

    private fun assertMatchesWeb(locale: String, valuesDir: String) {
        val web = webTexts(locale)
        assertEquals("a web text is not listed here", (required + optional).toSet(), web.keys)
        val android = androidTexts(valuesDir)
        val keys = required + optional.filter { androidName(it) in android }
        assertEquals(
            valuesDir,
            keys.associate { androidName(it) to web.getValue(it) },
            keys.associate { androidName(it) to android[androidName(it)] }
        )
        // Web only shows 30 days, so the other two labels follow its wording.
        listOf("7", "90").forEach { days ->
            assertEquals(
                "$valuesDir: $days days",
                web.getValue("storage.growth30d").replace("30", days),
                android[androidName("storage.growth${days}d")]
            )
        }
    }

    @Test
    fun `decision texts are present in all six locales and translated`() {
        val english = androidTexts("values")
        val extra = mapOf(
            "database_migrations_title" to "Database & migrations",
            "health_job_stuck" to "Stuck",
            "health_job_running" to "Running"
        )
        extra.forEach { (key, value) ->
            assertEquals(value, english["settings_system_status_$key"])
        }
        listOf("values-de", "values-es", "values-fr", "values-it", "values-nl").forEach { dir ->
            val texts = androidTexts(dir)
            extra.keys.forEach { key ->
                val name = "settings_system_status_$key"
                val translated = texts[name]
                assertTrue("$dir is missing $name", translated != null)
                assertTrue("$dir still has English for $name", translated != english[name])
            }
        }
    }

    @Test
    fun `the file count is a plural in all six locales`() {
        listOf("", "-de", "-es", "-fr", "-it", "-nl").forEach { suffix ->
            val xml = File("src/main/res/values$suffix/strings.xml").readText()
            val plural = Regex(
                """<plurals name="settings_system_status_storage_file_count">([\s\S]*?)</plurals>"""
            ).find(xml)?.groupValues?.get(1)
            assertTrue("values$suffix has no file count plural", plural != null)
            listOf("one", "other").forEach { quantity ->
                assertTrue(
                    "values$suffix lacks %1\$d for $quantity",
                    Regex("""quantity="$quantity">%1\${'$'}d [^<]+<""").containsMatchIn(plural!!)
                )
            }
        }
    }

    // Issue #4456: the web has the same table in locales.test.ts.
    @Test
    fun `the image storage group has its texts in all six locales`() {
        val suffixes = listOf("", "_total", "_activity", "_note", "_contact")
        val expected = mapOf(
            "values" to listOf("Images", "Total", "Activities", "Notes", "Contacts"),
            "values-de" to listOf("Bilder", "Gesamt", "Aktivitäten", "Notizen", "Kontakte"),
            "values-es" to listOf("Imágenes", "Total", "Actividades", "Notas", "Contactos"),
            "values-fr" to listOf("Images", "Total", "Activités", "Notes", "Contacts"),
            "values-it" to listOf("Immagini", "Totale", "Attività", "Note", "Contatti"),
            "values-nl" to
                listOf("Afbeeldingen", "Totaal", "Activiteiten", "Notities", "Contacten")
        )
        assertEquals(
            expected,
            expected.mapValues { (dir, _) ->
                val texts = androidTexts(dir)
                suffixes.map { texts["settings_system_status_storage_images$it"] }
            }
        )
    }

    @Test
    fun `English matches the web`() = assertMatchesWeb("en", "values")

    @Test
    fun `German matches the web`() = assertMatchesWeb("de", "values-de")

    @Test
    fun `Spanish matches the web`() = assertMatchesWeb("es", "values-es")

    @Test
    fun `French matches the web`() = assertMatchesWeb("fr", "values-fr")

    @Test
    fun `Italian matches the web`() = assertMatchesWeb("it", "values-it")

    @Test
    fun `Dutch matches the web`() = assertMatchesWeb("nl", "values-nl")
}
