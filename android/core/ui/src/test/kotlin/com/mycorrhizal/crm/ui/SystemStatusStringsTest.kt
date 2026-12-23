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
        "health.facets.restore_drill",
        "health.facets.background_jobs",
        "migration.applied",
        "migration.latest",
        "migration.pending",
        "migration.dirty",
        "migration.dirtyYes",
        "migration.dirtyNo",
        "config.title",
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

    /** Only compared when the app has them: the ticket does not decide on these. */
    private val optional = listOf(
        "description",
        "health.description",
        "health.facet",
        "health.status",
        "health.reason",
        "health.facets.integrations",
        "migration.title",
        "config.validationTitle",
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
            "health_facets_data_integrity" to "Data integrity check",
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
