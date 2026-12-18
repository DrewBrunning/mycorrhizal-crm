package com.mycorrhizal.crm.ui

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #1770: Android has no hand-rolled "(s)" pluralization. Counts select a
 * real `<plurals>` resource so the singular and plural forms are grammatical in
 * every shipped locale (which don't all collapse to English's one/other rule).
 *
 * Rendering the resource — rather than only asserting the XML shape — is what
 * catches a translation that keeps the English plural, a missing quantity, or
 * a `0`/`1` selection regression.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PluralResourcesTest {

    private val base: Context = ApplicationProvider.getApplicationContext()

    private fun contextFor(tag: String): Context {
        val config = Configuration(base.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        }
        return base.createConfigurationContext(config)
    }

    private fun plural(context: Context, id: Int, quantity: Int): String =
        context.resources.getQuantityString(id, quantity, quantity)

    @Test
    fun `contact count renders singular and plural in all six locales`() {
        val expected = mapOf(
            "en" to ("1 contact" to "2 contacts"),
            "de" to ("1 Kontakt" to "2 Kontakte"),
            "es" to ("1 contacto" to "2 contactos"),
            "fr" to ("1 contact" to "2 contacts"),
            "it" to ("1 contatto" to "2 contatti"),
            "nl" to ("1 contact" to "2 contacten")
        )
        for ((tag, forms) in expected) {
            val ctx = contextFor(tag)
            assertEquals(
                "$tag singular",
                forms.first,
                plural(ctx, R.plurals.triage_contacts_count, 1)
            )
            assertEquals(
                "$tag plural",
                forms.second,
                plural(ctx, R.plurals.triage_contacts_count, 2)
            )
        }
    }

    @Test
    fun `days-until renders singular and a large plural in all six locales`() {
        val expected = mapOf(
            "en" to ("in 1 day" to "in 333 days"),
            "de" to ("in 1 Tag" to "in 333 Tagen"),
            "es" to ("en 1 día" to "en 333 días"),
            "fr" to ("dans 1 jour" to "dans 333 jours"),
            "it" to ("tra 1 giorno" to "tra 333 giorni"),
            "nl" to ("over 1 dag" to "over 333 dagen")
        )
        for ((tag, forms) in expected) {
            val ctx = contextFor(tag)
            assertEquals(
                "$tag singular",
                forms.first,
                plural(ctx, R.plurals.prep_upcoming_dates_in_days, 1)
            )
            assertEquals(
                "$tag plural",
                forms.second,
                plural(ctx, R.plurals.prep_upcoming_dates_in_days, 333)
            )
        }
    }

    @Test
    fun `duplicate pair count renders singular and plural in all six locales`() {
        val expected = mapOf(
            "en" to ("1 potential duplicate pair" to "2 potential duplicate pairs"),
            "de" to ("1 potenzielles Duplikatpaar" to "2 potenzielle Duplikatpaare"),
            "es" to ("1 posible pareja de duplicados" to "2 posibles parejas de duplicados"),
            "fr" to ("1 paire de doublons potentielle" to "2 paires de doublons potentielles"),
            "it" to ("1 possibile coppia di duplicati" to "2 possibili coppie di duplicati"),
            "nl" to ("1 mogelijk dubbel paar" to "2 mogelijk dubbele paren")
        )
        for ((tag, forms) in expected) {
            val ctx = contextFor(tag)
            assertEquals("$tag singular", forms.first, plural(ctx, R.plurals.duplicates_count, 1))
            assertEquals("$tag plural", forms.second, plural(ctx, R.plurals.duplicates_count, 2))
        }
    }

    @Test
    fun `converted count strings render singular and plural in all six locales`() {
        val expected = mapOf(
            "en" to ("1 note" to "2 notes"),
            "de" to ("1 Notiz" to "2 Notizen"),
            "es" to ("1 nota" to "2 notas"),
            "fr" to ("1 note" to "2 notes"),
            "it" to ("1 nota" to "2 note"),
            "nl" to ("1 notitie" to "2 notities")
        )
        for ((tag, forms) in expected) {
            val ctx = contextFor(tag)
            assertEquals("$tag singular", forms.first, plural(ctx, R.plurals.merge_count_notes, 1))
            assertEquals("$tag plural", forms.second, plural(ctx, R.plurals.merge_count_notes, 2))
        }
    }

    @Test
    fun `es fr it render the many quantity for the dashboard due-in plural`() {
        assertPlural(
            contextFor("en"),
            R.plurals.dashboard_stay_in_touch_due_in,
            1_000_000,
            "Due in 1000000 days"
        )
        assertPlural(
            contextFor("de"),
            R.plurals.dashboard_stay_in_touch_due_in,
            1_000_000,
            "In 1000000 Tagen fällig"
        )
        assertPlural(
            contextFor("es"),
            R.plurals.dashboard_stay_in_touch_due_in,
            1_000_000,
            "Vence en 1000000 días"
        )
        assertPlural(
            contextFor("fr"),
            R.plurals.dashboard_stay_in_touch_due_in,
            1_000_000,
            "À faire dans 1000000 jours"
        )
        assertPlural(
            contextFor("it"),
            R.plurals.dashboard_stay_in_touch_due_in,
            1_000_000,
            "In scadenza tra 1000000 giorni"
        )
        assertPlural(
            contextFor("nl"),
            R.plurals.dashboard_stay_in_touch_due_in,
            1_000_000,
            "Over 1000000 dagen aan de beurt"
        )
    }

    @Test
    fun `zero uses the plural form, not the singular`() {
        // French CLDR treats 0 as "one"; every other shipped locale (Dutch included) uses "other".
        // Pin each so a future quantity edit can't silently change the meaning.
        assertPlural(contextFor("en"), R.plurals.triage_contacts_count, 0, "0 contacts")
        assertPlural(contextFor("de"), R.plurals.triage_contacts_count, 0, "0 Kontakte")
        assertPlural(contextFor("es"), R.plurals.triage_contacts_count, 0, "0 contactos")
        assertPlural(contextFor("fr"), R.plurals.triage_contacts_count, 0, "0 contact")
        assertPlural(contextFor("it"), R.plurals.triage_contacts_count, 0, "0 contatti")
        assertPlural(contextFor("nl"), R.plurals.triage_contacts_count, 0, "0 contacten")
    }

    private fun assertPlural(context: Context, id: Int, quantity: Int, expected: String) {
        assertEquals(expected, plural(context, id, quantity))
    }

    /** Issue #2626: import history reads "2 skipped, 0 errors", with the noun agreeing in each locale. */
    @Test
    fun `import history counts read as plural-aware phrases in all six locales`() {
        // created, updated, skipped (1 then 2) and errors (1 then 2).
        val expected = mapOf(
            "en" to listOf(
                "1 created",
                "2 created",
                "1 skipped",
                "2 skipped",
                "1 error",
                "2 errors"
            ),
            "de" to listOf(
                "1 erstellt",
                "2 erstellt",
                "1 übersprungen",
                "2 übersprungen",
                "1 Fehler",
                "2 Fehler"
            ),
            "es" to listOf(
                "1 creado",
                "2 creados",
                "1 omitido",
                "2 omitidos",
                "1 error",
                "2 errores"
            ),
            "fr" to listOf("1 créé", "2 créés", "1 ignoré", "2 ignorés", "1 erreur", "2 erreurs"),
            "it" to listOf(
                "1 creato",
                "2 creati",
                "1 saltato",
                "2 saltati",
                "1 errore",
                "2 errori"
            ),
            "nl" to listOf(
                "1 gemaakt",
                "2 gemaakt",
                "1 overgeslagen",
                "2 overgeslagen",
                "1 fout",
                "2 fouten"
            )
        )
        for ((tag, forms) in expected) {
            val ctx = contextFor(tag)
            val actual = listOf(
                plural(ctx, R.plurals.import_history_created_count, 1),
                plural(ctx, R.plurals.import_history_created_count, 2),
                plural(ctx, R.plurals.import_history_skipped_count, 1),
                plural(ctx, R.plurals.import_history_skipped_count, 2),
                plural(ctx, R.plurals.import_history_error_count, 1),
                plural(ctx, R.plurals.import_history_error_count, 2)
            )
            assertEquals(tag, forms, actual)
        }
        assertEquals(
            "3 updated",
            plural(contextFor("en"), R.plurals.import_history_updated_count, 3)
        )
        assertEquals(
            "3 aktualisiert",
            plural(contextFor("de"), R.plurals.import_history_updated_count, 3)
        )
        assertEquals(
            "3 actualizados",
            plural(contextFor("es"), R.plurals.import_history_updated_count, 3)
        )
        // French "updated" is invariant in number: the one and many forms agree.
        assertEquals(
            plural(contextFor("fr"), R.plurals.import_history_updated_count, 3).replace("3", "1"),
            plural(contextFor("fr"), R.plurals.import_history_updated_count, 1)
        )
        assertEquals(
            "3 aggiornati",
            plural(contextFor("it"), R.plurals.import_history_updated_count, 3)
        )
        assertEquals(
            "3 bijgewerkt",
            plural(contextFor("nl"), R.plurals.import_history_updated_count, 3)
        )
    }
}
