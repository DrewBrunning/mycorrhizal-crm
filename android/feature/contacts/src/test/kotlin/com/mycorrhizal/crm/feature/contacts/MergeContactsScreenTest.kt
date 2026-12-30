package com.mycorrhizal.crm.feature.contacts

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.model.network.ContactMergeAssociationCounts
import com.mycorrhizal.crm.model.network.ContactMergeFieldConflict
import com.mycorrhizal.crm.model.network.ContactMergeNotCarried
import com.mycorrhizal.crm.model.network.ContactMergePreviewResponse
import com.mycorrhizal.crm.model.network.ContactMergeResolution
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MergeContactsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        uiState: MergeUiState,
        onPick: (ContactSummary) -> Unit = {},
        onResolve: (String, String) -> Unit = { _, _ -> }
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                MergeContactsScreenContent(
                    uiState = uiState,
                    onBack = {},
                    onPick = onPick,
                    onResolve = onResolve
                )
            }
        }
    }

    @Test
    fun `the target picker is a search field, not a raw id box`() {
        setContent(MergeUiState(keepId = 1))

        // The reported gap was a "type the numeric ID" field; the M23 surface is search.
        composeTestRule.onNodeWithText("Pick the other contact").assertIsDisplayed()
    }

    @Test
    fun `typing a query surfaces search results and picking one forwards it`() {
        var picked: ContactSummary? = null
        setContent(
            MergeUiState(
                keepId = 1,
                searchQuery = "Dana",
                searchResults = listOf(
                    ContactSummary(id = 5, uid = "uid-5", fn = "Dana White"),
                    ContactSummary(id = 7, uid = "uid-7", fn = "Dana Brown")
                )
            ),
            onPick = { picked = it }
        )

        composeTestRule.onNodeWithText("Dana White").assertIsDisplayed()
        composeTestRule.onNodeWithText("Dana White").performClick()

        assertEquals(5, picked?.id)
    }

    @Test
    fun `the picked target name is shown under the picker`() {
        setContent(
            MergeUiState(
                keepId = 1,
                mergeId = 5,
                pickedOther = ContactSummary(id = 5, uid = "uid-5", fn = "Dana White")
            )
        )

        composeTestRule.onNodeWithText(
            "Will merge Dana White into the kept contact."
        ).assertIsDisplayed()
    }

    @Test
    fun `a picked target shows a spinner while the preview is in flight`() {
        setContent(
            MergeUiState(
                keepId = 1,
                mergeId = 5,
                pickedOther = ContactSummary(id = 5, uid = "uid-5", fn = "Dana White"),
                isLoading = true
            )
        )

        composeTestRule.onNodeWithTag("merge-preview-loading").assertIsDisplayed()
    }

    @Test
    fun `preview shows the full association breakdown beyond notes and edges`() {
        setContent(
            MergeUiState(
                keepId = 1,
                mergeId = 2,
                preview = ContactMergePreviewResponse(
                    keepId = 1,
                    mergeId = 2,
                    resolution = ContactMergeResolution(),
                    associationCounts = ContactMergeAssociationCounts(
                        notes = 3,
                        relationshipEdges = 2,
                        circleMemberships = 1,
                        householdMemberships = 1,
                        tags = 4,
                        lifeEvents = 2,
                        fieldValues = 1,
                        contactSyncLinks = 1,
                        attachments = 1
                    )
                )
            )
        )

        composeTestRule.onNodeWithText(
            "Will move to the kept contact:"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("3 notes").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("2 relationship edges").performScrollTo().assertIsDisplayed()
        // The categories this ticket said were missing from Android's breakdown:
        composeTestRule.onNodeWithText("1 circle membership").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "1 household membership"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("4 tags").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("2 life events").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "1 custom field value"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("1 sync link").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("1 attachment").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a preview with nothing to move says so instead of a blank list`() {
        setContent(
            MergeUiState(
                keepId = 1,
                mergeId = 2,
                preview = ContactMergePreviewResponse(
                    keepId = 1,
                    mergeId = 2,
                    resolution = ContactMergeResolution(),
                    associationCounts = ContactMergeAssociationCounts()
                )
            )
        )

        composeTestRule.onNodeWithText("Nothing to move.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a conflict option is named by its value and toggles on tap`() {
        var resolvedField: String? = null
        var resolvedValue: String? = null
        setContent(
            MergeUiState(
                keepId = 1,
                mergeId = 2,
                preview = ContactMergePreviewResponse(
                    keepId = 1,
                    mergeId = 2,
                    resolution = ContactMergeResolution(
                        conflicts = listOf(
                            ContactMergeFieldConflict(
                                field = "nickname",
                                label = "Nickname",
                                keeperValue = "Andy",
                                loserValue = "Drew"
                            )
                        )
                    ),
                    associationCounts = ContactMergeAssociationCounts()
                )
            ),
            onResolve = { field, value ->
                resolvedField = field
                resolvedValue = value
            }
        )

        // #199: Modifier.toggleable on the row merges the option value into
        // the checkbox's own accessible name -- previously an unnamed
        // Checkbox sat in a row whose own .clickable carried no role/state at
        // all, so TalkBack announced neither.
        // #2944: single choice of two = radio button, >= 48 dp tall.
        composeTestRule.onNodeWithText(
            "Drew"
        ).performScrollTo().assertIsSelectable().assertIsNotSelected()
            .assertHeightIsAtLeast(48.dp)
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
            ).performClick()
        assertEquals("nickname", resolvedField)
        assertEquals("Drew", resolvedValue)
    }

    private fun previewWith(
        conflicts: List<ContactMergeFieldConflict>,
        fieldValueConflicts: List<ContactMergeFieldConflict> = emptyList()
    ) = MergeUiState(
        keepId = 1,
        mergeId = 2,
        preview = ContactMergePreviewResponse(
            keepId = 1,
            mergeId = 2,
            resolution = ContactMergeResolution(
                conflicts = conflicts,
                fieldValueConflicts = fieldValueConflicts
            ),
            associationCounts = ContactMergeAssociationCounts()
        )
    )

    // #4385: the server's label is English in every language, so the key decides the name.
    @Test
    @Config(sdk = [35], qualifiers = "de")
    fun `conflicts are named in the app language and custom fields as the user named them`() {
        setContent(
            previewWith(
                conflicts = listOf(
                    ContactMergeFieldConflict("job_title", "Job Title", "Engineer", "Developer"),
                    ContactMergeFieldConflict(
                        "cadence_policy",
                        "Stay-in-touch cadence",
                        "Every 30 days (active)",
                        "Every 60 days (active)"
                    ),
                    ContactMergeFieldConflict("shoe_size", "Shoe Size", "42", "43")
                ),
                fieldValueConflicts = listOf(
                    ContactMergeFieldConflict(
                        "0b9f2c1e-0000-4000-8000-000000000001",
                        "Coffee order",
                        "Latte",
                        "Mocha"
                    )
                )
            )
        )

        listOf("Berufsbezeichnung", "Kontaktkadenz", "Shoe Size", "Coffee order").forEach {
            composeTestRule.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }
        composeTestRule.onNodeWithText("Job Title").assertDoesNotExist()
        composeTestRule.onNodeWithText("Stay-in-touch cadence").assertDoesNotExist()
    }

    // #2945: once merged, the preview and Merge button are gone; only the result and a way to
    // open the kept contact remain.
    @Test
    fun `after a successful merge no merge action is offered`() {
        var opened = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                MergeContactsScreenContent(
                    uiState = MergeUiState(
                        keepId = 1,
                        mergeId = 2,
                        merged = true,
                        preview = ContactMergePreviewResponse(
                            keepId = 1,
                            mergeId = 2,
                            resolution = ContactMergeResolution(),
                            associationCounts = ContactMergeAssociationCounts()
                        )
                    ),
                    onBack = {},
                    onOpenKept = { opened++ }
                )
            }
        }

        composeTestRule.onNodeWithText("Contacts merged.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Merge").assertDoesNotExist()
        composeTestRule.onNodeWithText("Nothing to move.").assertDoesNotExist()
        composeTestRule.onNodeWithText("Open contact").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `a preselected duplicate-review merge echoes the other party name`() {
        // T93: the duplicate review navigates here with BOTH contacts already
        // chosen, so the context line names the merge target even though the
        // search picker has nothing picked yet.
        composeTestRule.setContent {
            MycorrhizalTheme {
                MergeContactsScreenContent(
                    uiState = MergeUiState(keepId = 1, mergeId = 2),
                    onBack = {},
                    otherName = "Dan White"
                )
            }
        }

        composeTestRule.onNodeWithText(
            "Will merge Dan White into the kept contact."
        ).assertIsDisplayed()
    }

    @Test
    fun `a multi-step bulk merge shows which step it is on`() {
        setContent(MergeUiState(keepId = 1, mergeId = 2, step = 2, totalSteps = 3))

        composeTestRule.onNodeWithText("Merge 2 of 3").assertIsDisplayed()
    }

    @Test
    fun `a single pair shows no step counter`() {
        setContent(MergeUiState(keepId = 1, mergeId = 2))

        composeTestRule.onNodeWithText("Merge 1 of 1").assertDoesNotExist()
    }

    @Test
    fun `merge is disabled while a preview is loading`() {
        // #4425: a preview on screen during a reload may belong to another pair.
        setContent(
            MergeUiState(
                keepId = 1,
                mergeId = 2,
                isLoading = true,
                preview = ContactMergePreviewResponse(
                    keepId = 1,
                    mergeId = 2,
                    resolution = ContactMergeResolution()
                )
            )
        )

        composeTestRule.onNodeWithText("Merge").performScrollTo().assertIsNotEnabled()
    }

    // --- #4446: values the merge drops are listed before the user confirms ---

    private fun previewState(vararg notCarried: ContactMergeNotCarried) = MergeUiState(
        keepId = 1,
        mergeId = 2,
        preview = ContactMergePreviewResponse(
            keepId = 1,
            mergeId = 2,
            resolution = ContactMergeResolution(),
            notCarried = notCarried.toList()
        )
    )

    @Test
    fun `the preview lists what will not be carried over with translated field names`() {
        setContent(
            previewState(
                ContactMergeNotCarried("pronouns", "she/her"),
                ContactMergeNotCarried("passthrough.vcard.X-CLUB", "gold"),
                ContactMergeNotCarried("card.language", "de"),
                ContactMergeNotCarried("from_a_newer_server", "42")
            )
        )

        listOf(
            NOT_CARRIED_HEADING,
            "Pronouns: she/her",
            "vCard property (X-CLUB): gold",
            "Card detail: de",
            "Other field: 42"
        ).forEach { composeTestRule.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        // Information, not a blocker: Merge stays the one confirmation.
        composeTestRule.onNodeWithText("Merge").performScrollTo().assertIsEnabled()
    }

    @Test
    fun `every not-carried value of one field is listed`() {
        setContent(
            previewState(
                ContactMergeNotCarried("pronouns", "she/her"),
                ContactMergeNotCarried("pronouns", "they/them"),
                ContactMergeNotCarried("pronouns", "they/them")
            )
        )

        composeTestRule.onAllNodesWithText("Pronouns: she/her").assertCountEquals(1)
        composeTestRule.onAllNodesWithText("Pronouns: they/them").assertCountEquals(2)
    }

    @Test
    fun `nothing is said when every value is carried over`() {
        setContent(previewState())

        composeTestRule.onNodeWithText("Merge").performScrollTo().assertIsEnabled()
        composeTestRule.onNodeWithText(NOT_CARRIED_HEADING).assertDoesNotExist()
    }

    private companion object {
        const val NOT_CARRIED_HEADING = "These values will not be carried over"
    }
}
