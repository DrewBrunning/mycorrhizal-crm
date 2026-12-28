package com.mycorrhizal.crm.feature.timeline

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.mycorrhizal.crm.domain.repository.ActivityRepository
import com.mycorrhizal.crm.model.network.ActivitiesPage
import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.ActivityImage
import com.mycorrhizal.crm.model.network.ContactFlat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// M9 item 1: "reachability" proof for the Activities drawer entry — the real
// ActivitiesInboxScreenContent (not a placeholder) renders every contact's activities.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActivitiesInboxScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        uiState: ActivitiesInboxUiState,
        onActivityClick: (Int) -> Unit = {},
        onContactClick: (Int) -> Unit = {},
        onLoadMore: () -> Unit = {},
        onDelete: (Int) -> Unit = {},
        onRefresh: () -> Unit = {},
        darkTheme: Boolean = false,
        onLogFromLocation: (() -> Unit)? = null,
        onCreateActivity: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = darkTheme) {
                ActivitiesInboxScreenContent(
                    uiState = uiState,
                    onActivityClick = onActivityClick,
                    onContactClick = onContactClick,
                    onLoadMore = onLoadMore,
                    onDelete = onDelete,
                    onRefresh = onRefresh,
                    onLogFromLocation = onLogFromLocation,
                    onCreateActivity = onCreateActivity
                )
            }
        }
    }

    @Test
    fun `the location-history entry point is shown only when wired and fires on tap`() {
        var taps = 0
        setContent(
            ActivitiesInboxUiState(isLoading = false, geoPulseConfigured = true),
            onLogFromLocation = { taps++ }
        )
        composeTestRule.onNodeWithContentDescription("Log from location history").performClick()
        assertEquals(1, taps)
    }

    // Issue #2205: wired but GeoPulse not configured (or config fetch failed) -> hidden.
    @Test
    fun `no location-history entry point when GeoPulse is not configured`() {
        setContent(
            ActivitiesInboxUiState(isLoading = false, geoPulseConfigured = false),
            onLogFromLocation = {}
        )
        composeTestRule.onNodeWithContentDescription(
            "Log from location history"
        ).assertDoesNotExist()
    }

    @Test
    fun `no location-history entry point when GeoPulse is unavailable (embedded profile)`() {
        setContent(ActivitiesInboxUiState(isLoading = false), onLogFromLocation = null)
        composeTestRule.onNodeWithContentDescription(
            "Log from location history"
        ).assertDoesNotExist()
    }

    // Issue #2211 (web #2177): the page explains what an Activity is, in the empty
    // state and with a populated list, so new users can tell it from Occasions.
    @Test
    fun `explains what activities are in the empty state`() {
        setContent(ActivitiesInboxUiState(isLoading = false, activities = emptyList()))
        composeTestRule.onNodeWithText(ACTIVITIES_DESCRIPTION).assertIsDisplayed()
    }

    @Test
    fun `explains what activities are above a populated list`() {
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(
                    Activity(id = 1, title = "Coffee with Dana")
                )
            )
        )
        composeTestRule.onNodeWithText(ACTIVITIES_DESCRIPTION).assertIsDisplayed()
    }

    @Test
    fun `shows the empty state when there are no activities`() {
        setContent(ActivitiesInboxUiState(isLoading = false, activities = emptyList()))
        composeTestRule.onNodeWithText("No activities yet").assertIsDisplayed()
    }

    // Issue #3831: the all-activities page has its own add-activity affordance.
    @Test
    fun `the add activity FAB invokes onCreateActivity`() {
        var created = false
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(Activity(id = 1, title = "Coffee"))
            ),
            onCreateActivity = { created = true }
        )
        composeTestRule.onNodeWithContentDescription("New activity").performClick()
        assertEquals(true, created)
    }

    @Test
    fun `the empty state also offers creating the first activity`() {
        var created = false
        setContent(
            ActivitiesInboxUiState(isLoading = false, activities = emptyList()),
            onCreateActivity = { created = true }
        )
        composeTestRule.onNodeWithText("New activity").performClick()
        assertEquals(true, created)
    }

    @Test
    fun `an empty list with an error renders the error message`() {
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = emptyList(),
                error = ApiError.Client(400, "boom")
            )
        )
        composeTestRule.onNodeWithText("boom").assertIsDisplayed()
    }

    @Test
    fun `an activity row renders its type, location, and date subtitle`() {
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(
                    Activity(
                        id = 1,
                        title = "Coffee with Dana",
                        type = "visit",
                        location = "Berlin",
                        date = "2026-08-14T10:00:00Z"
                    )
                )
            )
        )
        composeTestRule.onNodeWithText("Visit · Berlin · 14.08.2026").assertIsDisplayed()
    }

    @Test
    fun `renders real activity content, not a placeholder`() {
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(
                    Activity(id = 1, title = "Coffee with Dana"),
                    Activity(id = 2, title = "Call with Carol")
                )
            )
        )
        composeTestRule.onNodeWithText("Coffee with Dana").assertIsDisplayed()
        composeTestRule.onNodeWithText("Call with Carol").assertIsDisplayed()
    }

    @Test
    fun `tapping an activity row invokes the click callback`() {
        var clickedId: Int? = null
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(Activity(id = 1, title = "Coffee with Dana"))
            ),
            onActivityClick = { clickedId = it }
        )
        composeTestRule.onNodeWithText("Coffee with Dana").performClick()
        assertEquals(1, clickedId)
    }

    @Test
    fun `a contact chip navigates to that contact, not the activity`() {
        var clickedActivityId: Int? = null
        var clickedContactId: Int? = null
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(
                    Activity(
                        id = 1,
                        title = "Coffee with Dana",
                        contacts = listOf(ContactFlat(id = 5, firstname = "Dana"))
                    )
                )
            ),
            onActivityClick = { clickedActivityId = it },
            onContactClick = { clickedContactId = it }
        )
        composeTestRule.onNodeWithText("Dana").performClick()
        assertEquals(5, clickedContactId)
        assertEquals(null, clickedActivityId)
    }

    @Test
    fun `a load more button appears with a next cursor and calls back on tap`() {
        var loadMoreCalls = 0
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(Activity(id = 1, title = "Coffee")),
                nextCursor = "cursor-2"
            ),
            onLoadMore = { loadMoreCalls++ }
        )
        composeTestRule.onNodeWithText("Load more").performClick()
        assertEquals(1, loadMoreCalls)
    }

    @Test
    fun `shows a loading skeleton while loading`() {
        setContent(ActivitiesInboxUiState(isLoading = true))
        composeTestRule.onNodeWithTag("activities-inbox-loading").assertIsDisplayed()
    }

    @Test
    fun `delete asks first -- tapping delete shows a confirmation and does not call onDelete`() {
        var deletedId: Int? = null
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(Activity(id = 7, title = "Coffee"))
            ),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Coffee").performClick()
        composeTestRule.onNodeWithText("Delete activity?").assertIsDisplayed()
        assertEquals(null, deletedId)
    }

    @Test
    fun `confirming the delete dialog calls onDelete with the activity id`() {
        var deletedId: Int? = null
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(Activity(id = 7, title = "Coffee"))
            ),
            onDelete = { deletedId = it }
        )
        composeTestRule.onNodeWithContentDescription("Delete Coffee").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()
        assertEquals(7, deletedId)
    }

    @Test
    fun `pulling down on the list invokes onRefresh`() {
        var refreshCalls = 0
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(Activity(id = 1, title = "Coffee"))
            ),
            onRefresh = { refreshCalls++ }
        )
        composeTestRule.onNodeWithTag("activities-inbox-list").performTouchInput { swipeDown() }
        composeTestRule.waitForIdle()
        assertEquals(1, refreshCalls)
    }

    // --- Issue #214: Compose semantics a11y sweep (the axe-core analog) -----

    private fun populatedState() = ActivitiesInboxUiState(
        isLoading = false,
        activities = listOf(
            Activity(
                id = 1,
                title = "Coffee with Dana",
                contacts = listOf(ContactFlat(id = 5, firstname = "Dana"))
            )
        )
    )

    @Test
    fun `activities inbox has no accessibility violations (light)`() {
        setContent(populatedState(), darkTheme = false)

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `activities inbox has no accessibility violations (dark)`() {
        setContent(populatedState(), darkTheme = true)

        composeTestRule.assertAccessibleSemantics()
    }

    // --- Top-level ActivitiesInboxScreen against a real ViewModel ------------
    //
    // `onDelete = viewModel::delete` / `onRefresh = viewModel::load` (lines
    // 75-76) are only evaluated when the real top-level screen wires a real
    // ViewModel; the stateless content tests above supply their own lambdas.
    @Test
    fun `top-level screen renders the view model's activities`() {
        val repository = mockk<ActivityRepository>()
        coEvery { repository.listAll() } returns Result.success(
            ActivitiesPage(
                activitiesRaw = listOf(Activity(id = 1, title = "Coffee with Dana")),
                nextCursor = null
            )
        )
        val viewModel = ActivitiesInboxViewModel(
            repository,
            unconfiguredGeoPulse(),
            FakeUnsentRepository()
        )

        composeTestRule.setContent {
            MycorrhizalTheme {
                ActivitiesInboxScreen(
                    onActivityClick = {},
                    onContactClick = {},
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Coffee with Dana").assertIsDisplayed()
    }

    // v1.6.0 parity with web's /activities page: a row shows its photos, badged
    // when private or secret; tapping one opens the viewer, not the form.
    @Test
    fun `an activity row shows its photos with the sensitivity badge`() {
        var opened = 0
        setContent(
            ActivitiesInboxUiState(
                isLoading = false,
                activities = listOf(Activity(id = 1, title = "Trip")),
                imagesByActivity = mapOf(
                    1 to listOf(ActivityImage(id = 9, activityId = 1, sensitivity = "secret"))
                )
            ),
            onActivityClick = { opened++ }
        )

        composeTestRule.onNodeWithText("Secret").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Activity photo").performClick()

        assertEquals(0, opened)
        composeTestRule.onNodeWithTag("image-sensitivity-normal").assertDoesNotExist()
    }
}

private const val ACTIVITIES_DESCRIPTION =
    "Activities are things that already happened \u2014 a call, a coffee, a message. " +
        "Log them here to keep each contact's history complete."
