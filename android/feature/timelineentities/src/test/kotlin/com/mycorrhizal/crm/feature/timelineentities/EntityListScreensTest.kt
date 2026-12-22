package com.mycorrhizal.crm.feature.timelineentities

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.domain.repository.ContactActivitiesPage
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ConversationAgendaRepository
import com.mycorrhizal.crm.domain.repository.GiftRepository
import com.mycorrhizal.crm.domain.repository.LifeEventRepository
import com.mycorrhizal.crm.domain.repository.PreferenceRepository
import com.mycorrhizal.crm.model.network.Card
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftStatuses
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.Name
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.PreferenceSensitivities
import com.mycorrhizal.crm.model.registry.PreferenceSection
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// M18 (100-M18-android-entity-field-richness.md). Two layers, matching the
// module's existing test split:
//
//   1. EntityListScaffoldTest -- the shared delete-confirmation + tap-to-edit
//      mechanics, now also covering the M18 section headers.
//   2. One test class per entity dialog -- each form's fields round-trip into
//      onConfirm, and edit mode pre-fills from the loaded entity.

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalMaterial3Api::class)
class EntityListScaffoldTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        items: List<EntityItem>,
        sectionLabel: (@Composable (String) -> String)? = null,
        onItemClick: (String) -> Unit = {},
        onDelete: (String) -> Unit = {},
        onAdd: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                EntityListScaffold(
                    title = "Life events",
                    addLabel = "New life event",
                    emptyTitle = "No items yet",
                    emptyBody = "Add the first one.",
                    uiState = EntityListUiState(items = items),
                    onAdd = onAdd,
                    onItemClick = onItemClick,
                    onDelete = onDelete,
                    onErrorShown = {},
                    onBack = {},
                    sectionLabel = sectionLabel,
                    dialog = {}
                )
            }
        }
    }

    @Test
    fun `an empty list shows the shared empty state with the create action`() {
        var added = 0
        setContent(items = emptyList(), onAdd = { added += 1 })
        composeTestRule.onNodeWithText("No items yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add the first one.").assertIsDisplayed()
        // The empty-state button carries the same label as the FAB's description.
        composeTestRule.onNodeWithText("New life event").performClick()
        assertEquals(1, added)
    }

    // A failed contact fetch (loadError) is the shared ErrorState: the localized reason plus a
    // Retry that re-runs the load; the empty-state "add the first one" prompt must not show.
    @Test
    fun `a load error with nothing listed shows the localized reason and Retry`() {
        var refreshed = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                EntityListScaffold(
                    title = "Life events",
                    addLabel = "New life event",
                    emptyTitle = "No items yet",
                    emptyBody = "Add the first one.",
                    uiState = EntityListUiState(
                        loadError = ApiError.Client(
                            409,
                            "raw-body-not-shown",
                            com.mycorrhizal.crm.model.network.ErrorReason(
                                com.mycorrhizal.crm.model.network.ErrorReasonCode.FEED_LIMIT_REACHED,
                                mapOf("max" to 50.0)
                            )
                        )
                    ),
                    onAdd = {},
                    onItemClick = {},
                    onDelete = {},
                    onErrorShown = {},
                    onBack = {},
                    onRefresh = { refreshed++ },
                    dialog = {}
                )
            }
        }

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("raw-body-not-shown").assertDoesNotExist()
        composeTestRule.onNodeWithText("No items yet").assertDoesNotExist()
        composeTestRule.onNodeWithText("Retry").performClick()
        assertEquals(1, refreshed)
    }

    @Test
    fun `tapping a row invokes onItemClick`() {
        var clickedId: String? = null
        setContent(
            items = listOf(EntityItem(id = "e1", label = "Moved to Madison")),
            onItemClick = { clickedId = it }
        )
        composeTestRule.onNodeWithText("Moved to Madison").performClick()
        assertEquals("e1", clickedId)
    }

    @Test
    fun `delete asks first -- tapping delete shows a confirmation and does not call onDelete`() {
        var deletedId: String? = null
        setContent(
            items = listOf(EntityItem(id = "e1", label = "Moved to Madison")),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Moved to Madison").performClick()

        composeTestRule.onNodeWithText("Delete item?").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Delete “Moved to Madison”? This cannot be undone."
        ).assertIsDisplayed()
        assertNull(deletedId)
    }

    @Test
    fun `confirming the dialog calls onDelete with the right id`() {
        var deletedId: String? = null
        setContent(
            items = listOf(EntityItem(id = "e1", label = "Moved to Madison")),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Moved to Madison").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()

        assertEquals("e1", deletedId)
    }

    @Test
    fun `section headers render between groups and the extra action slot is invoked`() {
        var extraActionCount = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                EntityListScaffold(
                    title = "Agenda",
                    addLabel = "New item",
                    emptyTitle = "No items yet",
                    emptyBody = "Add the first one.",
                    uiState = EntityListUiState(
                        items = listOf(
                            EntityItem(id = "a1", label = "Open item", sectionKey = "open"),
                            EntityItem(id = "a2", label = "Done item", sectionKey = "discussed")
                        )
                    ),
                    onAdd = {},
                    onItemClick = {},
                    onDelete = {},
                    onErrorShown = {},
                    onBack = {},
                    sectionLabel = { section ->
                        if (section ==
                            "discussed"
                        ) {
                            "Discussed"
                        } else {
                            "Open"
                        }
                    },
                    extraAction = {
                        extraActionCount++
                    },
                    dialog = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Open").assertIsDisplayed()
        composeTestRule.onNodeWithText("Discussed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open item").assertIsDisplayed()
        composeTestRule.onNodeWithText("Done item").assertIsDisplayed()
        assertEquals(2, extraActionCount)
    }

    // #386: a screen can replace the flat label with a rich row via the
    // rowContent slot while the scaffold keeps the delete-confirm flow.
    @Test
    fun `rowContent replaces the label and delete-confirm still works`() {
        var deletedId: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                EntityListScaffold(
                    title = "Preferences",
                    addLabel = "New preference",
                    emptyTitle = "No items yet",
                    emptyBody = "Add the first one.",
                    uiState = EntityListUiState(
                        items = listOf(
                            EntityItem(
                                id = "p1",
                                label = "food: Peanuts",
                                sectionKey = "food_drink"
                            )
                        )
                    ),
                    onAdd = {},
                    onItemClick = {},
                    onDelete = { deletedId = it },
                    onErrorShown = {},
                    onBack = {},
                    rowContent = { item ->
                        Text("Rich row ${item.id}")
                    },
                    dialog = {}
                )
            }
        }

        // The rich content renders; the flat label does not.
        composeTestRule.onNodeWithText("Rich row p1").assertIsDisplayed()
        composeTestRule.onNodeWithText("food: Peanuts").assertDoesNotExist()

        // The scaffold's delete-confirm still works on the custom row.
        composeTestRule.onNodeWithContentDescription("Delete food: Peanuts").performClick()
        composeTestRule.onNodeWithText("Delete item?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Delete").performClick()
        assertEquals("p1", deletedId)
    }

    @Test
    fun `a tall header scrolls with the list instead of clipping rows below the fold`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                EntityListScaffold(
                    title = "Gifts",
                    addLabel = "New gift",
                    emptyTitle = "No items yet",
                    emptyBody = "Add the first one.",
                    uiState = EntityListUiState(
                        items = listOf(
                            EntityItem(id = "g1", label = "First gift"),
                            EntityItem(id = "g2", label = "Second gift"),
                            EntityItem(id = "g3", label = "Third gift")
                        )
                    ),
                    onAdd = {},
                    onItemClick = {},
                    onDelete = {},
                    onErrorShown = {},
                    onBack = {},
                    // #347: GiftsScreen's shopping-notes header is a tall
                    // expanded panel — it must scroll with the list, or gift
                    // rows below the fold are unreachable. Before the fix the
                    // header sat in a fixed Column above the list, so a tall
                    // panel consumed the whole screen and clipped the list.
                    header = {
                        Column {
                            (1..30).forEach { i -> Text("Shopping note row $i") }
                        }
                    },
                    dialog = {}
                )
            }
        }

        // Swipe until the gift row below the tall panel comes into view. Under
        // the old layout the panel was a fixed, non-scrollable sibling above
        // the list, so this row was permanently unreachable.
        composeTestRule.waitUntil(timeoutMillis = 10_000) {
            composeTestRule.onNodeWithTag("entity-list").performTouchInput { swipeUp() }
            composeTestRule.onAllNodesWithText("Third gift").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText("Third gift").assertIsDisplayed()
    }

    @Test
    fun `saved-data banner is shown above the list when the state came from cache`() {
        var retries = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                EntityListScaffold(
                    title = "Gifts",
                    addLabel = "New gift",
                    emptyTitle = "No gifts yet",
                    emptyBody = "Add the first one.",
                    uiState = EntityListUiState(
                        items = listOf(EntityItem("g1", "Socks")),
                        showingSavedData = true,
                        lastSyncedAt = "2026-12-18T12:00:00Z"
                    ),
                    onAdd = {},
                    onItemClick = {},
                    onDelete = {},
                    onErrorShown = {},
                    onBack = {},
                    onRefresh = { retries++ },
                    dialog = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Showing saved data").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LifeEventFormTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        initial: LifeEvent? = null,
        onConfirm: (LifeEventFormData) -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                LifeEventForm(
                    initial = initial,
                    relatedContacts = emptyList(),
                    contactSearchQuery = "",
                    contactSearchResults = emptyList(),
                    contactSearchLoading = false,
                    onSearchContacts = {},
                    onAddRelated = {},
                    onRemoveRelated = {},
                    onConfirm = onConfirm,
                    onDismiss = onDismiss
                )
            }
        }
    }

    @Test
    fun `a new event requires a category before the type select is enabled`() {
        var confirmed: LifeEventFormData? = null
        setContent(onConfirm = { confirmed = it })

        // No category chosen yet: the type control is disabled, so Create is blocked.
        composeTestRule.onNodeWithTag("life-event-type").assertIsNotEnabled()

        // Pick the family category, then a category-scoped type.
        composeTestRule.onNodeWithTag("life-event-category").performClick()
        composeTestRule.onNodeWithText("Family & relationships").performClick()
        composeTestRule.onNodeWithTag("life-event-type").performClick()
        composeTestRule.onNodeWithText("Married").performClick()

        composeTestRule.onNodeWithText("Description").performTextReplacement("We got married")
        composeTestRule.onNodeWithText("Create").performClick()

        assertEquals("married", confirmed?.type)
        assertEquals("family_relationships", confirmed?.category)
        assertEquals("We got married", confirmed?.description)
    }

    @Test
    fun `a yearless partial date opens with year unknown checked and enables the reminder`() {
        var confirmed: LifeEventFormData? = null
        setContent(
            initial = LifeEvent(
                id = "e1",
                entityId = "uid",
                type = "anniversary",
                category = "family_relationships",
                date = com.mycorrhizal.crm.model.network.PartialDate(month = 6, day = 15)
            ),
            onConfirm = { confirmed = it }
        )

        // Issue #1726: the partial date is one picker field, rendered in the
        // user's date format (EU by default), not Year/Month/Day text boxes.
        composeTestRule.onNodeWithText("15.06.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("life-event-date-picker-open").performClick()
        composeTestRule.onNodeWithTag("date-field-year-unknown").assertIsOn()
        composeTestRule.onNodeWithText("Cancel").performClick()

        // #199: Modifier.toggleable on the row merges "Remind me yearly" into
        // the checkbox's own accessible name -- previously an unnamed
        // Checkbox sat next to a plain, unassociated Text.
        composeTestRule.onNodeWithText("Remind me yearly").performScrollTo().assertIsToggleable()
        composeTestRule.onNodeWithTag("life-event-remind").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Save").performClick()

        assertNull(confirmed?.date?.year)
        assertEquals(6, confirmed?.date?.month)
        assertEquals(15, confirmed?.date?.day)
        assertEquals(true, confirmed?.remind)
    }

    @Test
    fun `a year-only date cannot enable the reminder`() {
        var confirmed: LifeEventFormData? = null
        setContent(
            initial = LifeEvent(
                id = "e1",
                entityId = "uid",
                type = "anniversary",
                category = "family_relationships",
                date = com.mycorrhizal.crm.model.network.PartialDate(year = 2019)
            ),
            onConfirm = { confirmed = it }
        )

        composeTestRule.onNodeWithText("2019").assertIsDisplayed()
        composeTestRule.onNodeWithTag("life-event-remind").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithTag("date-field-year-unknown").assertDoesNotExist()
        composeTestRule.onNodeWithText("Save").performClick()

        // Remind is forced false when month/day are absent.
        assertEquals(2019, confirmed?.date?.year)
        assertEquals(false, confirmed?.remind)
    }

    @Test
    fun `edit mode pre-fills every modeled field`() {
        var confirmed: LifeEventFormData? = null
        setContent(
            initial = LifeEvent(
                id = "e1",
                entityId = "uid",
                type = "job_change",
                category = "work_education",
                description = "Started at Acme",
                date = com.mycorrhizal.crm.model.network.PartialDate(
                    year = 2024,
                    month = 3,
                    day = 1
                )
            ),
            onConfirm = { confirmed = it }
        )

        composeTestRule.onNodeWithText("Edit life event").assertIsDisplayed()
        composeTestRule.onNodeWithText("Started a new job").assertIsDisplayed()
        composeTestRule.onNodeWithText("01.03.2024").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Started at Acme").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a legacy event with no category falls back to the uncategorized sentinel and keeps its type editable`() {
        var confirmed: LifeEventFormData? = null
        setContent(
            // Pre-T36 rows carry category NULL, which Go serializes as an
            // absent JSON key — the dialog must land on the sentinel, not the
            // empty "select a category" state (review-pass fix).
            initial = LifeEvent(
                id = "e1",
                entityId = "uid",
                type = "went to the lake",
                description = "Summer trip"
            ),
            onConfirm = { confirmed = it }
        )

        composeTestRule.onNodeWithText("Other / uncategorised").assertIsDisplayed()
        // The type is free text under the sentinel, and editable.
        composeTestRule.onNodeWithText("went to the lake").assertIsDisplayed()
        composeTestRule.onNodeWithText("went to the lake").performTextReplacement("went to the sea")
        composeTestRule.onNodeWithText("Save").performClick()

        // Saving sends category null (never the sentinel string).
        assertEquals(null, confirmed?.category)
        assertEquals("went to the sea", confirmed?.type)
    }

    @Test
    fun `removing a related contact invokes onRemoveRelated`() {
        var removed: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                LifeEventForm(
                    initial = null,
                    relatedContacts = listOf(ContactSummary(id = 1, uid = "u1", fn = "Alice")),
                    contactSearchQuery = "",
                    contactSearchResults = emptyList(),
                    contactSearchLoading = false,
                    onSearchContacts = {},
                    onAddRelated = {},
                    onRemoveRelated = { removed = it },
                    onConfirm = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithContentDescription(
            "Remove Alice"
        ).performScrollTo().performClick()

        assertEquals("u1", removed)
    }

    // Issue #1751: unsaved-changes guard.

    @Test
    fun `an untouched life event form leaves immediately`() {
        var dismissed = false
        setContent(onDismiss = { dismissed = true })

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertTrue(dismissed)
        composeTestRule.onNodeWithText("Discard changes?").assertDoesNotExist()
    }

    @Test
    fun `a dirty life event form asks before leaving and keep editing keeps the input`() {
        var dismissed = false
        setContent(onDismiss = { dismissed = true })

        composeTestRule.onNodeWithText("Description").performTextReplacement("We got married")
        composeTestRule.onNodeWithContentDescription("Back").performClick()

        composeTestRule.onNodeWithText("Discard changes?").assertIsDisplayed()
        assertEquals(false, dismissed)

        composeTestRule.onNodeWithText("Keep editing").performClick()
        composeTestRule.onNodeWithText("We got married").assertIsDisplayed()
        assertEquals(false, dismissed)

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.onNodeWithText("Discard").performClick()
        assertTrue(dismissed)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GiftFormTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        initial: Gift? = null,
        onConfirm: (GiftFormData) -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                GiftForm(
                    initial = initial,
                    lifeEvents = emptyList(),
                    activities = emptyList(),
                    onConfirm = onConfirm,
                    onDismiss = onDismiss
                )
            }
        }
    }

    @Test
    fun `status defaults to idea and can be changed`() {
        var confirmed: GiftFormData? = null
        setContent(onConfirm = { confirmed = it })

        composeTestRule.onNodeWithTag("gift-status").performClick()
        composeTestRule.onNodeWithText("Given").performClick()
        composeTestRule.onNodeWithText("Description").performTextReplacement("Socks")
        composeTestRule.onNodeWithText("Create").performClick()

        assertEquals(GiftStatuses.GIVEN, confirmed?.status)
    }

    @Test
    fun `amount and currency are enforced together`() {
        setContent()

        // Amount without currency blocks save (backend pair rule).
        composeTestRule.onNodeWithText("Description").performTextReplacement("Socks")
        composeTestRule.onNodeWithText("Amount").performScrollTo().performTextReplacement("25")
        composeTestRule.onNodeWithText(
            "Amount and currency must be set together"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Create").assertIsNotEnabled()

        composeTestRule.onNodeWithText("Currency").performScrollTo().performTextReplacement("EUR")
        composeTestRule.onNodeWithText("Create").assertIsEnabled()
    }

    @Test
    fun `a scheme-less url is normalized to https on save`() {
        var confirmed: GiftFormData? = null
        setContent(onConfirm = { confirmed = it })

        composeTestRule.onNodeWithText("Description").performTextReplacement("Socks")
        composeTestRule.onNodeWithText(
            "URL"
        ).performScrollTo().performTextReplacement("example.com/socks")
        composeTestRule.onNodeWithText("Create").performClick()

        assertEquals("https://example.com/socks", confirmed?.url)
    }

    @Test
    fun `an invalid url blocks save`() {
        setContent()

        composeTestRule.onNodeWithText("Description").performTextReplacement("Socks")
        composeTestRule.onNodeWithText(
            "URL"
        ).performScrollTo().performTextReplacement("javascript:alert(1)")
        composeTestRule.onNodeWithText(
            "Enter a valid HTTP or HTTPS URL"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Create").assertIsNotEnabled()
    }

    @Test
    fun `edit mode pre-fills the amount from value cents`() {
        setContent(
            initial = Gift(
                id = "g1",
                entityId = "uid",
                status = "given",
                description = "Socks",
                valueCents = 2500,
                currency = "EUR"
            )
        )
        composeTestRule.onNodeWithText("Edit gift").assertIsDisplayed()
        composeTestRule.onNodeWithText("25").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("EUR").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Given").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `centsToAmountText renders whole and fractional values`() {
        assertEquals("25", centsToAmountText(2500))
        assertEquals("2500", centsToAmountText(250000))
        assertEquals("25.5", centsToAmountText(2550))
        assertEquals("0.05", centsToAmountText(5))
    }

    // Issue #1751: unsaved-changes guard.

    @Test
    fun `a dirty gift form asks before leaving, and discard leaves`() {
        var dismissed = false
        setContent(onDismiss = { dismissed = true })

        composeTestRule.onNodeWithText("Description").performTextReplacement("Socks")
        composeTestRule.onNodeWithContentDescription("Back").performClick()

        composeTestRule.onNodeWithText("Discard changes?").assertIsDisplayed()
        assertEquals(false, dismissed)

        composeTestRule.onNodeWithText("Discard").performClick()
        assertTrue(dismissed)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreferenceFormTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        initial: Preference? = null,
        sections: Set<String> = PreferenceSection.OVERVIEW_TAB + PreferenceSection.GIFTS_TAB,
        onConfirm: (PreferenceFormData) -> Unit = {},
        onDismiss: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                PreferenceForm(
                    initial = initial,
                    sections = sections,
                    onConfirm = onConfirm,
                    onDismiss = onDismiss
                )
            }
        }
    }

    @Test
    fun `category defaults to food and can be changed with category-scoped key suggestions`() {
        var confirmed: PreferenceFormData? = null
        setContent(onConfirm = { confirmed = it })

        // TV show (media_tv) suggests favorite/like/dislike -- the medium
        // lives in the category now, key is disposition.
        composeTestRule.onNodeWithTag("preference-category").performClick()
        composeTestRule.onNodeWithText("TV show").performClick()
        composeTestRule.onNodeWithText("Dislike").performClick()
        composeTestRule.onNodeWithText("Value").performTextReplacement("Severance")
        composeTestRule.onNodeWithText("Create").performClick()

        assertEquals("media_tv", confirmed?.category)
        assertEquals("dislike", confirmed?.key)
        assertEquals("Severance", confirmed?.value)
    }

    @Test
    fun `category options are grouped by section`() {
        setContent()

        composeTestRule.onNodeWithTag("preference-category").performClick()
        composeTestRule.onNodeWithText("Food & drink").assertIsDisplayed()
        // Further down the (scrollable) popup — scroll each into view first.
        composeTestRule.onNodeWithText("Jewelry & style").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Jewelry — metal").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Flowers").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `sections scopes the category dropdown and the default category`() {
        // The Gifts-tab dialog must not offer food/media/hobby -- creating
        // one there would then only show up in PreferencesScreen instead.
        setContent(sections = PreferenceSection.GIFTS_TAB)

        composeTestRule.onNodeWithTag("preference-category").assertIsDisplayed()
        // Default category is the first Gifts-tab category, not "food".
        composeTestRule.onNodeWithText("Jewelry — metal").assertIsDisplayed()
    }

    @Test
    fun `notes is optional and round-trips into the confirmed form`() {
        var confirmed: PreferenceFormData? = null
        setContent(onConfirm = { confirmed = it })

        composeTestRule.onNodeWithText("Value").performTextReplacement("spicy")
        composeTestRule.onNodeWithText(
            "Notes"
        ).performScrollTo().performTextReplacement("Doesn't drink alcohol")
        composeTestRule.onNodeWithText("Create").performClick()

        assertEquals("Doesn't drink alcohol", confirmed?.notes)
    }

    @Test
    fun `sensitivity is selectable and defaults to normal`() {
        var confirmed: PreferenceFormData? = null
        setContent(onConfirm = { confirmed = it })

        composeTestRule.onNodeWithTag("preference-sensitivity").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Secret").performClick()
        composeTestRule.onNodeWithText("Value").performScrollTo().performTextReplacement("peanuts")
        composeTestRule.onNodeWithText("Create").performClick()

        assertEquals("secret", confirmed?.sensitivity)
    }

    @Test
    fun `edit mode pre-fills category value notes and sensitivity`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                PreferenceForm(
                    initial = Preference(
                        id = "p1",
                        entityId = "uid",
                        category = "drink",
                        key = "favorite",
                        value = "matcha",
                        notes = "Iced only",
                        sensitivity = "private"
                    ),
                    onConfirm = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Edit preference").assertIsDisplayed()
        composeTestRule.onNodeWithText("Drink").assertIsDisplayed()
        composeTestRule.onNodeWithText("favorite").assertIsDisplayed()
        composeTestRule.onNodeWithText("matcha").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Iced only").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Private").performScrollTo().assertIsDisplayed()
    }

    // Issue #1738: hobbies are created from the contact's Skills & interests
    // drill-down now, so the add-preference dialog no longer offers the
    // deprecated category. Dislikes is offered instead on the Overview tab.
    @Test
    fun `add form hides the deprecated hobby category but offers Dislikes`() {
        setContent(sections = PreferenceSection.OVERVIEW_TAB)

        composeTestRule.onNodeWithTag("preference-category").performClick()
        // The menu is scrollable; hobby used to sit below the fold.
        composeTestRule.onNodeWithText("Activity/hobby").assertDoesNotExist()
        composeTestRule.onNodeWithText("Dislikes").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Activity dislike").performScrollTo().assertIsDisplayed()
    }

    // Issue #246: the proficiency picker is gated to hobby/skill categories.
    // Issue #1738: an existing hobby row stays editable (and level-editable)
    // even though the category is no longer offered when adding a new one.
    @Test
    fun `editing an existing hobby still offers and round-trips the selected level`() {
        var confirmed: PreferenceFormData? = null
        setContent(
            initial = Preference(
                id = "p1",
                entityId = "uid",
                category = "hobby",
                value = "Piano",
                sensitivity = "normal"
            ),
            onConfirm = { confirmed = it }
        )

        composeTestRule.onNodeWithTag("preference-level").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("preference-level").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Advanced").performClick()
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals("hobby", confirmed?.category)
        assertEquals("high", confirmed?.level)
    }

    @Test
    fun `switching from an existing hobby to food clears the selected level`() {
        var confirmed: PreferenceFormData? = null
        setContent(
            initial = Preference(
                id = "p1",
                entityId = "uid",
                category = "hobby",
                value = "Piano",
                level = "high",
                sensitivity = "normal"
            ),
            onConfirm = { confirmed = it }
        )

        composeTestRule.onNodeWithTag("preference-category").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Food").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals("food", confirmed?.category)
        assertNull(confirmed?.level)
    }

    @Test
    fun `edit mode pre-fills an existing hobby level`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                PreferenceForm(
                    initial = Preference(
                        id = "p1",
                        entityId = "uid",
                        category = "hobby",
                        value = "Piano",
                        level = "medium",
                        sensitivity = "normal"
                    ),
                    onConfirm = {},
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Intermediate").performScrollTo().assertIsDisplayed()
    }

    // Issue #1751: unsaved-changes guard.

    @Test
    fun `a dirty preference form asks before leaving and keep editing keeps the value`() {
        var dismissed = false
        setContent(onDismiss = { dismissed = true })

        composeTestRule.onNodeWithText("Value").performTextReplacement("Severance")
        composeTestRule.onNodeWithContentDescription("Back").performClick()

        composeTestRule.onNodeWithText("Discard changes?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Keep editing").performClick()
        composeTestRule.onNodeWithText("Severance").assertIsDisplayed()
        assertEquals(false, dismissed)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreferencesRowTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(preference: Preference) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                PreferenceRow(preference)
            }
        }
    }

    // #386: the list must not silently drop notes or sensitivity — the old
    // flat-label row showed only "category: key = value".
    @Test
    fun `row renders localized category key value and notes`() {
        setContent(
            Preference(
                id = "p1",
                entityId = "uid",
                category = "media_tv",
                key = "favorite",
                value = "Severance",
                notes = "Season 1 only"
            )
        )
        composeTestRule.onNodeWithText("TV show").assertIsDisplayed()
        composeTestRule.onNodeWithText("Favourite").assertIsDisplayed()
        composeTestRule.onNodeWithText("Severance").assertIsDisplayed()
        composeTestRule.onNodeWithText("Season 1 only").assertIsDisplayed()
    }

    @Test
    fun `non-normal sensitivity renders a badge and normal renders none`() {
        setContent(
            Preference(
                id = "p1",
                entityId = "uid",
                category = "food",
                value = "Peanuts",
                sensitivity = PreferenceSensitivities.SECRET
            )
        )
        composeTestRule.onNodeWithText("Secret").assertIsDisplayed()
    }

    @Test
    fun `normal sensitivity shows no badge`() {
        setContent(
            Preference(
                id = "p1",
                entityId = "uid",
                category = "food",
                value = "Vegetarian",
                sensitivity = PreferenceSensitivities.NORMAL
            )
        )
        composeTestRule.onNodeWithText("Normal").assertDoesNotExist()
        composeTestRule.onNodeWithText("Secret").assertDoesNotExist()
    }

    @Test
    fun `keyless row omits the key label`() {
        setContent(
            Preference(
                id = "p1",
                entityId = "uid",
                category = "food",
                value = "Vegetarian"
            )
        )
        composeTestRule.onNodeWithText("Vegetarian").assertIsDisplayed()
        composeTestRule.onNodeWithText("Favourite").assertDoesNotExist()
    }

    // Issue #246: a recorded proficiency level renders on the row.
    @Test
    fun `row renders the proficiency level when present`() {
        setContent(
            Preference(
                id = "p1",
                entityId = "uid",
                category = "hobby",
                key = "favorite",
                value = "Piano",
                level = "high"
            )
        )
        composeTestRule.onNodeWithText("Advanced").assertIsDisplayed()
    }

    @Test
    fun `row renders no level label when absent`() {
        setContent(
            Preference(
                id = "p1",
                entityId = "uid",
                category = "hobby",
                value = "Chess"
            )
        )
        composeTestRule.onNodeWithText("Advanced").assertDoesNotExist()
        composeTestRule.onNodeWithText("No level").assertDoesNotExist()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgendaDialogTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `edit mode pre-fills content and reference url and reports both`() {
        var confirmedContent: String? = null
        var confirmedUrl: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                AgendaDialog(
                    initial = ConversationAgenda(
                        id = "a1",
                        entityId = "uid",
                        content = "Ask about the move",
                        referenceUrl = "https://example.com/listing"
                    ),
                    onConfirm = { content, url ->
                        confirmedContent = content
                        confirmedUrl = url
                    },
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Edit item").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ask about the move").assertIsDisplayed()
        composeTestRule.onNodeWithText("https://example.com/listing").assertIsDisplayed()

        composeTestRule.onNodeWithText(
            "Ask about the move"
        ).performTextReplacement("Ask about the new place")
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals("Ask about the new place", confirmedContent)
        assertEquals("https://example.com/listing", confirmedUrl)
    }

    @Test
    fun `a scheme-less reference url is normalized on save`() {
        var confirmedUrl: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                AgendaDialog(
                    initial = null,
                    onConfirm = { _, url -> confirmedUrl = url },
                    onDismiss = {}
                )
            }
        }
        composeTestRule.onNodeWithText("Content").performTextReplacement("Read the article")
        composeTestRule.onNodeWithText(
            "Reference URL"
        ).performTextReplacement("example.com/article")
        composeTestRule.onNodeWithText("Create").performClick()

        assertEquals("https://example.com/article", confirmedUrl)
    }

    // Issue #1751: unsaved-changes guard.

    @Test
    fun `a dirty agenda item asks before cancel discards it`() {
        var dismissed = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                AgendaDialog(
                    initial = null,
                    onConfirm = { _, _ -> },
                    onDismiss = { dismissed = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Content").performTextReplacement("Ask about the move")
        composeTestRule.onNodeWithText("Cancel").performClick()

        composeTestRule.onNodeWithText("Discard changes?").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Your edits to this agenda item haven't been saved."
        ).assertIsDisplayed()
        assertEquals(false, dismissed)

        composeTestRule.onNodeWithText("Keep editing").performClick()
        composeTestRule.onNodeWithText("Ask about the move").assertIsDisplayed()
        assertEquals(false, dismissed)

        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.onNodeWithText("Discard").performClick()
        assertTrue(dismissed)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkDiscussedFormTest {
    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `marking discussed without a link confirms with no activity`() {
        var confirmedCalled = false
        var confirmed: Int? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                MarkDiscussedForm(
                    item = ConversationAgenda(
                        id = "a1",
                        entityId = "uid",
                        content = "Ask about the move"
                    ),
                    activities = emptyList(),
                    confirming = false,
                    onConfirm = {
                        confirmed = it
                        confirmedCalled = true
                    },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Ask about the move").assertIsDisplayed()
        composeTestRule.onNodeWithText("Discuss").performClick()

        assertTrue(confirmedCalled)
        assertEquals(null, confirmed)
    }

    @Test
    fun `the activity selector links a chosen activity`() {
        var confirmed: Int? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                MarkDiscussedForm(
                    item = ConversationAgenda(
                        id = "a1",
                        entityId = "uid",
                        content = "Ask about the move"
                    ),
                    activities = listOf(
                        com.mycorrhizal.crm.model.network.Activity(id = 7, title = "Coffee chat"),
                        com.mycorrhizal.crm.model.network.Activity(id = 8, title = "Dinner")
                    ),
                    confirming = false,
                    onConfirm = { confirmed = it },
                    onDismiss = {}
                )
            }
        }

        // The selector defaults to "None"; pick the Dinner activity.
        composeTestRule.onNodeWithText("None").performClick()
        composeTestRule.onNodeWithText("Dinner").performClick()
        composeTestRule.onNodeWithText("Discuss").performClick()

        assertEquals(8, confirmed)
    }

    // Issue #1751: unsaved-changes guard.

    @Test
    fun `picking an activity marks the mark-discussed form dirty`() {
        var dismissed = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                MarkDiscussedForm(
                    item = ConversationAgenda(
                        id = "a1",
                        entityId = "uid",
                        content = "Ask about the move"
                    ),
                    activities = listOf(
                        com.mycorrhizal.crm.model.network.Activity(id = 7, title = "Coffee chat")
                    ),
                    confirming = false,
                    onConfirm = {},
                    onDismiss = { dismissed = true }
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertTrue(dismissed)
        dismissed = false

        composeTestRule.onNodeWithText("None").performClick()
        composeTestRule.onNodeWithText("Coffee chat").performClick()
        composeTestRule.onNodeWithContentDescription("Back").performClick()

        composeTestRule.onNodeWithText("Discard changes?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Discard").performClick()
        assertTrue(dismissed)
    }
}

/**
 * Mounts each top-level entity screen (the real `EntityListScaffold` +
 * ViewModel wiring, including `onRefresh = viewModel::load`) rather than the
 * leaf dialogs/rows the classes above exercise. The ViewModels are built
 * against mocked repositories exactly the way [LifeEventsViewModelTest] etc.
 * do, so no Hilt container is needed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EntityListScreensTopLevelTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val uid = "11111111-1111-1111-1111-111111111111"

    private fun stubContact(contacts: ContactRepository) {
        coEvery { contacts.getContact(5) } returns Result.success(
            ContactRecordResponse(id = 5, card = Card(uid = uid, name = Name(full = "Dana White")))
        )
    }

    // A failed entity load drives the shared scaffold's error branch
    // (EntityListScreens.kt `uiState.items.isEmpty() && errorMessage != null`).
    @Test
    fun `a failed entity load renders the shared scaffold error branch`() {
        val repo = mockk<LifeEventRepository>()
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        coEvery { repo.listForContact(uid) } returns Result.failure(ApiError.Server(500, "boom"))
        val vm = LifeEventsViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))

        composeTestRule.setContent {
            MycorrhizalTheme { LifeEventsScreen(onBack = {}, viewModel = vm) }
        }

        // The error text renders in the list body (the snackbar may render the
        // same message too, so match any occurrence).
        assertTrue(
            composeTestRule.onAllNodesWithText(
                "Server error (500)"
            ).fetchSemanticsNodes().isNotEmpty()
        )
        composeTestRule.onNodeWithContentDescription("New life event").assertIsDisplayed()
    }

    // LifeEventsScreen wires `onRefresh = viewModel::load` (line 653).
    @Test
    fun `life events screen renders the loaded list`() {
        val repo = mockk<LifeEventRepository>()
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        coEvery { repo.listForContact(uid) } returns Result.success(
            listOf(
                LifeEvent(
                    id = "e1",
                    entityId = uid,
                    type = "moved",
                    description = "Moved to Madison"
                )
            )
        )
        val vm = LifeEventsViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))

        composeTestRule.setContent {
            MycorrhizalTheme { LifeEventsScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithText("Moved to Madison", substring = true).assertIsDisplayed()
    }

    // Issue #1763: life-event rows get an explicit pencil, matching preferences
    // and relationships, instead of only delete + a row tap.
    @Test
    fun `life event row pencil opens the edit form`() {
        val repo = mockk<LifeEventRepository>()
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        coEvery { repo.listForContact(uid) } returns Result.success(
            listOf(
                LifeEvent(
                    id = "e1",
                    entityId = uid,
                    type = "moved",
                    description = "Moved to Madison"
                )
            )
        )
        val vm = LifeEventsViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))

        composeTestRule.setContent {
            MycorrhizalTheme { LifeEventsScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithContentDescription("Edit life event").performClick()

        composeTestRule.onNodeWithText("Edit life event").assertIsDisplayed()
        composeTestRule.onNodeWithText("Moved to Madison").assertIsDisplayed()
    }

    // GiftsScreen wires `onRefresh = viewModel::load` (line 952) and is the
    // entity whose rows carry a URL, so this exercises the scaffold's
    // item.url Text + open-link IconButton branch (lines 240-251).
    @Test
    fun `gifts screen renders a row with its url and open link`() {
        val giftRepo = mockk<GiftRepository>()
        val lifeRepo = mockk<LifeEventRepository>()
        val activityRepo = mockk<ActivityRepository>()
        val prefRepo = mockk<PreferenceRepository>()
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        coEvery { giftRepo.listForContact(uid) } returns Result.success(
            listOf(
                Gift(
                    id = "g1",
                    entityId = uid,
                    description = "Socks",
                    url = "https://example.com/socks"
                )
            )
        )
        coEvery { lifeRepo.listForContact(uid) } returns Result.success(emptyList())
        coEvery { activityRepo.listForContact(5, any(), any(), any(), any(), any()) } returns
            Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
        coEvery { prefRepo.listForContact(uid) } returns Result.success(emptyList())
        val vm = GiftsViewModel(
            giftRepo,
            lifeRepo,
            activityRepo,
            prefRepo,
            contacts,
            SavedStateHandle(mapOf("contactId" to 5))
        )

        composeTestRule.setContent {
            MycorrhizalTheme { GiftsScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithText("Socks").assertIsDisplayed()
        composeTestRule.onNodeWithText("https://example.com/socks").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Open link").assertIsDisplayed()

        // Tapping the open-link button runs the scaffold's uriHandler.openUri
        // branch (Robolectric records the ACTION_VIEW intent, no viewer needed).
        composeTestRule.onNodeWithContentDescription("Open link").performClick()
    }

    // PreferencesScreen wires `onRefresh = viewModel::load` (line 1256).
    @Test
    fun `preferences screen renders the grouped list`() {
        val repo = mockk<PreferenceRepository>()
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        coEvery { repo.listForContact(uid) } returns Result.success(
            listOf(
                Preference(
                    id = "p1",
                    entityId = uid,
                    category = "food",
                    key = "allergy",
                    value = "peanuts"
                )
            )
        )
        val vm = PreferencesViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))

        composeTestRule.setContent {
            MycorrhizalTheme { PreferencesScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithText("peanuts").assertIsDisplayed()
    }

    // Issue #1738: an existing hobby preference keeps rendering (until #1739
    // removes the rows), while dislike_activity gets its own Dislikes section.
    @Test
    fun `preferences screen keeps existing hobby rows and shows the Dislikes section`() {
        val repo = mockk<PreferenceRepository>()
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        coEvery { repo.listForContact(uid) } returns Result.success(
            listOf(
                Preference(
                    id = "p1",
                    entityId = uid,
                    category = "hobby",
                    value = "Piano",
                    level = "high"
                ),
                Preference(
                    id = "p2",
                    entityId = uid,
                    category = "dislike_activity",
                    value = "Crowds"
                )
            )
        )
        val vm = PreferencesViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))

        composeTestRule.setContent {
            MycorrhizalTheme { PreferencesScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithText("Piano").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Advanced").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Dislikes").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Crowds").performScrollTo().assertIsDisplayed()
    }

    // ConversationAgendaScreen wires `onRefresh = viewModel::load` (line 1684);
    // its rows also carry a reference URL.
    @Test
    fun `agenda screen renders content and reference url`() {
        val repo = mockk<ConversationAgendaRepository>()
        val activityRepo = mockk<ActivityRepository>()
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        coEvery { repo.listForContact(uid) } returns Result.success(
            listOf(
                ConversationAgenda(
                    id = "a1",
                    entityId = uid,
                    content = "Ask about the move",
                    referenceUrl = "https://example.com/listing"
                )
            )
        )
        coEvery { activityRepo.listForContact(5, any(), any(), any(), any(), any()) } returns
            Result.success(ContactActivitiesPage(activities = emptyList(), nextCursor = null))
        val vm = ConversationAgendaViewModel(
            repo,
            activityRepo,
            contacts,
            SavedStateHandle(mapOf("contactId" to 5))
        )

        composeTestRule.setContent {
            MycorrhizalTheme { ConversationAgendaScreen(onBack = {}, viewModel = vm) }
        }

        composeTestRule.onNodeWithText("Ask about the move").assertIsDisplayed()
        composeTestRule.onNodeWithText("https://example.com/listing").assertIsDisplayed()
    }

    // Issue #1665 / ADR 0008: a 412 on a life-event delete or edit shows the prompt. The edit
    // dialog has already closed, so it offers "Load latest version" / "Not now" with no keep-editing.
    private fun lifeEventsVm(repo: LifeEventRepository): LifeEventsViewModel {
        val contacts = mockk<ContactRepository>()
        stubContact(contacts)
        return LifeEventsViewModel(repo, contacts, SavedStateHandle(mapOf("contactId" to 5)))
    }

    private val staleLifeEvent = LifeEvent(
        id = "e1",
        entityId = uid,
        type = "moved",
        description = "Moved to Madison",
        revision = 4
    )

    @Test
    fun `a life event delete conflict shows the not-deleted prompt and load latest refetches`() {
        val repo = mockk<LifeEventRepository>()
        coEvery { repo.listForContact(uid) } returns Result.success(listOf(staleLifeEvent))
        coEvery {
            repo.delete(
                "e1",
                4
            )
        } returns Result.failure(ApiError.PreconditionFailed("stale"))
        val vm = lifeEventsVm(repo)
        composeTestRule.setContent {
            MycorrhizalTheme {
                LifeEventsScreen(
                    onBack = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.onNode(
            androidx.compose.ui.test.hasContentDescription("Delete", substring = true)
        ).performClick()
        composeTestRule.onNodeWithText("Delete").performClick()

        composeTestRule.onNodeWithText("Changed elsewhere").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "so it was not deleted",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Load latest version").performClick()
        composeTestRule.onNodeWithText("Changed elsewhere").assertDoesNotExist()
        io.mockk.coVerify(exactly = 2) { repo.listForContact(uid) }
    }

    @Test
    fun `a life event edit conflict shows the closed-form prompt and not now dismisses it`() {
        val repo = mockk<LifeEventRepository>()
        coEvery { repo.listForContact(uid) } returns Result.success(listOf(staleLifeEvent))
        coEvery {
            repo.update(
                "e1",
                any(),
                4
            )
        } returns Result.failure(ApiError.PreconditionFailed("stale"))
        val vm = lifeEventsVm(repo)
        composeTestRule.setContent {
            MycorrhizalTheme {
                LifeEventsScreen(
                    onBack = {},
                    viewModel = vm
                )
            }
        }

        composeTestRule.onNodeWithText("Moved to Madison", substring = true).performClick()
        composeTestRule.onNodeWithText("Save").performClick()

        composeTestRule.onNodeWithText("Changed elsewhere").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Your edit was not saved.",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Keep editing").assertDoesNotExist()
        composeTestRule.onNodeWithText("Not now").performClick()
        composeTestRule.onNodeWithText("Changed elsewhere").assertDoesNotExist()
        assertNull(vm.uiState.value.conflict)
    }

    // --- Issue #1755: item labels resolve from tokens in the UI layer ---

    // #2942: a preference row's delete/edit labels use the translated key label and the " · "
    // separator the Gifts panel uses, never the raw `key = value`; Edit names the row like Delete.
    @Test
    fun `preference row actions use the translated key label and no equals sign`() {
        val item = EntityItem(
            "p1",
            "media_other: favorite · Radio dramas",
            labelFamily = EntityLabelFamily.PREFERENCE,
            labelToken = "media_other",
            labelDetail = "Radio dramas",
            labelKey = "favorite"
        )
        var label = ""
        composeTestRule.setContent {
            MycorrhizalTheme {
                label = item.displayLabel()
                PreferenceEditAction(item = item, onClick = {})
            }
        }
        composeTestRule.waitForIdle()
        assertTrue(label, label.contains("Favourite · Radio dramas"))
        assertFalse(label, label.contains("="))
        composeTestRule.onNodeWithContentDescription("Edit $label").assertExists()
    }

    @Test
    fun `entity item labels are localized from their token and humanize unknown ones`() {
        val shown = mutableListOf<String>()
        composeTestRule.setContent {
            MycorrhizalTheme {
                shown += EntityItem(
                    "1",
                    "job_change — Acme",
                    labelFamily = EntityLabelFamily.LIFE_EVENT,
                    labelToken = "job_change",
                    labelDetail = "Acme"
                ).displayLabel()
                shown += EntityItem(
                    "2",
                    "x",
                    labelFamily = EntityLabelFamily.LIFE_EVENT,
                    labelToken = "brand_new_event"
                ).displayLabel()
                shown += EntityItem(
                    "3",
                    "hobby: favorite = pottery",
                    labelFamily = EntityLabelFamily.PREFERENCE,
                    labelToken = "hobby",
                    labelDetail = "pottery"
                ).displayLabel()
                shown += EntityItem("4", "plain").displayLabel()
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(
            listOf(
                "Started a new job — Acme",
                "Brand new event",
                "Activity/hobby: pottery",
                "plain"
            ),
            shown
        )
    }

    // --- Issue #2606: the Gifts-screen preference rows use the localized labels ---

    @Test
    fun `gift preference rows show the localized category, disposition and value`() {
        val deleted = mutableListOf<String>()
        composeTestRule.setContent {
            MycorrhizalTheme {
                GiftPreferencesPanel(
                    items = listOf(
                        Preference(
                            id = "p1",
                            category = "jewelry_other",
                            key = "like",
                            value = "Enamel pins"
                        ),
                        Preference(
                            id = "p2",
                            category = "gift_other",
                            key = "favorite",
                            value = "Hand-bound notebooks"
                        ),
                        Preference(id = "p3", category = "dislike", value = "No candles"),
                        Preference(
                            id = "p4",
                            category = "cause",
                            key = "allergy",
                            value = "Lilies",
                            notes = "Hay fever"
                        )
                    ),
                    onAdd = {},
                    onEdit = {},
                    onDelete = { deleted += it }
                )
            }
        }

        composeTestRule.onNodeWithText("Jewelry — other: Like · Enamel pins").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Gift idea — other: Favourite · Hand-bound notebooks"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Avoid gifting: No candles").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Charitable cause: Allergy · Lilies\nHay fever"
        ).assertIsDisplayed()
        // No raw token or key = value syntax anywhere.
        composeTestRule.onAllNodesWithText("jewelry_other", substring = true)
            .assertCountEquals(0)
        composeTestRule.onAllNodesWithText(" = ", substring = true).assertCountEquals(0)

        composeTestRule.onNodeWithContentDescription(
            "Delete Avoid gifting: No candles"
        ).performClick()
        assertEquals(listOf("p3"), deleted)
        composeTestRule.onNodeWithContentDescription(
            "Delete Jewelry — other: Like · Enamel pins"
        ).assertIsDisplayed()
    }

    @Test
    fun `gift preference label keeps an unknown disposition key verbatim`() {
        var label = ""
        composeTestRule.setContent {
            MycorrhizalTheme {
                label = Preference(category = "gift_other", key = "obsessed", value = "Tea")
                    .giftPreferenceLabel()
            }
        }
        composeTestRule.waitForIdle()
        assertEquals("Gift idea — other: obsessed · Tea", label)
    }
}
