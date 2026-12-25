package com.mycorrhizal.crm.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mirrors the frontend's `locales.test.ts`: every locale file must carry the
 * exact same key set as English (no key missing, none extra), and a locale
 * must not be left byte-identical to English in a way that suggests the whole
 * file was never translated.
 *
 * The resource files live under core/ui/src/main/res in the values folders;
 * tests resolve them relative to the module working directory.
 */
class LocalesConsistencyTest {

    private val locales = listOf(
        "values",
        "values-de",
        "values-es",
        "values-fr",
        "values-it",
        "values-nl"
    )

    private fun keysFor(valuesDir: String): Set<String> {
        val file = File("src/main/res/$valuesDir/strings.xml")
        assertTrue("Missing resource file $valuesDir/strings.xml", file.exists())
        val text = file.readText()
        return Regex("""<string name="([^"]+)"""")
            .findAll(text)
            .map { it.groupValues[1] }
            .toSet()
    }

    private fun contentFor(valuesDir: String): String =
        File("src/main/res/$valuesDir/strings.xml").readText()

    @Test
    fun `all locale files carry the exact English key set`() {
        val english = keysFor("values")
        for (locale in locales) {
            assertEquals(
                "Locale $locale must have the same keys as English",
                english,
                keysFor(locale)
            )
        }
    }

    /**
     * #2952: free-text placeholders that were copied verbatim from English in every locale.
     * Each listed key must differ from English in each non-English locale.
     */
    @Test
    fun `placeholder hints are translated in every non-English locale`() {
        fun value(dir: String, key: String): String =
            Regex("""<string name="${Regex.escape(key)}"[^>]*>([^<]*)</string>""")
                .find(contentFor(dir))?.groupValues?.get(1) ?: error("$key missing in $dir")
        for (key in listOf("activity_type_hint")) {
            val english = value("values", key)
            for (locale in locales.drop(1)) {
                assertTrue(
                    "$key is still the English text in $locale",
                    value(locale, key) != english
                )
            }
        }
    }

    /**
     * Issue #3737: the notification health/test reason strings are the UI's
     * translated vocabulary for backend reason codes, so every non-English
     * locale must actually translate them rather than carrying English text.
     */
    @Test
    fun `notification health reason strings are translated in every non-English locale`() {
        fun value(dir: String, key: String): String =
            Regex("""<string name="${Regex.escape(key)}"[^>]*>([^<]*)</string>""")
                .find(contentFor(dir))?.groupValues?.get(1) ?: error("$key missing in $dir")
        val keys = listOf(
            "notif_health_reason_auth_rejected",
            "notif_health_reason_endpoint_not_found",
            "notif_health_reason_rate_limited",
            "notif_health_reason_provider_unavailable",
            "notif_health_reason_request_rejected",
            "notif_health_reason_unreachable",
            "notif_health_reason_blocked_address",
            "notif_health_reason_not_configured",
            "notif_health_reason_unknown"
        )
        for (key in keys) {
            val english = value("values", key)
            for (locale in locales.drop(1)) {
                assertTrue(
                    "$key is still the English text in $locale",
                    value(locale, key) != english
                )
            }
        }
    }

    /** Issue #3747: the no-OIDC SSO reason is real copy in every locale, not English. */
    @Test
    fun `the no-sso reason is translated in every non-English locale`() {
        fun value(dir: String, key: String): String =
            Regex("""<string name="${Regex.escape(key)}"[^>]*>([^<]*)</string>""")
                .find(contentFor(dir))?.groupValues?.get(1) ?: error("$key missing in $dir")
        val key = "login_sso_not_configured_hint"
        val english = value("values", key)
        for (locale in locales.drop(1)) {
            val translated = value(locale, key)
            assertTrue(
                "$key is still the English text in $locale",
                translated != english
            )
        }
    }

    /** Issue #2626: English copy spells it "Organisation" and "colour" everywhere. */
    @Test
    fun `English copy uses one spelling for organisation and colour`() {
        val values = Regex("""<string name="([^"]+)"[^>]*>([^<]*)</string>""")
            .findAll(contentFor("values"))
            .associate { it.groupValues[1] to it.groupValues[2] }
        val american = Regex("""\b(organization|color)""", RegexOption.IGNORE_CASE)
        val offenders = values.filterValues { american.containsMatchIn(it) }.keys
        assertEquals(
            "American spellings in English copy: $offenders",
            emptySet<String>(),
            offenders
        )
    }

    /** Plural resource names in one values dir — the `<plurals>` half of the key set. */
    private fun pluralKeysFor(valuesDir: String): Set<String> {
        val text = contentFor(valuesDir)
        return Regex("""<plurals name="([^"]+)""")
            .findAll(text)
            .map { it.groupValues[1] }
            .toSet()
    }

    /** quantity name -> value for one plural resource, in one values dir. */
    private fun pluralQuantitiesFor(valuesDir: String, name: String): Map<String, String> {
        val text = contentFor(valuesDir)
        // Attributes after the name (e.g. tools:ignore) are allowed.
        val block = Regex("""<plurals name="${Regex.escape(name)}"[^>]*>([\s\S]*?)</plurals>""")
            .find(text)
            ?.groupValues
            ?.get(1)
            ?: error("Missing plural '$name' in $valuesDir")
        return Regex("""<item quantity="([^"]+)">([\s\S]*?)</item>""")
            .findAll(block)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `all locale files carry the exact English plural key set`() {
        val english = pluralKeysFor("values")
        for (locale in locales) {
            assertEquals(
                "Locale $locale must have the same plural keys as English",
                english,
                pluralKeysFor(locale)
            )
        }
    }

    @Test
    fun `every plural resource defines one and other in every locale`() {
        for (locale in locales) {
            for (name in pluralKeysFor(locale)) {
                val quantities = pluralQuantitiesFor(locale, name)
                assertTrue(
                    "Locale $locale plural '$name' is missing the 'one' quantity",
                    quantities.containsKey("one")
                )
                assertTrue(
                    "Locale $locale plural '$name' is missing the 'other' quantity",
                    quantities.containsKey("other")
                )
            }
        }
    }

    @Test
    fun `no locale file uses hand-rolled (s) pluralization`() {
        for (locale in locales) {
            val matches = Regex("""\(s\)""").findAll(contentFor(locale)).toList()
            assertTrue(
                "Locale $locale still contains hand-rolled '(s)' pluralization at " +
                    matches.joinToString { it.range.toString() },
                matches.isEmpty()
            )
        }
    }

    @Test
    fun `non-English locales are not byte-identical to English`() {
        val english = contentFor("values")
        for (locale in locales.drop(1)) {
            assertTrue(
                "Locale $locale must not be byte-identical to English",
                contentFor(locale) != english
            )
        }
    }

    /** key name -> its raw (unescaped) resource value, for one values dir. */
    private fun valuesFor(valuesDir: String): Map<String, String> {
        val text = contentFor(valuesDir)
        return Regex("""<string name="([^"]+)">([\s\S]*?)</string>""")
            .findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    /** The key's namespace/prefix group: everything before the first underscore. */
    private fun namespaceOf(key: String): String = key.substringBefore('_')

    @Test
    fun `notification token reentry strings name the token and never a password in every locale`() {
        val tokenWords = mapOf(
            "values" to "token",
            "values-de" to "Token",
            "values-es" to "token",
            "values-fr" to "jeton",
            "values-it" to "token",
            "values-nl" to "token"
        )
        val passwordWords = mapOf(
            "values" to "password",
            "values-de" to "Passwort",
            "values-es" to "contraseña",
            "values-fr" to "mot de passe",
            "values-it" to "password",
            "values-nl" to "wachtwoord"
        )
        val keys = listOf(
            "error_reason_integration_token_reentry_required",
            "settings_notifications_token_hint_url_changed"
        )
        for (locale in locales) {
            val values = valuesFor(locale)
            for (key in keys) {
                val text = values[key] ?: error("$locale is missing $key")
                assertTrue(
                    "$locale $key must name the token: $text",
                    text.contains(tokenWords.getValue(locale), ignoreCase = true)
                )
                assertFalse(
                    "$locale $key must not mention a password: $text",
                    text.contains(passwordWords.getValue(locale), ignoreCase = true)
                )
            }
        }
    }

    /**
     * Mirrors the frontend's `locales.test.ts` per-namespace check: a whole
     * namespace (all keys sharing the same `foo_` prefix, e.g. every
     * `settings_*` key) must not be entirely byte-identical to English in a
     * translated locale — that pattern is what an untranslated, copy-pasted
     * English block looks like (this exact bug shipped once on the frontend
     * as a 25-key untranslated block in all four non-English locales).
     *
     * This is deliberately a whole-group check, not a per-key one: individual
     * keys are allowed to legitimately match English (proper nouns, cognates,
     * format-example hints like ISO date strings) as long as at least one
     * other key in the same namespace differs. Namespaces with fewer than two
     * keys are skipped entirely for the same reason — a single-key namespace
     * matching is not evidence of anything.
     */
    @Test
    fun `no key-prefix namespace is left byte-identical to English within a locale`() {
        val english = valuesFor("values")
        val englishKeysByNamespace = english.keys.groupBy(::namespaceOf)

        for (locale in locales.drop(1)) {
            val localeValues = valuesFor(locale)
            for ((namespace, keys) in englishKeysByNamespace) {
                if (keys.size < 2) continue
                val sortedKeys = keys.sorted()
                val englishGroup = sortedKeys.map { english.getValue(it) }
                val localeGroup = sortedKeys.map {
                    localeValues[it] ?: error("Locale $locale is missing key '$it'")
                }
                assertTrue(
                    "Locale $locale: every key under the '$namespace' prefix " +
                        "($sortedKeys) is byte-identical to English — this namespace " +
                        "looks untranslated",
                    englishGroup != localeGroup
                )
            }
        }
    }

    /**
     * Issue #3876: "Link types" (synced) and "Device link actions" (this phone only) sit next to
     * each other, so no locale may keep the old name of the second or give both the same name.
     */
    @Test
    fun `link types and device link actions have distinct names in every locale`() {
        val oldNames = mapOf(
            "values" to "Custom link actions",
            "values-de" to "Benutzerdefinierte Link-Aktionen",
            "values-es" to "Acciones de enlace personalizadas",
            "values-fr" to "Actions de lien personnalisées",
            "values-it" to "Azioni link personalizzate",
            "values-nl" to "Eigen linkacties"
        )
        for (locale in locales) {
            val values = valuesFor(locale)
            val linkTypes = values["settings_link_types_title"].orEmpty()
            val deviceActions = values["custom_links_title"].orEmpty()
            assertTrue("$locale has no settings_link_types_title", linkTypes.isNotBlank())
            assertTrue("$locale has no custom_links_title", deviceActions.isNotBlank())
            assertTrue("$locale names both rows $linkTypes", linkTypes != deviceActions)
            assertTrue(
                "$locale still has the old name $deviceActions",
                deviceActions != oldNames.getValue(locale)
            )
        }
        val english = valuesFor("values")
        assertEquals("Link types", english["settings_link_types_title"])
        assertEquals("Device link actions", english["custom_links_title"])
    }
}
