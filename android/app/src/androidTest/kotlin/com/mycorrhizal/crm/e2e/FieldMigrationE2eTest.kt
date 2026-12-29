package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3377 / #3418: the breaking-change field migration against the real backend, mirroring the
 * web spec in #3417. A seeded string definition holds one value; editing it to multi-valued is
 * refused, the refusal offers "Migrate to a new field", the review step previews the counts, the
 * migration is confirmed and applied, and the same value is then visible under the new field on the
 * contact.
 */
@RunWith(AndroidJUnit4::class)
class FieldMigrationE2eTest : E2eBaseTest() {

    private val label = uniqueName("Migrate field")
    private val newLabel = "$label (multi)"
    private val key = "e2e_migrate_${System.nanoTime()}"
    private val newKey = "${key}_v2"
    private val value = "migration-canary-${System.nanoTime()}"
    private val given = uniqueName("Migrate")
    private val surname = "Subject"
    private val displayName = "$given $surname"

    private lateinit var definition: E2eBackend.SeedFieldDefinition
    private var contactId = 0L

    @Before
    fun seedDefinitionAndValue() {
        definition = backend.createFieldDefinition(label, key)
        contactId = createTestContact(given, surname).id
        backend.setContactFieldValues(contactId, listOf(definition.id to value))
    }

    @After
    fun removeDefinitions() {
        runCatching { backend.removeFieldDefinitionByKey(newKey) }
        runCatching { backend.removeFieldDefinitionByKey(key) }
    }

    @Test
    fun refusedShapeChangeMigratesTheValueToANewMultiField() {
        openCustomFieldsSettings()

        // Edit the seeded definition and ask for a shape change the server refuses while values
        // exist.
        waitForText(label)
        compose.onNodeWithText(label).performClick()
        // Not the "Edit Custom Field" title: it shows while the definition still loads (#4398).
        waitForText("Allow multiple values")
        compose.onNodeWithText("Allow multiple values").performScrollTo().performClick()
        clickTextWhenStable("Save")
        waitForTag("guarded-edit-refusal")

        // Follow the refusal into the migration define step; nothing is written yet.
        compose.onNodeWithTag("migrate-to-new-field").performScrollTo().performClick()
        waitForTag("migration-define-hint")
        replaceTextInField("Label", newLabel)
        clickTextWhenStable("Review migration")

        // The review previews counts and waits for the explicit confirmation.
        waitForTag("migration-preview")
        waitForText("Total values: 1. To migrate: 1. To drop: 0.")
        compose.onNodeWithTag("migration-confirm").performScrollTo().performClick()
        clickTextWhenStable("Migrate values")
        waitForTag("migration-applied")

        // Keep the old field (retiring it is a separate offer) and return to the list.
        compose.onNodeWithTag("migration-keep-old").performClick()
        waitForText(newLabel)
        waitForText(label)

        // The value now lives under the new field on the contact.
        openContactDetail()
        scrollToNodeWhenStable("contact-detail-list", hasTestTag("custom-field-group-"))
        compose.onNodeWithTag("custom-field-group-").performClick()
        waitForText(newLabel)
        waitForText(value)
    }

    // --- helpers -------------------------------------------------------------

    private fun openCustomFieldsSettings() {
        backToDrawerRoot()
        navigateViaDrawer("Settings")
        waitForText("Settings")
        openSettingsGroup("Contacts & Fields")
        clickTextWhenStable("Custom Fields")
        waitForContentDescription("New custom field")
    }

    private fun openContactDetail() {
        backToDrawerRoot()
        navigateViaDrawer("Contacts")
        searchFor(given)
        waitForText(displayName)
        compose.onNodeWithText(displayName).performClick()
        waitForContentDescription("Edit contact")
    }
}
