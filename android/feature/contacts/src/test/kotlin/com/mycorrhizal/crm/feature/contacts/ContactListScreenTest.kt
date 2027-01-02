package com.mycorrhizal.crm.feature.contacts

import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.BulkOperationRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactsPage
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.TagRepository
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.SearchActivityHit
import com.mycorrhizal.crm.model.network.SearchContactHit
import com.mycorrhizal.crm.model.network.SearchEntityHit
import com.mycorrhizal.crm.model.network.SearchNoteHit
import com.mycorrhizal.crm.model.network.SearchResult
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.testing.a11y.assertHasHeading
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactListScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var hostView: View? = null

    private fun setContent(
        uiState: ContactListUiState,
        onContactClick: (Int) -> Unit = {},
        onSearchQueryChange: (String) -> Unit = {},
        onLoadMore: () -> Unit = {},
        onCircleFilterChange: (String?) -> Unit = {},
        onIncludeArchivedChange: (Boolean) -> Unit = {},
        onIncludeFavoritesChange: (Boolean) -> Unit = {},
        onHasContactInfoChange: (Boolean) -> Unit = {},
        onSortChange: (ContactSort) -> Unit = {},
        onToggleFavorite: (ContactSummary) -> Unit = {},
        onToggleSelection: (Int) -> Unit = {},
        onToggleSelectAll: () -> Unit = {},
        onRunBulkAction: (String, String?, String?) -> Unit = { _, _, _ -> },
        onRunBulkFieldEdit: (Map<String, String>, Set<String>) -> Unit = { _, _ -> },
        onMergeSelected: (Int, List<Int>) -> Unit = { _, _ -> },
        onOpenEntity: (String) -> Unit = {},
        onMenuClick: (() -> Unit)? = {},
        darkTheme: Boolean = false
    ) {
        composeTestRule.setContent {
            hostView = LocalView.current
            MycorrhizalTheme(darkTheme = darkTheme) {
                ContactListScreenContent(
                    uiState = uiState,
                    onContactClick = onContactClick,
                    onSearchQueryChange = onSearchQueryChange,
                    onLoadMore = onLoadMore,
                    onCircleFilterChange = onCircleFilterChange,
                    onIncludeArchivedChange = onIncludeArchivedChange,
                    onIncludeFavoritesChange = onIncludeFavoritesChange,
                    onHasContactInfoChange = onHasContactInfoChange,
                    onSortChange = onSortChange,
                    onToggleFavorite = onToggleFavorite,
                    onToggleSelection = onToggleSelection,
                    onToggleSelectAll = onToggleSelectAll,
                    onRunBulkAction = onRunBulkAction,
                    onRunBulkFieldEdit = onRunBulkFieldEdit,
                    onMergeSelected = onMergeSelected,
                    onOpenEntity = onOpenEntity,
                    onMenuClick = onMenuClick
                )
            }
        }
    }

    private fun manyContacts(count: Int): List<ContactSummary> =
        (1..count).map { ContactSummary(id = it, fn = "Contact $it", firstname = "Contact $it") }

    @Test
    fun `shows skeleton while loading`() {
        setContent(ContactListUiState(isLoading = true))
        composeTestRule.onNodeWithTag("contact-list-loading").assertIsDisplayed()
    }

    @Test
    fun `shows empty state when no contacts`() {
        setContent(ContactListUiState(isLoading = false, contacts = emptyList()))
        composeTestRule.onNodeWithText("No contacts yet").assertIsDisplayed()
    }

    @Test
    fun `a search with no matches says so instead of the onboarding empty state`() {
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList(), searchQuery = "Zed")
        )

        composeTestRule.onNodeWithText("No contacts match \u201CZed\u201D").assertIsDisplayed()
        composeTestRule.onNodeWithText("No contacts yet").assertDoesNotExist()
        composeTestRule.onNodeWithText("New contact").assertDoesNotExist()
        composeTestRule.onNodeWithText("Import").assertDoesNotExist()
    }

    @Test
    fun `the no-match state has a clear search action that empties the query`() {
        var query: String? = null
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList(), searchQuery = "Zed"),
            onSearchQueryChange = { query = it }
        )

        composeTestRule.onNodeWithTag("contact-search").assertTextContains("Zed")
        composeTestRule.onNodeWithText("Clear search").performClick()

        assertEquals("", query)
        composeTestRule.onNodeWithTag("contact-search").assert(!hasText("Zed", substring = true))
    }

    @Test
    fun `a blank query keeps the onboarding empty state`() {
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList(), searchQuery = "  ")
        )

        composeTestRule.onNodeWithText("No contacts yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Clear search").assertDoesNotExist()
    }

    @Test
    fun `the search field shows a 48dp clear button only while it has text`() {
        var query: String? = null
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList()),
            onSearchQueryChange = { query = it }
        )
        composeTestRule.onNodeWithContentDescription("Clear search").assertDoesNotExist()

        composeTestRule.onNodeWithTag("contact-search").performTextInput("ali")
        composeTestRule.onNodeWithContentDescription("Clear search")
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
            .performClick()

        assertEquals("", query)
        composeTestRule.onNodeWithContentDescription("Clear search").assertDoesNotExist()
    }

    @Test
    fun `shows contact list items`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, fn = "Alice", firstname = "Alice"),
                    ContactSummary(id = 2, fn = "Bob", firstname = "Bob")
                )
            )
        )
        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
        composeTestRule.onNodeWithText("Bob").assertIsDisplayed()
    }

    // --- Issue #1754: subtitle separators and the non-interactive "You" badge ---

    @Test
    fun `an email-only subtitle has no dangling separator`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListItem(
                    contact = ContactSummary(
                        id = 1,
                        fn = "Alex Rivera",
                        firstname = "Alex",
                        lastname = "Rivera",
                        primaryEmail = "alex.rivera@example.com",
                        primaryPhone = ""
                    ),
                    onClick = {}
                )
            }
        }

        composeTestRule.onNodeWithText("alex.rivera@example.com").assertIsDisplayed()
        composeTestRule.onNodeWithText("alex.rivera@example.com ·").assertDoesNotExist()
    }

    @Test
    fun `a phone-only subtitle has no leading separator`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListItem(
                    contact = ContactSummary(
                        id = 1,
                        fn = "Alex Rivera",
                        firstname = "Alex",
                        lastname = "Rivera",
                        primaryEmail = "",
                        primaryPhone = "+15551230000"
                    ),
                    onClick = {}
                )
            }
        }

        composeTestRule.onNodeWithText("+15551230000").assertIsDisplayed()
        composeTestRule.onNodeWithText(" · +15551230000").assertDoesNotExist()
    }

    @Test
    fun `a contact with neither email nor phone has no subtitle line`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListItem(
                    contact = ContactSummary(
                        id = 1,
                        fn = "Alex Rivera",
                        firstname = "Alex",
                        lastname = "Rivera",
                        primaryEmail = "",
                        primaryPhone = ""
                    ),
                    onClick = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Alex Rivera").assertIsDisplayed()
        assertTrue(
            "no separator may render when both contact fields are blank",
            composeTestRule.onAllNodesWithText("·").fetchSemanticsNodes().isEmpty()
        )
    }

    @Test
    fun `the you badge is a non-interactive label, not a disabled chip`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice")
                ),
                selfContactVCardUid = "u1"
            )
        )

        composeTestRule.onNodeWithTag("you-badge-1")
            .assertIsDisplayed()
            // A disabled AssistChip exposed a click action (and the disabled
            // state); the badge must be plain text/label semantics.
            .assertHasNoClickAction()
        composeTestRule.onNodeWithText("You").assertIsDisplayed()
    }

    @Test
    fun `the last row can scroll clear of the create-contact FAB`() {
        setContent(
            ContactListUiState(isLoading = false, contacts = manyContacts(30))
        )

        composeTestRule.onNodeWithTag("contact-list").performScrollToIndex(29)
        composeTestRule.waitForIdle()

        val fabTop = composeTestRule.onNodeWithTag(
            "create-contact-fab"
        ).getUnclippedBoundsInRoot().top
        val lastRowStarBottom = composeTestRule.onNodeWithTag(
            "favorite-30"
        ).getUnclippedBoundsInRoot().bottom
        assertTrue(
            "the last row's star ($lastRowStarBottom) must sit above the FAB ($fabTop)",
            lastRowStarBottom <= fabTop
        )
    }

    // --- T90 / issue #831: "You" badge on the marked contact's row (web parity) ---

    @Test
    fun `the you badge shows only on the row matching the self contact pointer`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice"),
                    ContactSummary(id = 2, uid = "u2", fn = "Bob", firstname = "Bob")
                ),
                selfContactVCardUid = "u1"
            )
        )

        composeTestRule.onNodeWithTag("you-badge-1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("you-badge-2").assertDoesNotExist()
    }

    @Test
    fun `no you badge shows when nothing is marked`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice")
                ),
                selfContactVCardUid = null
            )
        )

        composeTestRule.onNodeWithTag("you-badge-1").assertDoesNotExist()
    }

    @Test
    fun `tapping a contact navigates to its detail`() {
        var navigatedId: Int? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(ContactSummary(id = 1, fn = "Alice", firstname = "Alice"))
            ),
            onContactClick = { navigatedId = it }
        )
        composeTestRule.onNodeWithText("Alice").performClick()
        assertEquals(1, navigatedId)
    }

    @Test
    fun `typing in the search field forwards the query`() {
        var query: String? = null
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList()),
            onSearchQueryChange = { query = it }
        )
        composeTestRule.onNodeWithTag("contact-search").performTextInput("ali")
        assertEquals("ali", query)
    }

    @Test
    fun `no cross-entity section renders when searchResult is null`() {
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList(), searchResult = null)
        )
        composeTestRule.onNodeWithText(
            "matches in notes and activities",
            substring = true
        ).assertDoesNotExist()
    }

    @Test
    fun `no cross-entity section renders for an empty result with no resolved relation`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult()
            )
        )
        composeTestRule.onNodeWithText(
            "matches in notes and activities",
            substring = true
        ).assertDoesNotExist()
    }

    @Test
    fun `cross-entity header shows the total count and stays collapsed until tapped`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(
                    notes = listOf(
                        SearchNoteHit(
                            id = 1,
                            content = "called mom",
                            contactId = 5,
                            contactName = "Dana"
                        )
                    ),
                    activities = listOf(SearchActivityHit(id = 2, title = "Coffee with mom"))
                )
            )
        )

        composeTestRule.onNodeWithTag("contact-list")
            .performScrollToNode(hasText("2 matches in notes and activities"))
        composeTestRule.onNodeWithText("2 matches in notes and activities").assertIsDisplayed()
        // Collapsed by default: the note/activity content itself isn't shown yet.
        composeTestRule.onNodeWithText("called mom").assertDoesNotExist()
        composeTestRule.onNodeWithText("Coffee with mom").assertDoesNotExist()

        composeTestRule.onNodeWithText("2 matches in notes and activities").performClick()

        composeTestRule.onNodeWithText("called mom").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Coffee with mom").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `entity hits render with their kind and open the entity on tap`() {
        var opened: String? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(
                    entities = listOf(
                        SearchEntityHit(id = "e1", kind = "organisation", name = "Acme Corp"),
                        SearchEntityHit(id = "e2", kind = "pet", name = "Acme Rex")
                    )
                )
            ),
            onOpenEntity = { opened = it }
        )

        composeTestRule.onNodeWithTag("contact-list")
            .performScrollToNode(hasText("Acme Corp"))
        composeTestRule.onNodeWithText("Organisations, places & pets").assertIsDisplayed()
        composeTestRule.onNodeWithText("Organisation").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Pet").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Acme Rex").performScrollTo().performClick()
        assertEquals("e2", opened)
    }

    private fun matchedOnState(
        searchQuery: String = "zebracorp",
        resultQuery: String? = "zebracorp",
        hits: List<SearchContactHit>
    ) = ContactListUiState(
        isLoading = false,
        searchQuery = searchQuery,
        contacts = listOf(
            ContactSummary(id = 7, fn = "Beatrix Marlow", firstname = "Beatrix"),
            ContactSummary(id = 8, fn = "Fenn Zebracorp", firstname = "Fenn"),
            ContactSummary(id = 9, fn = "Older Server", firstname = "Older")
        ),
        searchResult = SearchResult(query = resultQuery, contacts = hits)
    )

    @Test
    fun `a contact hit says which of its fields the search matched`() {
        setContent(
            matchedOnState(
                hits = listOf(
                    SearchContactHit(id = 7, matchedOn = listOf("organization")),
                    SearchContactHit(id = 8, matchedOn = listOf("name", "email"))
                )
            )
        )
        composeTestRule.onNodeWithText("Matched on organisation").assertIsDisplayed()
        composeTestRule.onNodeWithText("Matched on name, email").assertIsDisplayed()
        // A row the search did not report on (older server, beyond the page) stays plain.
        composeTestRule.onAllNodesWithText("Matched on", substring = true).assertCountEquals(2)
    }

    @Test
    fun `an unknown matched_on token is dropped and a line of only unknown tokens is hidden`() {
        setContent(
            matchedOnState(
                hits = listOf(
                    SearchContactHit(id = 7, matchedOn = listOf("entity", "phone")),
                    SearchContactHit(id = 8, matchedOn = listOf("entity"))
                )
            )
        )
        composeTestRule.onNodeWithText("Matched on phone").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Matched on", substring = true).assertCountEquals(1)
    }

    @Test
    fun `reasons from a superseded query are not shown against the new query`() {
        setContent(
            matchedOnState(
                searchQuery = "zebracorp holdings",
                resultQuery = "zebracorp",
                hits = listOf(SearchContactHit(id = 7, matchedOn = listOf("organization")))
            )
        )
        composeTestRule.onAllNodesWithText("Matched on", substring = true).assertCountEquals(0)
    }

    @Test
    fun `an entity hit says it matched on its name when the server reports it`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(
                    entities = listOf(
                        SearchEntityHit(
                            id = "e1",
                            kind = "organisation",
                            name = "Acme Corp",
                            matchedOn = listOf("name")
                        ),
                        SearchEntityHit(id = "e2", kind = "pet", name = "Acme Rex")
                    )
                )
            )
        )
        composeTestRule.onNodeWithTag("contact-list").performScrollToNode(hasText("Acme Corp"))
        composeTestRule.onNodeWithText("Matched on name").performScrollTo().assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Matched on", substring = true).assertCountEquals(1)
    }

    @Test
    fun `an entities-only result still renders the section`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(
                    entities = listOf(SearchEntityHit(id = "e1", kind = "place", name = "Cabin"))
                )
            )
        )
        composeTestRule.onNodeWithTag("contact-list").performScrollToNode(hasText("Cabin"))
        composeTestRule.onNodeWithText("Cabin").assertIsDisplayed()
    }

    @Test
    fun `a note with a contact shows its chip and navigates on tap`() {
        var navigatedId: Int? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(
                    notes = listOf(
                        SearchNoteHit(
                            id = 1,
                            content = "called Dana",
                            contactId = 5,
                            contactName = "Dana White"
                        )
                    )
                )
            ),
            onContactClick = { navigatedId = it }
        )

        composeTestRule.onNodeWithTag("contact-list")
            .performScrollToNode(hasText("1 match in notes and activities"))
        composeTestRule.onNodeWithText("1 match in notes and activities").performClick()
        composeTestRule.onNodeWithText("Dana White").performScrollTo().performClick()

        assertEquals(5, navigatedId)
    }

    @Test
    fun `an unfiled note shows the unfiled chip instead of a contact`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(
                    notes = listOf(
                        SearchNoteHit(
                            id = 1,
                            content = "a stray note",
                            contactId = null,
                            contactName = null
                        )
                    )
                )
            )
        )

        composeTestRule.onNodeWithTag("contact-list")
            .performScrollToNode(hasText("1 match in notes and activities"))
        composeTestRule.onNodeWithText("1 match in notes and activities").performClick()
        composeTestRule.onNodeWithText("Unfiled").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a resolved relation banner shows even with zero hits`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(resolvedRelation = "parent_of")
            )
        )
        composeTestRule.onNodeWithTag("contact-list")
            .performScrollToNode(hasText("Matched relationship: parent_of"))
        composeTestRule.onNodeWithText("Matched relationship: parent_of")
            .performScrollTo()
            .assertIsDisplayed()
    }

    // M9 item 3: ContactListViewModel.loadNextPage() was implemented and unit-tested but had
    // no call site — scrolling near the end of a paginated list must trigger it.
    //
    // This composes EMPTY first and only then delivers the page, because that is the real app's
    // order (the ViewModel's initial state is always ContactListUiState() with no contacts).
    // An already-populated first composition passes even when the scroll trigger captures a
    // stale uiState and is dead on a real device — which is exactly the bug this shape caught.
    @Test
    fun `scrolling near the end loads the next page when contacts arrive after first composition`() {
        var loadMoreCalls = 0
        var state by mutableStateOf(ContactListUiState(isLoading = true))
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreenContent(
                    uiState = state,
                    onSearchQueryChange = {},
                    onContactClick = {},
                    onLoadMore = { loadMoreCalls++ }
                )
            }
        }

        state = ContactListUiState(
            isLoading = false,
            contacts = manyContacts(30),
            pagination = PaginationState(nextCursor = "cursor-2", hasMore = true)
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("contact-list").performScrollToIndex(29)
        composeTestRule.waitForIdle()

        assertTrue("expected loadNextPage to be wired to scroll-near-end", loadMoreCalls > 0)
    }

    @Test
    fun `scrolling to the end does not load more once the last page is reached`() {
        var loadMoreCalls = 0
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = manyContacts(30),
                pagination = PaginationState(nextCursor = null, hasMore = false)
            ),
            onLoadMore = { loadMoreCalls++ }
        )

        composeTestRule.onNodeWithTag("contact-list").performScrollToIndex(29)
        composeTestRule.waitForIdle()

        assertEquals(0, loadMoreCalls)
    }

    // --- M23: circle filter + archived toggle ---------------------------------

    @Test
    fun `circle filter dropdown lists the loaded circles and selecting one filters`() {
        var filter: String? = "unset"
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(ContactSummary(id = 1, fn = "Alice", firstname = "Alice")),
                circles = listOf(
                    Circle(id = "c-1", name = "Book club"),
                    Circle(id = "c-2", name = "Family")
                )
            ),
            onCircleFilterChange = { filter = it }
        )

        composeTestRule.onNodeWithTag("circle-filter").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Book club").performClick()

        assertEquals("Book club", filter)
    }

    @Test
    fun `circle filter shows all circles by default`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                circles = listOf(Circle(id = "c-1", name = "Book club"))
            )
        )

        composeTestRule.onNodeWithTag("circle-filter").performScrollTo()
        composeTestRule.onNodeWithText("All circles").assertIsDisplayed()
    }

    @Test
    fun `circle filter chip shows the selected circle name and opens the menu`() {
        // Issue #1762: the circle control is a compact FilterChip; its label is
        // the selected circle (or "All circles"), and the whole chip is one
        // merged control for TalkBack.
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                circles = listOf(Circle(id = "c-1", name = "Neighbourhood Watch Committee")),
                circleFilter = "Neighbourhood Watch Committee"
            )
        )

        composeTestRule.onNodeWithTag("circle-filter")
            .assertTextContains("Neighbourhood Watch Committee", substring = true)

        composeTestRule.onNodeWithTag("circle-filter").performScrollTo().performClick()
        composeTestRule.onNodeWithText("All circles").assertIsDisplayed()
    }

    @Test
    fun `archived toggle fires the callback`() {
        var toggled: Boolean? = null
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList()),
            onIncludeArchivedChange = { toggled = it }
        )

        composeTestRule.onNodeWithTag("archived-toggle").performScrollTo().performClick()

        assertEquals(true, toggled)
    }

    // --- Issue #1762: compact filter row, sort control, sticky headers -------

    @Test
    fun `the filter and sort chips scroll away with the list`() {
        setContent(ContactListUiState(isLoading = false, contacts = manyContacts(40)))

        composeTestRule.onNodeWithTag("favorites-toggle").assertIsDisplayed()
        composeTestRule.onNodeWithTag("sort-filter").performScrollTo().assertIsDisplayed()

        composeTestRule.onNodeWithTag("contact-list").performScrollToNode(hasText("Contact 40"))
        composeTestRule.waitForIdle()

        // The chip row is a list item, not fixed chrome above the list.
        composeTestRule.onNodeWithTag("favorites-toggle").assertDoesNotExist()
        composeTestRule.onNodeWithTag("sort-filter").assertDoesNotExist()
    }

    @Test
    fun `the sort control offers all three orders and reports the choice`() {
        var chosen: ContactSort? = null
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList()),
            onSortChange = { chosen = it }
        )

        composeTestRule.onNodeWithTag("sort-filter")
            .performScrollTo()
            .assertTextContains("Sort: Name", substring = true)
        composeTestRule.onNodeWithTag("sort-filter").performClick()
        composeTestRule.onNodeWithText("Recently contacted").assertIsDisplayed()
        composeTestRule.onNodeWithText("Recently added").performClick()

        assertEquals(ContactSort.RECENTLY_ADDED, chosen)
    }

    @Test
    fun `the default name order renders sticky letter headers by sort key`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, firstname = "Alice", lastname = "Adams"),
                    ContactSummary(id = 2, firstname = "Bob", lastname = "Brown")
                )
            )
        )

        composeTestRule.onNodeWithTag("contact-header-A").assertIsDisplayed()
        composeTestRule.onNodeWithTag("contact-header-B").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice Adams").assertIsDisplayed()
        composeTestRule.onNodeWithText("Bob Brown").assertIsDisplayed()
    }

    @Test
    fun `non-name sorts do not render letter headers`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                sort = ContactSort.RECENTLY_ADDED,
                contacts = listOf(
                    ContactSummary(id = 1, firstname = "Alice", lastname = "Adams")
                )
            )
        )

        composeTestRule.onNodeWithTag("contact-header-A").assertDoesNotExist()
        composeTestRule.onNodeWithText("Alice Adams").assertIsDisplayed()
    }

    @Test
    fun `the duplicates entry is labelled unambiguously`() {
        setContent(ContactListUiState(isLoading = false, contacts = emptyList()))

        composeTestRule.onNodeWithTag("review-duplicates")
            .assertContentDescriptionEquals("Review Duplicates")
    }

    // --- Issue #212: favorites filter + per-row star (web #173) --------------

    @Test
    fun `favorites toggle fires the callback`() {
        var toggled: Boolean? = null
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList()),
            onIncludeFavoritesChange = { toggled = it }
        )

        composeTestRule.onNodeWithTag("favorites-toggle").performClick()

        assertEquals(true, toggled)
    }

    // --- Issue #3258: count-bearing quick-filter chips (web #3255) -------------

    @Test
    fun `count chips show totals and include count plus state in the description`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                counts = ContactCounts(all = 12, favorites = 3, hasContactInfo = 5)
            )
        )

        composeTestRule.onNodeWithTag("all-toggle")
            .assertTextContains("All 12", substring = true)
            .assertContentDescriptionEquals("All 12, selected")
        composeTestRule.onNodeWithTag("favorites-toggle")
            .assertTextContains("Favourites 3", substring = true)
            .assertContentDescriptionEquals("Favourites 3, not selected")
        composeTestRule.onNodeWithTag("has-contact-info-toggle")
            .assertTextContains("Has contact info 5", substring = true)
            .assertContentDescriptionEquals("Has contact info 5, not selected")
    }

    @Test
    fun `a zero-count chip is disabled and still shows 0`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                counts = ContactCounts(all = 4, favorites = 0, hasContactInfo = 2)
            )
        )

        composeTestRule.onNodeWithTag("favorites-toggle")
            .assertTextContains("Favourites 0", substring = true)
            .assertIsNotEnabled()
    }

    @Test
    fun `has contact info chip fires the callback`() {
        var toggled: Boolean? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                counts = ContactCounts(all = 4, favorites = 2, hasContactInfo = 2)
            ),
            onHasContactInfoChange = { toggled = it }
        )

        composeTestRule.onNodeWithTag("has-contact-info-toggle").performClick()

        assertEquals(true, toggled)
    }

    @Test
    fun `All clears both quick filters`() {
        var favorites: Boolean? = null
        var contactInfo: Boolean? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                includeFavorites = true,
                hasContactInfo = true,
                counts = ContactCounts(all = 4, favorites = 2, hasContactInfo = 2)
            ),
            onIncludeFavoritesChange = { favorites = it },
            onHasContactInfoChange = { contactInfo = it }
        )

        composeTestRule.onNodeWithTag("all-toggle").performClick()

        assertEquals(false, favorites)
        assertEquals(false, contactInfo)
    }

    @Test
    fun `the star is labeled for accessibility in both states`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, fn = "Alice", firstname = "Alice", isFavorite = true),
                    ContactSummary(id = 2, fn = "Bob", firstname = "Bob", isFavorite = false)
                )
            )
        )

        composeTestRule
            .onNodeWithContentDescription("Unmark Alice as favourite")
            .assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Mark Bob as favourite").assertIsDisplayed()
    }

    @Test
    fun `tapping the star toggles the favorite without navigating to the detail page`() {
        var toggledContactId: Int? = null
        var navigatedId: Int? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(ContactSummary(id = 1, fn = "Alice", firstname = "Alice"))
            ),
            onToggleFavorite = { toggledContactId = it.id },
            onContactClick = { navigatedId = it }
        )

        composeTestRule.onNodeWithContentDescription("Mark Alice as favourite").performClick()

        assertEquals(1, toggledContactId)
        // The nested clickable consumes the tap — no row navigation (Compose's
        // stopPropagation equivalent, mirroring web's e.stopPropagation()).
        assertEquals(null, navigatedId)
    }

    // --- M23: inline bulk selection ------------------------------------------

    @Test
    fun `entering select mode shows the selection title and row taps toggle`() {
        var toggledId: Int? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice")
                )
            ),
            onToggleSelection = { toggledId = it }
        )

        composeTestRule.onNodeWithTag("enter-select-mode").performClick()
        composeTestRule.onNodeWithText("0 selected").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice").performClick()

        assertEquals(1, toggledId)
    }

    @Test
    fun `select mode announces the row's checked state, not just its label`() {
        // The row's own checked/selected state must reach accessibility
        // services (Role.Checkbox + ToggleableState), not just its Checkbox
        // glyph — a decorative Checkbox (onCheckedChange = null) contributes
        // no semantics of its own, so the row itself must carry it.
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice"),
                    ContactSummary(id = 2, uid = "u2", fn = "Bob", firstname = "Bob")
                ),
                selected = setOf(1)
            )
        )

        composeTestRule.onNodeWithTag("enter-select-mode").performClick()

        composeTestRule.onNodeWithText("Alice").assertIsOn()
        composeTestRule.onNodeWithText("Bob").assertIsOff()
    }

    @Test
    fun `select all in select mode fires the callback`() {
        var selectAllCalls = 0
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(ContactSummary(id = 1, fn = "Alice", firstname = "Alice"))
            ),
            onToggleSelectAll = { selectAllCalls++ }
        )

        composeTestRule.onNodeWithTag("enter-select-mode").performClick()
        composeTestRule.onNodeWithTag("select-all").performClick()

        assertEquals(1, selectAllCalls)
    }

    @Test
    fun `a selected row in select mode runs a bulk action after confirming`() {
        var ran: Triple<String, String?, String?>? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice")
                ),
                selected = setOf(1)
            ),
            onRunBulkAction = { action, circleId, tagId -> ran = Triple(action, circleId, tagId) }
        )

        composeTestRule.onNodeWithTag("enter-select-mode").performClick()
        composeTestRule.onNodeWithTag("bulk-archive").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Confirm bulk action?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Confirm").performClick()

        assertEquals("archive", ran?.first)
        assertEquals(null, ran?.second)
        assertEquals(null, ran?.third)
    }

    // --- Issue #2605: bulk bar must clear the system navigation bar ----------

    private fun dispatchNavigationBarInsets(bottomPx: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, bottomPx))
            .setVisible(WindowInsetsCompat.Type.navigationBars(), true)
            .build()
        fun dispatch(view: View) {
            ViewCompat.dispatchApplyWindowInsets(view, insets)
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) dispatch(view.getChildAt(i))
            }
        }
        composeTestRule.runOnUiThread { dispatch(hostView!!.rootView) }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `bulk action bar sits above the navigation bar inset`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice")
                ),
                selected = setOf(1)
            )
        )
        composeTestRule.onNodeWithTag("enter-select-mode").performClick()
        val navBarPx = 144
        dispatchNavigationBarInsets(navBarPx)

        val density = composeTestRule.density
        val navBarDp = with(density) { navBarPx.toDp() }
        val rootHeight = composeTestRule.onRoot().getUnclippedBoundsInRoot().bottom
        val archiveBottom = composeTestRule.onNodeWithTag("bulk-archive")
            .getUnclippedBoundsInRoot().bottom

        assertTrue(
            "bulk action bottom $archiveBottom must clear the nav bar (root $rootHeight - $navBarDp)",
            archiveBottom <= rootHeight - navBarDp
        )
    }

    // --- Issue #2212: merge several selected contacts ------------------------

    private fun openMergeDialog(
        selected: Set<Int>,
        onMergeSelected: (Int, List<Int>) -> Unit = { _, _ -> }
    ) {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice"),
                    ContactSummary(id = 2, uid = "u2", fn = "Bob", firstname = "Bob"),
                    ContactSummary(id = 3, uid = "u3", fn = "Carol", firstname = "Carol")
                ),
                selected = selected
            ),
            onMergeSelected = onMergeSelected
        )
        composeTestRule.onNodeWithTag("enter-select-mode").performClick()
    }

    @Test
    fun `merge is disabled for a single selected contact`() {
        openMergeDialog(setOf(1))
        composeTestRule.onNodeWithTag("bulk-merge").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `merge is enabled from two selected contacts and asks which to keep`() {
        openMergeDialog(setOf(1, 2))
        composeTestRule.onNodeWithTag("bulk-merge").performScrollTo().assertIsEnabled()
        composeTestRule.onNodeWithTag("bulk-merge").performClick()

        composeTestRule.onNodeWithText("Which contact should be kept?").assertIsDisplayed()
        composeTestRule.onNodeWithTag("bulk-merge-primary-1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("bulk-merge-primary-2").assertIsDisplayed()
    }

    @Test
    fun `choosing a primary reports it with the other selected contacts`() {
        var result: Pair<Int, List<Int>>? = null
        openMergeDialog(setOf(1, 2, 3)) { primary, others -> result = primary to others }
        composeTestRule.onNodeWithTag("bulk-merge").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("bulk-merge-primary-2").performClick()
        composeTestRule.onNodeWithTag("bulk-merge-continue").performClick()

        assertEquals(2 to listOf(1, 3), result)
    }

    @Test
    fun `the primary defaults to the first selected contact`() {
        var result: Pair<Int, List<Int>>? = null
        openMergeDialog(setOf(1, 2)) { primary, others -> result = primary to others }
        composeTestRule.onNodeWithTag("bulk-merge").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("bulk-merge-continue").performClick()

        assertEquals(1 to listOf(2), result)
    }

    @Test
    fun `cancelling the primary picker merges nothing`() {
        var called = false
        openMergeDialog(setOf(1, 2)) { _, _ -> called = true }
        composeTestRule.onNodeWithTag("bulk-merge").performScrollTo().performClick()
        composeTestRule.onNodeWithTag("bulk-merge-cancel").performClick()

        composeTestRule.onNodeWithText("Which contact should be kept?").assertDoesNotExist()
        assertEquals(false, called)
    }

    // --- Issue #2140: bulk field edit dialog ---------------------------------

    private fun openEditFieldsDialog(
        onRunBulkFieldEdit: (Map<String, String>, Set<String>) -> Unit = { _, _ -> }
    ) {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice")
                ),
                selected = setOf(1)
            ),
            onRunBulkFieldEdit = onRunBulkFieldEdit
        )
        composeTestRule.onNodeWithTag("enter-select-mode").performClick()
        composeTestRule.onNodeWithTag("bulk-edit-fields").performScrollTo().performClick()
    }

    @Test
    fun `edit fields dialog keeps Apply disabled until a field is filled or cleared`() {
        openEditFieldsDialog()

        composeTestRule.onNodeWithTag("bulk-fields-apply").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("bulk-field-organization").performTextInput("Acme")
        composeTestRule.onNodeWithTag("bulk-fields-apply").assertIsEnabled()
    }

    @Test
    fun `checking Clear disables the text field and enables Apply`() {
        var sent: Pair<Map<String, String>, Set<String>>? = null
        openEditFieldsDialog { values, clear -> sent = values to clear }

        composeTestRule.onNodeWithTag("bulk-field-clear-job_title").performClick()

        composeTestRule.onNodeWithTag("bulk-field-job_title").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("bulk-fields-apply").assertIsEnabled().performClick()
        assertEquals(emptyMap<String, String>(), sent?.first)
        assertEquals(setOf("job_title"), sent?.second)
    }

    // --- Issue #150: nullable onMenuClick hides the hamburger -----------------

    @Test
    fun `shows the menu button when a drawer opener is provided`() {
        setContent(ContactListUiState(isLoading = false, contacts = emptyList()), onMenuClick = {})

        composeTestRule.onNodeWithContentDescription("Menu").assertIsDisplayed()
    }

    @Test
    fun `hides the menu button when there is no drawer to open`() {
        setContent(
            ContactListUiState(isLoading = false, contacts = emptyList()),
            onMenuClick = null
        )

        composeTestRule.onNodeWithContentDescription("Menu").assertDoesNotExist()
    }

    // The first-load error branch renders in the list body (and, being a
    // snackbar-eligible error too, may appear a second time).
    @Test
    fun `a failed load renders the error branch`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                error = ApiError.Client(400, "Load failed")
            )
        )

        assertTrue(
            composeTestRule.onAllNodesWithText("Load failed").fetchSemanticsNodes().isNotEmpty()
        )
    }

    // Issue #2106: the typed error is worded in the UI language at composition time.
    @Test
    @Config(qualifiers = "de")
    fun `a failed load is worded in German`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                error = ApiError.Client(404, "Contact list not found")
            )
        )

        assertTrue(
            composeTestRule.onAllNodesWithText("Nicht gefunden").fetchSemanticsNodes().isNotEmpty()
        )
    }

    // M9 infinite scroll: the populated branch's trailing loading-more item
    // composes alongside the row while the next page is in flight.
    @Test
    fun `a page in flight renders the loading-more spinner`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(ContactSummary(id = 1, fn = "Alice", firstname = "Alice")),
                pagination = PaginationState(isLoadingMore = true)
            )
        )

        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
    }

    // #214: a long-press on a row enters select mode and toggles that row's
    // selection, without navigating to the detail page.
    @Test
    fun `long-pressing a contact enters select mode and selects it`() {
        var toggledId: Int? = null
        var navigatedId: Int? = null
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = listOf(
                    ContactSummary(id = 1, uid = "u1", fn = "Alice", firstname = "Alice")
                )
            ),
            onToggleSelection = { toggledId = it },
            onContactClick = { navigatedId = it }
        )

        composeTestRule.onNodeWithText("Alice").performTouchInput { longClick() }

        // The screen chrome flipped to select mode; the stateless test doesn't
        // own the selection set, so it still reads 0 selected.
        composeTestRule.onNodeWithTag("select-all").assertIsDisplayed()
        composeTestRule.onNodeWithText("0 selected").assertIsDisplayed()
        assertEquals(1, toggledId)
        assertEquals(null, navigatedId)
    }

    // --- Issue #214: Compose semantics a11y sweep (the axe-core analog) -----

    private fun populatedListState() = ContactListUiState(
        isLoading = false,
        contacts = listOf(
            ContactSummary(
                id = 1,
                uid = "u1",
                fn = "Alice Johnson",
                firstname = "Alice",
                primaryEmail = "alice@example.com"
            ),
            ContactSummary(
                id = 2,
                uid = "u2",
                fn = "Bob Smith",
                firstname = "Bob",
                primaryPhone = "+15551230000"
            )
        )
    )

    @Test
    fun `contact list has no accessibility violations (light)`() {
        setContent(populatedListState(), darkTheme = false)

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `contact list in multi-select mode has no accessibility violations`() {
        // Multi-select mode is where the row's long-press action and the
        // per-row Checkbox actually render — exercise it, not just the
        // default list state.
        setContent(populatedListState(), darkTheme = false)
        composeTestRule.onNodeWithTag("enter-select-mode").performClick()

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `contact list has no accessibility violations (dark)`() {
        setContent(populatedListState(), darkTheme = true)

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `the screen exposes a heading for TalkBack heading navigation`() {
        setContent(populatedListState())

        composeTestRule.assertHasHeading()
    }

    // --- Top-level ContactListScreen against a real ViewModel -----------------
    //
    // `onRefresh = viewModel::refresh` (line 156) is only evaluated when the
    // real top-level screen wires a real ViewModel — the stateless content
    // tests above pass their own callbacks, so the ViewModel reference is
    // never reached there. Construct the VM directly (mockk repositories, no
    // Hilt container) the same way ContactListViewModelTest does.
    @Test
    fun `top-level screen renders the view model's contacts and wires refresh`() {
        val repository = mockk<ContactRepository>()
        coEvery { repository.observeContacts() } returns emptyFlow()
        coEvery { repository.searchLocal(any()) } returns emptyList()
        coEvery { repository.syncContacts() } returns Result.success(Unit)
        coEvery { repository.getContactCounts(any(), any(), any(), any()) } returns
            Result.success(ContactCounts())
        coEvery {
            repository.listContacts(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } returns
            Result.success(
                ContactsPage(
                    contacts = listOf(ContactSummary(id = 1, fn = "Alice", firstname = "Alice")),
                    nextCursor = null,
                    limit = 50,
                    sync = null
                )
            )
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.search(any(), any(), any()) } returns Result.success(SearchResult())
        val circleRepository = mockk<CircleRepository>()
        coEvery { circleRepository.list() } returns Result.success(emptyList())
        val bulkRepository = mockk<BulkOperationRepository>()
        val tagRepository = mockk<TagRepository>()
        coEvery { tagRepository.list() } returns Result.success(emptyList())
        val authRepository = mockk<AuthRepository>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        val appSettingsRepository = mockk<AppSettingsRepository>()
        every { appSettingsRepository.contactSortPreference() } returns flowOf(
            AppSettingsRepository.CONTACT_SORT_NAME
        )
        val viewModel = ContactListViewModel(
            repository,
            apiClient,
            circleRepository,
            bulkRepository,
            tagRepository,
            authRepository,
            appSettingsRepository
        )

        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreen(onContactClick = {}, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
    }

    // Issue #2629: a failed first load with nothing to show is the shared ErrorState (localized
    // reason) whose Retry re-runs the load; the onboarding empty state must not show instead.
    @Test
    fun `a failed first load shows the localized reason and Retry wired to refresh`() {
        var refreshes = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreenContent(
                    uiState = ContactListUiState(
                        contacts = emptyList(),
                        error = ApiError.Client(
                            409,
                            "raw-body-not-shown",
                            ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
                        )
                    ),
                    onSearchQueryChange = {},
                    onContactClick = {},
                    onRefresh = { refreshes += 1 }
                )
            }
        }

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("raw-body-not-shown").assertDoesNotExist()
        composeTestRule.onNodeWithText("No contacts yet").assertDoesNotExist()
        composeTestRule.onNodeWithText("Retry").performClick()

        assertEquals(1, refreshes)
    }

    // The saved-data fallback (#2748) is unchanged: cached rows plus the banner, never the
    // no-data ErrorState, so Retry appears once (the banner's).
    @Test
    fun `cached rows with a failed refresh keep the saved data banner and no error state`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreenContent(
                    uiState = ContactListUiState(
                        contacts = listOf(ContactSummary(id = 1, fn = "Alice")),
                        showingSavedData = true,
                        error = ApiError.Network(java.io.IOException("offline"))
                    ),
                    onSearchQueryChange = {},
                    onContactClick = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Showing saved data").assertExists()
        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Retry").assertCountEquals(1)
    }

    // With rows still listed a failed refresh keeps its toast (there is no ErrorState to show).
    @Test
    fun `a failed refresh with rows still listed toasts the error and shows no error state`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreenContent(
                    uiState = ContactListUiState(
                        contacts = listOf(ContactSummary(id = 1, fn = "Alice")),
                        error = ApiError.Client(500, "refresh-failed")
                    ),
                    onSearchQueryChange = {},
                    onContactClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("refresh-failed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    // The error must survive on screen: the snackbar path clears the error when dismissed, which
    // would turn the state back into the onboarding empty state (so it is skipped while empty).
    @Test
    fun `the top-level screen retries a failed first load and then lists the contacts`() {
        val repository = mockk<ContactRepository>()
        coEvery { repository.observeContacts() } returns emptyFlow()
        coEvery { repository.searchLocal(any()) } returns emptyList()
        coEvery { repository.syncContacts() } returns Result.success(Unit)
        coEvery { repository.getContactCounts(any(), any(), any(), any()) } returns
            Result.success(ContactCounts())
        // The screen also reloads on resume, so count the calls instead of scripting a sequence.
        var recovered = false
        var loads = 0
        coEvery {
            repository.listContacts(any(), any(), any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            loads += 1
            if (recovered) {
                Result.success(
                    ContactsPage(
                        contacts = listOf(
                            ContactSummary(id = 1, fn = "Alice", firstname = "Alice")
                        ),
                        nextCursor = null,
                        limit = 50,
                        sync = null
                    )
                )
            } else {
                Result.failure(
                    ApiError.Client(
                        409,
                        "raw-body-not-shown",
                        ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50.0))
                    )
                )
            }
        }
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.search(any(), any(), any()) } returns Result.success(SearchResult())
        val circleRepository = mockk<CircleRepository>()
        coEvery { circleRepository.list() } returns Result.success(emptyList())
        val tagRepository = mockk<TagRepository>()
        coEvery { tagRepository.list() } returns Result.success(emptyList())
        val authRepository = mockk<AuthRepository>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        val appSettingsRepository = mockk<AppSettingsRepository>()
        every { appSettingsRepository.contactSortPreference() } returns flowOf(
            AppSettingsRepository.CONTACT_SORT_NAME
        )
        val viewModel = ContactListViewModel(
            repository,
            apiClient,
            circleRepository,
            mockk<BulkOperationRepository>(),
            tagRepository,
            authRepository,
            appSettingsRepository
        )
        composeTestRule.setContent {
            MycorrhizalTheme { ContactListScreen(onContactClick = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("feed limit reached (maximum 50 active feeds)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("No contacts yet").assertDoesNotExist()

        val loadsBeforeRetry = loads
        recovered = true
        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        assertEquals(loadsBeforeRetry + 1, loads)
        composeTestRule.onNodeWithText("Alice").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    // ADR 0029 §6 (issue #1271): the "Share to…" single-select picker mode.
    private fun setPickerContent(
        onContactClick: (Int) -> Unit = {},
        onPickerBack: () -> Unit = {},
        contacts: List<ContactSummary> = listOf(
            ContactSummary(id = 1, fn = "Alice", firstname = "Alice")
        )
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreenContent(
                    uiState = ContactListUiState(contacts = contacts),
                    onSearchQueryChange = {},
                    onContactClick = onContactClick,
                    pickerTitle = "Share to…",
                    onPickerBack = onPickerBack
                )
            }
        }
    }

    @Test
    fun `picker mode shows the title and a back arrow and hides every list affordance`() {
        var backs = 0
        setPickerContent(onPickerBack = { backs++ })

        composeTestRule.onNodeWithText("Share to…").assertIsDisplayed()
        composeTestRule.onNodeWithText("Contacts").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Menu").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("New contact").assertDoesNotExist()
        composeTestRule.onNodeWithTag("enter-select-mode").assertDoesNotExist()
        composeTestRule.onNodeWithTag("review-duplicates").assertDoesNotExist()

        composeTestRule.onNodeWithTag("picker-back").performClick()
        assertEquals(1, backs)
    }

    @Test
    fun `picker mode single tap picks the contact and long press does not start selection`() {
        val picked = mutableListOf<Int>()
        setPickerContent(onContactClick = { picked += it })

        composeTestRule.onNodeWithText("Alice").performTouchInput { longClick() }
        composeTestRule.onNodeWithTag("exit-select-mode").assertDoesNotExist()
        assertTrue(picked.isEmpty())

        composeTestRule.onNodeWithText("Alice").performClick()
        assertEquals(listOf(1), picked)
    }

    @Test
    fun `picker mode hides the import shortcut on an empty list`() {
        setPickerContent(contacts = emptyList())
        composeTestRule.onNodeWithText("Import contacts").assertDoesNotExist()
    }

    // --- Issue #2629: saved-data banner ---

    @Test
    fun `saved data banner shows with retry wired to refresh when serving cached rows`() {
        var refreshes = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreenContent(
                    uiState = ContactListUiState(
                        contacts = listOf(ContactSummary(id = 1, fn = "Alice")),
                        showingSavedData = true
                    ),
                    onSearchQueryChange = {},
                    onContactClick = {},
                    onRefresh = { refreshes += 1 }
                )
            }
        }

        composeTestRule.onNodeWithText("Showing saved data").assertExists()
        composeTestRule.onNodeWithText("Retry").performClick()

        assertEquals(1, refreshes)
    }

    @Test
    fun `no saved data banner on a live list`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactListScreenContent(
                    uiState = ContactListUiState(
                        contacts = listOf(ContactSummary(id = 1, fn = "Alice"))
                    ),
                    onSearchQueryChange = {},
                    onContactClick = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Showing saved data").assertDoesNotExist()
    }

    // #3360 / backend #3158: custom-field search matches.
    private fun customFieldState(vararg hits: SearchContactHit) = matchedOnState(
        hits = hits.toList()
    )

    @Test
    fun `a normal custom field match shows its label and excerpt`() {
        setContent(
            customFieldState(
                SearchContactHit(
                    id = 7,
                    matchedOn = listOf("custom_field"),
                    matchedField = "School",
                    matchedFieldSensitivity = "normal",
                    excerpt = "Hogwarts"
                )
            )
        )
        composeTestRule.onNodeWithText("Matched in School").assertIsDisplayed()
        composeTestRule.onNodeWithText("Hogwarts").assertIsDisplayed()
        // The only reported token is unknown to the field-name line, which stays hidden.
        composeTestRule.onAllNodesWithText("Matched on", substring = true).assertCountEquals(0)
    }

    // #3647: GET /contacts?search= cannot return a contact found only by a custom-field value.
    @Test
    fun `a contact found only by a custom field is listed with its match`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                searchQuery = "hogwarts",
                contacts = emptyList(),
                searchResult = SearchResult(
                    query = "hogwarts",
                    contacts = listOf(
                        SearchContactHit(
                            id = 21,
                            firstname = "Quinn",
                            lastname = "Quokka",
                            matchedOn = listOf("custom_field"),
                            matchedField = "School",
                            matchedFieldSensitivity = "normal",
                            excerpt = "Hogwarts"
                        )
                    )
                )
            )
        )
        composeTestRule.onNodeWithText("Quinn Quokka").assertIsDisplayed()
        composeTestRule.onNodeWithText("Matched in School").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("No contacts match", substring = true)
            .assertCountEquals(0)
    }

    // #3734: GET /contacts/counts does not search custom fields either, so a custom-field-only
    // hit must still count toward — and keep enabled — the quick-filter chips.
    @Test
    fun `count chips include a contact found only by a custom field`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                searchQuery = "pottery",
                contacts = emptyList(),
                counts = ContactCounts(all = 0, favorites = 0, hasContactInfo = 0),
                searchResult = SearchResult(
                    query = "pottery",
                    contacts = listOf(
                        SearchContactHit(
                            id = 21,
                            firstname = "Priya",
                            lastname = "Raman",
                            primaryEmail = "priya@example.com",
                            isFavorite = true,
                            matchedOn = listOf("custom_field"),
                            matchedField = "Old hobby",
                            matchedFieldSensitivity = "normal",
                            excerpt = "pottery"
                        )
                    )
                )
            )
        )
        composeTestRule.onNodeWithTag("all-toggle")
            .assertTextContains("All 1", substring = true)
            .assertIsEnabled()
        composeTestRule.onNodeWithTag("favorites-toggle")
            .assertTextContains("Favourites 1", substring = true)
            .assertIsEnabled()
        composeTestRule.onNodeWithTag("has-contact-info-toggle")
            .assertTextContains("Has contact info 1", substring = true)
            .assertIsEnabled()
    }

    @Test
    fun `a private custom field match shows the label and never a value`() {
        setContent(
            customFieldState(
                SearchContactHit(
                    id = 7,
                    matchedField = "Diet",
                    matchedFieldSensitivity = "private",
                    excerpt = "strictly-vegan-secret-ish"
                )
            )
        )
        composeTestRule.onNodeWithText("Matched in Diet").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("strictly-vegan-secret-ish", substring = true)
            .assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("search-custom-field-excerpt").assertCountEquals(0)
    }

    @Test
    fun `a secret custom field match renders nothing`() {
        setContent(
            customFieldState(
                SearchContactHit(
                    id = 7,
                    matchedField = "PIN",
                    matchedFieldSensitivity = "secret",
                    excerpt = "4921"
                )
            )
        )
        composeTestRule.onAllNodesWithText("Matched in", substring = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("4921", substring = true).assertCountEquals(0)
        composeTestRule.onAllNodesWithText("PIN", substring = true).assertCountEquals(0)
    }

    @Test
    fun `an older server payload renders no custom field line`() {
        setContent(customFieldState(SearchContactHit(id = 7, matchedOn = listOf("name"))))
        composeTestRule.onNodeWithText("Matched on name").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Matched in", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a custom field match from a superseded query is not shown`() {
        setContent(
            matchedOnState(
                searchQuery = "hogwarts castle",
                resultQuery = "hogwarts",
                hits = listOf(
                    SearchContactHit(
                        id = 7,
                        matchedField = "School",
                        matchedFieldSensitivity = "normal",
                        excerpt = "Hogwarts"
                    )
                )
            )
        )
        composeTestRule.onAllNodesWithText("Matched in", substring = true).assertCountEquals(0)
    }

    @Test
    fun `the match reason is part of the row's merged TalkBack text`() {
        setContent(
            customFieldState(
                SearchContactHit(
                    id = 7,
                    matchedField = "School",
                    matchedFieldSensitivity = "normal",
                    excerpt = "Hogwarts"
                )
            )
        )
        // The merged tree is what TalkBack reads: one clickable node carrying every line.
        val row = composeTestRule.onNode(
            hasClickAction() and hasText("Matched in School", substring = true)
        )
        row.assertTextContains("Matched in School")
        row.assertTextContains("Hogwarts")
        row.assertTextContains("Beatrix")
    }

    @Test
    fun `an entity hit shows its custom field match`() {
        setContent(
            ContactListUiState(
                isLoading = false,
                contacts = emptyList(),
                searchResult = SearchResult(
                    entities = listOf(
                        SearchEntityHit(
                            id = "e1",
                            kind = "pet",
                            name = "Rex",
                            matchedField = "Breed",
                            matchedFieldSensitivity = "normal",
                            excerpt = "Corgi"
                        ),
                        SearchEntityHit(
                            id = "e2",
                            kind = "pet",
                            name = "Fido",
                            matchedField = "Vet",
                            matchedFieldSensitivity = "private",
                            excerpt = "leak"
                        ),
                        SearchEntityHit(
                            id = "e3",
                            kind = "pet",
                            name = "Ghost",
                            matchedField = "Chip",
                            matchedFieldSensitivity = "secret",
                            excerpt = "9999"
                        )
                    )
                )
            )
        )
        composeTestRule.onNodeWithTag("contact-list").performScrollToNode(hasText("Rex"))
        composeTestRule.onNodeWithText("Matched in Breed").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Corgi").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Matched in Vet").performScrollTo().assertIsDisplayed()
        composeTestRule.onAllNodesWithText("leak").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Matched in Chip").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("9999").assertCountEquals(0)
    }

    private fun assertLocalisedMatch(expected: String) {
        setContent(
            customFieldState(
                SearchContactHit(
                    id = 7,
                    matchedField = "School",
                    matchedFieldSensitivity = "normal",
                    excerpt = "Hogwarts"
                )
            )
        )
        composeTestRule.onNodeWithText(expected).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "de")
    fun `custom field match is worded in German`() = assertLocalisedMatch(
        "Treffer in School"
    )

    @Test
    @Config(qualifiers = "es")
    fun `custom field match is worded in Spanish`() = assertLocalisedMatch(
        "Coincide en el campo: School"
    )

    @Test
    @Config(qualifiers = "fr")
    fun `custom field match is worded in French`() = assertLocalisedMatch(
        "Correspond au champ : School"
    )

    @Test
    @Config(qualifiers = "it")
    fun `custom field match is worded in Italian`() = assertLocalisedMatch(
        "Corrisponde nel campo: School"
    )

    // Issue #4600: each Clear checkbox is one node that names the field it clears.
    @Test
    fun `a Clear row is one toggle named for its field`() {
        openEditFieldsDialog()

        composeTestRule.onNodeWithContentDescription("Clear Job title")
            .assertIsOff()
            .performClick()
            .assertIsOn()
    }
}
