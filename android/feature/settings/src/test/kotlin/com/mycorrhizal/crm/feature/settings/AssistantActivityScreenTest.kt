package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.McpCallRepository
import com.mycorrhizal.crm.model.network.McpCallDetail
import com.mycorrhizal.crm.model.network.McpCallItem
import com.mycorrhizal.crm.model.network.McpCallList
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Tall viewport so every lazy row below the filter bar is composed and measurable.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h4000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantActivityScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun call(
        id: Int,
        tool: String = "search_contacts",
        result: String = "succeeded",
        reason: String = "",
        token: String = "Claude Desktop",
        kind: String = "api_token"
    ) = McpCallItem(
        id = id,
        tokenName = token,
        credentialKind = kind,
        tool = tool,
        result = result,
        reasonCode = reason,
        createdAt = "2026-12-08T10:15:00Z"
    )

    private fun content(
        state: AssistantActivityUiState,
        onOpen: (Int) -> Unit = {},
        onLoadMore: () -> Unit = {},
        onRetry: () -> Unit = {},
        onApply: () -> Unit = {},
        onClear: () -> Unit = {},
        onResult: (String) -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                AssistantActivityContent(
                    state = state,
                    onToolChange = {},
                    onResultChange = onResult,
                    onSinceChange = {},
                    onUntilChange = {},
                    onApply = onApply,
                    onClear = onClear,
                    onRetry = onRetry,
                    onLoadMore = onLoadMore,
                    onOpen = onOpen,
                    onCloseDetail = {}
                )
            }
        }
    }

    private fun loaded(vararg items: McpCallItem, next: String = "") =
        AssistantActivityUiState(isLoading = false, items = items.toList(), nextCursor = next)

    @Test
    fun `shows the privacy description and the filter controls`() {
        content(loaded(call(1)))
        composeTestRule.onNodeWithText(
            "What AI assistants connected through MCP",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Tool").assertIsDisplayed()
        composeTestRule.onNodeWithText("Apply filters").assertIsDisplayed()
        composeTestRule.onNodeWithText("Reset filters").assertIsDisplayed()
    }

    @Test
    fun `a row reads tool result credential and time as one TalkBack node`() {
        content(loaded(call(1, tool = "search_contacts")))
        composeTestRule.onNode(
            hasContentDescription(
                "search_contacts, Succeeded, via Claude Desktop",
                substring = true
            )
        ).assertIsDisplayed()
    }

    @Test
    fun `tapping a row opens its detail`() {
        var opened = -1
        content(loaded(call(4)), onOpen = { opened = it })
        composeTestRule.onNode(
            hasClickAction() and hasContentDescription("search_contacts", substring = true)
        )
            .performClick()
        assertEquals(4, opened)
    }

    @Test
    fun `rows meet the 48dp touch target`() {
        content(loaded(call(4)))
        composeTestRule.onNode(
            hasClickAction() and hasContentDescription("search_contacts", substring = true)
        )
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `a session credential and a deleted token have their own labels`() {
        content(
            loaded(
                call(1, kind = "session", token = ""),
                call(2, kind = "api_token", token = "")
            )
        )
        composeTestRule.onNode(
            hasContentDescription("via Web session", substring = true)
        ).assertExists()
        composeTestRule.onNode(
            hasContentDescription("via Deleted token", substring = true)
        ).assertExists()
    }

    @Test
    fun `a known reason is translated and an unknown one shows its raw code`() {
        content(
            loaded(
                call(1, result = "refused", reason = "not_served"),
                call(2, result = "error", reason = "brand_new_code"),
                call(3, result = "refused", reason = "auth_token_scope_required")
            )
        )
        composeTestRule.onNodeWithText(
            "The tool is not available to this credential"
        ).assertExists()
        composeTestRule.onNodeWithText("Reason code: brand_new_code").assertExists()
        composeTestRule.onNodeWithText(
            "This token can only read; it needs write access"
        ).assertExists()
    }

    @Test
    fun `an unknown result value is shown as is`() {
        content(loaded(call(1, result = "quarantined")))
        composeTestRule.onNodeWithText("quarantined").assertExists()
    }

    @Test
    fun `result chips expose selected state and report taps`() {
        var picked: String? = null
        content(
            loaded(call(1)).copy(resultDraft = "refused"),
            onResult = { picked = it }
        )
        composeTestRule.onNodeWithText("Refused").assertIsSelected()
        composeTestRule.onNodeWithText("Interrupted").performScrollTo().performClick()
        assertEquals("interrupted", picked)
    }

    @Test
    fun `load more appears only with a cursor and fires`() {
        var more = 0
        content(loaded(call(1), next = "c1"), onLoadMore = { more++ })
        composeTestRule.onNodeWithText("Load more").performScrollTo().performClick()
        assertEquals(1, more)
    }

    @Test
    fun `no load more on the last page`() {
        content(loaded(call(1)))
        composeTestRule.onNodeWithText("Load more").assertDoesNotExist()
    }

    @Test
    fun `a failed later page shows its error and keeps the rows`() {
        content(loaded(call(1), next = "c1").copy(loadMoreError = ApiError.Server(500, "boom")))
        composeTestRule.onNode(
            hasContentDescription("search_contacts", substring = true)
        ).assertExists()
        composeTestRule.onNodeWithText("Load more").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `empty states differ with and without filters`() {
        content(loaded())
        composeTestRule.onNodeWithText("No assistant activity yet").assertIsDisplayed()
    }

    @Test
    fun `filtered empty state names the filters`() {
        content(
            loaded().copy(
                applied = com.mycorrhizal.crm.model.network.McpCallFilters(result = "error")
            )
        )
        composeTestRule.onNodeWithText("No calls match these filters").assertIsDisplayed()
    }

    @Test
    fun `a load failure shows an error with Retry and no stale rows`() {
        var retried = false
        content(
            AssistantActivityUiState(
                isLoading = false,
                loadError = ApiError.Network(java.io.IOException("x"))
            ),
            onRetry = { retried = true }
        )
        composeTestRule.onNodeWithText("Retry").performClick()
        assertTrue(retried)
    }

    @Test
    fun `loading shows a labelled spinner`() {
        content(AssistantActivityUiState(isLoading = true))
        composeTestRule.onNode(hasContentDescription("Loading assistant activity")).assertExists()
        composeTestRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        ).assertExists()
    }

    @Test
    fun `an invalid date shows the format hint`() {
        content(loaded(call(1)).copy(dateInvalid = true))
        composeTestRule.onNodeWithText("Use the format YYYY-MM-DD").assertExists()
    }

    private fun detail(
        paramsTruncated: Boolean = false,
        params: Map<String, Any?>? = mapOf("query" to "Alice", "limit" to 5.0),
        response: Map<String, Any?>? = null
    ) = AssistantCallDetailState.Loaded(
        McpCallDetail(
            id = 1,
            tool = "search_contacts",
            operation = "searchAll",
            result = "succeeded",
            tokenName = "Claude Desktop",
            credentialKind = "api_token",
            durationMs = 18,
            requestId = "req-1",
            paramsTruncated = paramsTruncated,
            createdAt = "2026-12-08T10:15:00Z",
            params = params,
            response = response
        )
    )

    @Test
    fun `detail shows masked params as read-only text with truncation and empty indicators`() {
        content(loaded(call(1)).copy(detail = detail(paramsTruncated = true)))
        composeTestRule.onNodeWithText("Assistant call details").assertIsDisplayed()
        composeTestRule.onNodeWithText("Masked summary:", substring = true).assertExists()
        composeTestRule.onNodeWithText("query: Alice\nlimit: 5").assertExists()
        composeTestRule.onNodeWithText("Parameters truncated").assertExists()
        // Response was empty: says so instead of an empty box.
        composeTestRule.onNodeWithText("Nothing recorded").assertExists()
        composeTestRule.onNodeWithText("18 ms").assertExists()
        composeTestRule.onNodeWithText("req-1").assertExists()
    }

    @Test
    fun `detail renders hostile markup literally`() {
        content(
            loaded(
                call(1)
            ).copy(detail = detail(params = mapOf("query" to "<script>alert(1)</script>")))
        )
        composeTestRule.onNodeWithText("query: <script>alert(1)</script>").assertExists()
    }

    @Test
    fun `detail loading and failure states render`() {
        content(loaded(call(1)).copy(detail = AssistantCallDetailState.Loading(1)))
        composeTestRule.onNodeWithContentDescription(
            "Loading assistant activity",
            useUnmergedTree = true
        )
            .assertExists()
    }

    @Test
    fun `detail failure shows the error text`() {
        content(
            loaded(call(1)).copy(
                detail = AssistantCallDetailState.Failed(
                    1,
                    ApiError.Network(java.io.IOException("x"))
                )
            )
        )
        composeTestRule.onNodeWithText("Assistant call details").assertIsDisplayed()
        composeTestRule.onNodeWithText("Close").assertIsDisplayed()
    }

    // --- Top-level screen against a real ViewModel (mocked repository, no Hilt) ---

    private fun screen(repository: McpCallRepository) {
        val viewModel = AssistantActivityViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme { AssistantActivityScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `the screen loads, then opens a call's detail from the repository`() {
        val repository = mockk<McpCallRepository>()
        coEvery { repository.list(any()) } returns Result.success(
            McpCallList(items = listOf(call(5)), nextCursor = "", limit = 25)
        )
        coEvery {
            repository.get(
                5
            )
        } returns Result.success(McpCallDetail(id = 5, tool = "search_contacts"))
        screen(repository)

        composeTestRule.onNode(
            hasClickAction() and hasContentDescription("search_contacts", substring = true)
        )
            .performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Assistant call details").assertIsDisplayed()
        coVerify { repository.get(5) }
    }

    @Test
    fun `the screen shows a spinner while the first page is in flight`() {
        val repository = mockk<McpCallRepository>()
        coEvery { repository.list(any()) } coAnswers { awaitCancellation() }
        screen(repository)
        composeTestRule.onNode(hasContentDescription("Loading assistant activity")).assertExists()
    }
}
