package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3375 / #3418: the retired custom-field lifecycle against the real backend — seed a
 * definition and one contact value through the API, retire it in Settings, prove it leaves the
 * contact's custom-field editor (the Android equivalent of the web "contact edit form"), restore
 * it, then retire and purge it with the key typed.
 *
 * The value-seeding and cleanup go through [E2eBackend] (the same shape
 * `NotificationDeviceLifecycleTest` uses); every assertion drives the real UI.
 */
@RunWith(AndroidJUnit4::class)
class RetiredCustomFieldE2eTest : E2eBaseTest() {

    private val label = uniqueName("Retired field")
    private val key = "e2e_retired_${System.nanoTime()}"
    private val value = "retirement-canary-${System.nanoTime()}"
    private val given = uniqueName("Retire")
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
    fun removeDefinition() {
        runCatching { backend.removeFieldDefinitionByKey(key) }
    }

    @Test
    fun retireHidesTheFieldFromTheContactThenRestoreAndPurge() {
        // The seeded definition and value are visible in the contact's custom-field group.
        openContactDetail()
        scrollToNodeWhenStable(
            "contact-detail-list",
            hasTestTag("custom-field-group-")
        )
        compose.onNodeWithTag("custom-field-group-").performClick()
        waitForText(label)
        waitForText(value)
        clickTopmostBack()

        // Retire it from Settings → Contacts & fields → Custom fields.
        openCustomFieldsSettings()
        retireViaUi()

        // The retired definition is no longer loaded into the contact editor.
        openContactDetail()
        compose.waitUntil(30_000L) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty()
        }

        // Restore returns it to the active list (and to the contact editor).
        openCustomFieldsSettings()
        clickContentDescription("Restore $label")
        waitForTagGone("retired-field-${definition.id}")
        waitForText(label)
        assertTrue(
            "expected $key to be active again after Restore",
            backend.listFieldDefinitions().any {
                it.optString("key") == key && it.optString("retired_at").isBlank()
            }
        )

        // Retire again, then purge: the destructive button stays disabled until the key is typed.
        retireViaUi()
        purgeViaUi()

        waitForTagGone("retired-field-${definition.id}")
        compose.waitUntil(30_000L) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isEmpty()
        }
        assertTrue(
            "expected $key to be gone after the purge",
            backend.listFieldDefinitions().none { it.optString("key") == key }
        )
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

    /** Opens the definition's edit screen and confirms the retire dialog. */
    private fun retireViaUi() {
        waitForText(label)
        compose.onNodeWithText(label).performClick()
        // Not the "Edit Custom Field" title: it shows while the definition still loads (#4398).
        waitForTag("delete-field-definition")
        compose.onNodeWithTag("delete-field-definition").performScrollTo().performClick()
        waitForText("Retire custom field?")
        onLastText("Retire").performClick()
        waitForTag("retired-field-${definition.id}")
        waitForTag("retired-fields-header")
    }

    /** Opens the purge dialog and confirms only after typing the definition's key. */
    private fun purgeViaUi() {
        clickContentDescription("Delete $label permanently")
        waitForTag("purge-confirm-input")
        compose.onNodeWithTag("purge-confirm-input").performTextInput(key)
        compose.waitUntil(30_000L) {
            compose.onAllNodes(
                hasTestTag("purge-confirm") and isEnabled()
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("purge-confirm").performClick()
    }
}
