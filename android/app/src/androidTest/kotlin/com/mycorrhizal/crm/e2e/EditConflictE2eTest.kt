package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3470: a save against a revision that changed elsewhere must surface
 * the conflict dialog and leave the server copy untouched; "Load latest
 * version" then shows the server's value.
 */
@RunWith(AndroidJUnit4::class)
class EditConflictE2eTest : E2eBaseTest() {

    private val givenName = uniqueName("Conflict")
    private val surname = "Temp"
    private val displayName = "$givenName $surname"
    private val uiGivenName = "$givenName UiEdit"
    private val serverGivenName = "$givenName ServerEdit"

    private lateinit var contact: E2eBackend.SeedContact

    @Before
    fun seedContact() {
        contact = createTestContact(givenName, surname)
    }

    @Test
    fun staleSaveShowsTheConflictDialogAndReloadShowsTheServerValue() {
        openContactDetail(givenName, displayName)

        clickContentDescription("Edit contact")
        waitForText("Given name")
        // The form fetches the record asynchronously; its given-name value is
        // the signal that the base revision has been captured.
        waitForText(givenName)
        replaceTextInField("Given name", uiGivenName)

        // Someone else renames the contact after the form opened, through the
        // real conditional-write API. The app's snapshot revision is now stale.
        backend.updateContactName(contact.id, serverGivenName, surname)

        clickTextWhenStable("Save changes")

        waitForText("Changed elsewhere")
        assertEquals(serverGivenName, serverGivenNameOnServer())

        clickTextWhenStable("Load latest version")
        waitForTextGone("Changed elsewhere")
        compose.waitUntil(30_000L) {
            compose.onAllNodes(hasText(serverGivenName)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasText("Given name") and hasSetTextAction())
            .assert(hasText(serverGivenName))
        assertEquals(serverGivenName, serverGivenNameOnServer())
    }

    private fun serverGivenNameOnServer(): String {
        val name = backend.contactState(contact.id).optJSONObject("card")
            ?.optJSONObject("name")
            ?: return ""
        val components = name.optJSONArray("components") ?: return ""
        for (index in 0 until components.length()) {
            val component: JSONObject = components.getJSONObject(index)
            if (component.optString("kind") == "given") return component.optString("value")
        }
        return ""
    }
}
