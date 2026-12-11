package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3360 / #3418 / #3647: a search that only matches a normal custom-field value still
 * surfaces the contact, and its row names the matched field and excerpts the value. Seeded
 * through the API; the contact's name deliberately does not contain the search token, so the
 * custom-field hit is the only explanation for the row.
 */
@RunWith(AndroidJUnit4::class)
class CustomFieldSearchE2eTest : E2eBaseTest() {

    private val label = uniqueName("Search field")
    private val key = "e2e_search_${System.nanoTime()}"
    private val token = "Quokka${System.nanoTime()}"
    private val given = uniqueName("Search")
    private val surname = "Subject"
    private val displayName = "$given $surname"

    private lateinit var definition: E2eBackend.SeedFieldDefinition
    private var contactId = 0L

    @Before
    fun seedDefinitionAndValue() {
        definition = backend.createFieldDefinition(label, key)
        contactId = createTestContact(given, surname).id
        backend.setContactFieldValues(
            contactId,
            listOf(definition.id to "Met through the $token club")
        )
    }

    @After
    fun removeDefinition() {
        runCatching { backend.removeFieldDefinitionByKey(key) }
    }

    @Test
    fun aNormalCustomFieldMatchShowsTheFieldLabelAndExcerpt() {
        navigateViaDrawer("Contacts")
        searchFor(token)

        waitForText(displayName)
        waitForText("Matched in $label")
        // The result row is clickable, so it merges its children: the excerpt's tag only
        // exists in the unmerged tree.
        compose.waitUntil(TIMEOUT_MS) {
            compose.onAllNodesWithTag(EXCERPT_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(
            EXCERPT_TAG,
            useUnmergedTree = true
        ).assertTextContains(token, substring = true)
    }

    private companion object {
        const val EXCERPT_TAG = "search-custom-field-excerpt"
        const val TIMEOUT_MS = 30_000L
    }
}
