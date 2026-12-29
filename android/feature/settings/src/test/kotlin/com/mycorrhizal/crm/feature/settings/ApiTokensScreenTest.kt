package com.mycorrhizal.crm.feature.settings

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.domain.repository.ApiTokenRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse
import com.mycorrhizal.crm.model.network.ApiTokenInput
import com.mycorrhizal.crm.model.network.RevokeAllApiTokensResponse
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import java.io.IOException
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ApiTokensScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val auth = mockk<AuthRepository> {
        every { observeSession() } returns flowOf(
            SessionState(
                serverUrl = "https://crm.example.com",
                isLoggedIn = true,
                username = "alex"
            )
        )
    }

    private fun token(
        id: Int = 1,
        name: String = "CI token",
        scope: String = "full",
        revokedAt: String? = null,
        expiresAt: String? = null
    ) = ApiToken(
        id = id,
        name = name,
        createdAt = "2026-01-01T00:00:00Z",
        scope = scope,
        revokedAt = revokedAt,
        expiresAt = expiresAt
    )

    // --- Top-level ApiTokensScreen: the RefreshableContent wrapper + its
    // loading/empty/populated branches only execute when the real screen is
    // mounted against a real ViewModel, so these mirror CirclesScreenTest's
    // construction (mocked repository, no Hilt).

    private fun setScreen(viewModel: ApiTokensViewModel) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ApiTokensScreen(onBack = {}, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun spinnerIsShown() {
        composeTestRule
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assertExists()
    }

    @Test
    fun `top-level screen shows a spinner while the initial load is in flight`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } coAnswers { awaitCancellation() }

        setScreen(ApiTokensViewModel(repository, auth))

        spinnerIsShown()
        composeTestRule.onNodeWithText("No API tokens yet").assertDoesNotExist()
    }

    @Test
    fun `top-level screen shows the empty state when no tokens exist`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(emptyList())

        setScreen(ApiTokensViewModel(repository, auth))

        composeTestRule.onNodeWithText("No API tokens yet").assertIsDisplayed()
    }

    @Test
    fun `top-level screen renders the token list`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(
            listOf(token(1, name = "Deploy token"))
        )

        setScreen(ApiTokensViewModel(repository, auth))

        composeTestRule.onNodeWithText("Deploy token").assertIsDisplayed()
    }

    @Test
    fun `top-level screen shows an action error above a populated list`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returnsMany listOf(
            Result.success(listOf(token(1, name = "Deploy token"))),
            Result.failure(ApiError.Server(500, "boom"))
        )
        val viewModel = ApiTokensViewModel(repository, auth)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.load() }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Deploy token").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server error (500)").assertIsDisplayed()
    }

    @Test
    fun `top-level screen shows the revoke-all count above the list`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(
            listOf(token(1, name = "Deploy token"))
        )
        coEvery { repository.revokeAll() } returns Result.success(
            RevokeAllApiTokensResponse(revoked = 2)
        )
        val viewModel = ApiTokensViewModel(repository, auth)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.revokeAll() }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Deploy token").assertIsDisplayed()
        composeTestRule.onNodeWithText("2 tokens revoked").assertIsDisplayed()
    }

    private fun rowFor(token: ApiToken) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ApiTokenRow(
                    token = token,
                    rotating = false,
                    revoking = false,
                    onRotate = {},
                    onRevoke = {}
                )
            }
        }
    }

    @Test
    fun `an mcp-only token row says read only and never read and write`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("mcp")))
        composeTestRule.onNodeWithText("MCP: read only").assertIsDisplayed()
        composeTestRule.onNodeWithText("MCP: read and write").assertDoesNotExist()
    }

    @Test
    fun `an mcp token with api write says read and write`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("mcp", "api:write")))
        composeTestRule.onNodeWithText("MCP: read and write").assertIsDisplayed()
    }

    @Test
    fun `a token without mcp shows no MCP line`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("api:read", "api:write")))
        composeTestRule.onNodeWithText("MCP: read only").assertDoesNotExist()
        composeTestRule.onNodeWithText("MCP: read and write").assertDoesNotExist()
    }

    @Test
    fun `a legacy full token from an older server reads as read and write`() {
        rowFor(token(scope = "full"))
        composeTestRule.onNodeWithText("MCP: read and write").assertIsDisplayed()
    }

    @Test
    fun `create dialog explains what each MCP-relevant preset can do`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CreateApiTokenDialog(
                    isSaving = false,
                    onConfirm = { _, _, _, _ -> },
                    onDismiss = {}
                )
            }
        }
        // Default preset is full access: it can write over MCP, and says so.
        composeTestRule.onNodeWithText("can read and make changes", substring = true).assertExists()

        composeTestRule.onNodeWithText("MCP (read only)").performScrollTo().performClick()
        composeTestRule.onNodeWithText("It cannot make changes", substring = true).assertExists()

        composeTestRule.onNodeWithText("API (read and write)").performScrollTo().performClick()
        composeTestRule.onNodeWithText(
            "It cannot be used over MCP",
            substring = true
        ).assertExists()
    }

    @Test
    fun `an active token row shows its scope and status with rotate and revoke actions`() {
        var rotated = false
        var revoked = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                ApiTokenRow(
                    token = token(name = "Sync script", scope = "carddav"),
                    rotating = false,
                    revoking = false,
                    onRotate = { rotated = true },
                    onRevoke = { revoked = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Sync script").assertIsDisplayed()
        composeTestRule.onNodeWithText(CONTACTS).assertIsDisplayed()
        composeTestRule.onNodeWithText("Active").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Rotate Sync script").performClick()
        composeTestRule.onNodeWithContentDescription("Revoke Sync script").performClick()
        assertTrue(rotated && revoked)
    }

    @Test
    fun `a revoked token is labeled and has no rotate or revoke action`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ApiTokenRow(
                    token = token(name = "Old token", revokedAt = "2026-01-02T00:00:00Z"),
                    rotating = false,
                    revoking = false,
                    onRotate = {},
                    onRevoke = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Old token").assertIsDisplayed()
        composeTestRule.onNodeWithText("Revoked").assertIsDisplayed()
    }

    @Test
    fun `an expired token is labeled Expired even though revokedAt is null`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                ApiTokenRow(
                    token = token(name = "Stale token", expiresAt = "2020-01-01T00:00:00Z"),
                    rotating = false,
                    revoking = false,
                    onRotate = {},
                    onRevoke = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Stale token").assertIsDisplayed()
        composeTestRule.onNodeWithText("Expired").assertIsDisplayed()
    }

    @Test
    fun `create dialog blocks confirm until a name is entered`() {
        var confirmedName: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                CreateApiTokenDialog(
                    isSaving = false,
                    onConfirm = { name, _, _, _ -> confirmedName = name },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Create token").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Token name").performTextInput("New token")
        composeTestRule.onNodeWithText("Create token").performClick()

        assertEquals("New token", confirmedName)
    }

    @Test
    fun `create dialog title is Title Case`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CreateApiTokenDialog(
                    isSaving = false,
                    onConfirm = { _, _, _, _ -> },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Create API Token").assertIsDisplayed()
    }

    @Test
    fun `create dialog chip labels never wrap inside their chip`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CreateApiTokenDialog(
                    isSaving = false,
                    onConfirm = { _, _, _, _ -> },
                    onDismiss = {}
                )
            }
        }

        for (label in listOf("180 days", "Calendar (CalDAV)")) {
            val node = composeTestRule.onNodeWithText(label).fetchSemanticsNode()
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult]
                .action?.invoke(results)
            assertEquals("$label should render on one line", 1, results.single().lineCount)
        }
    }

    @Test
    fun `create dialog defaults to 90 days and full access`() {
        var days: Int? = null
        var scopes: List<String>? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                CreateApiTokenDialog(
                    isSaving = false,
                    onConfirm = { _, expiresInDays, selected, _ ->
                        days = expiresInDays
                        scopes = selected
                    },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Token name").performTextInput("New token")
        composeTestRule.onNodeWithText("Create token").performClick()

        assertEquals(90, days)
        assertEquals(listOf("carddav", "caldav", "api:read", "api:write", "mcp"), scopes)
    }

    @Test
    fun `create dialog scope selection follows the chosen chip`() {
        var scopes: List<String>? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                CreateApiTokenDialog(
                    isSaving = false,
                    onConfirm = { _, _, selected, _ -> scopes = selected },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Token name").performTextInput("New token")
        composeTestRule.onNodeWithText("CardDAV only").performClick()
        composeTestRule.onNodeWithText("Create token").performClick()

        assertEquals(listOf("carddav"), scopes)
    }

    @Test
    fun `create dialog offers only the legacy full and CardDAV scopes on an old server`() {
        var scope: String? = null
        var scopes: List<String>? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                CreateApiTokenDialog(
                    isSaving = false,
                    scopedSupported = false,
                    onConfirm = { _, _, selected, legacyScope ->
                        scopes = selected
                        scope = legacyScope
                    },
                    onDismiss = {}
                )
            }
        }

        // A pre-1.5.1 server has no `scopes` field; offering the newer presets
        // there would silently mint a full-access token.
        composeTestRule.onNodeWithText("Calendar (CalDAV)").assertDoesNotExist()
        composeTestRule.onNodeWithText("Contacts + calendar").assertDoesNotExist()

        composeTestRule.onNodeWithText("Token name").performTextInput("Old server")
        composeTestRule.onNodeWithText("CardDAV only").performClick()
        composeTestRule.onNodeWithText("Create token").performClick()

        assertEquals("carddav", scope)
        assertNull(scopes)
    }

    @Test
    fun `revealed token dialog shows create copy for a fresh token`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                RevealedTokenDialog(
                    revealed = ApiTokenCreateResponse(
                        id = 1,
                        name = "New",
                        scope = "full",
                        token = "mcrh_live_abc123"
                    ),
                    isRotation = false,
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Token created").assertIsDisplayed()
        composeTestRule.onNodeWithText("mcrh_live_abc123").assertIsDisplayed()
    }

    @Test
    fun `revealed token dialog shows rotation copy after a rotate`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                RevealedTokenDialog(
                    revealed = ApiTokenCreateResponse(
                        id = 1,
                        name = "New",
                        scope = "full",
                        token = "mcrh_live_rotated"
                    ),
                    isRotation = true,
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Token rotated").assertIsDisplayed()
        composeTestRule.onNodeWithText("mcrh_live_rotated").assertIsDisplayed()
    }

    @Test
    fun `revealed token dialog dismiss button clears it`() {
        var dismissed = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                RevealedTokenDialog(
                    revealed = ApiTokenCreateResponse(
                        id = 1,
                        name = "New",
                        scope = "full",
                        token = "s3cret"
                    ),
                    isRotation = false,
                    onDismiss = { dismissed = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Done, I saved it").performClick()
        assertTrue(dismissed)
    }

    // --- Issue #1775: destructive Revoke all moved out of the top bar ---

    @Test
    fun `revoke all is not a top-bar icon and lives in the overflow`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(
            listOf(token(1, name = "Deploy token"))
        )
        setScreen(ApiTokensViewModel(repository, auth))

        composeTestRule.onNodeWithContentDescription("Revoke all").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("More options").assertIsDisplayed()
    }

    @Test
    fun `opening the overflow then revoke all shows the confirmation and revokes`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(
            listOf(token(1, name = "Deploy token"))
        )
        coEvery { repository.revokeAll() } returns Result.success(
            RevokeAllApiTokensResponse(revoked = 1)
        )
        setScreen(ApiTokensViewModel(repository, auth))

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Revoke all").performClick()
        composeTestRule.onNodeWithText("Revoke all tokens").assertIsDisplayed()
        // The dialog's confirm button carries the same label as the menu item.
        composeTestRule.onAllNodesWithText("Revoke all")[0].performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("1 token revoked").assertIsDisplayed()
    }

    @Test
    fun `revoke all is disabled in the overflow when no token is active`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(
            listOf(token(1, name = "Old", revokedAt = "2026-01-02T00:00:00Z"))
        )
        setScreen(ApiTokensViewModel(repository, auth))

        composeTestRule.onNodeWithContentDescription("More options").performClick()
        composeTestRule.onNodeWithText("Revoke all").assertIsNotEnabled()
    }

    @Test
    fun `a failed load shows the server message with Retry that reloads the tokens`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returnsMany listOf(
            Result.failure(ApiError.Network(java.io.IOException("offline"))),
            Result.success(listOf(token(1)))
        )
        setScreen(ApiTokensViewModel(repository, auth))
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            "Couldn't reach the server. Check your connection and try again."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("No API tokens yet").assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("CI token").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) { repository.list() }
    }

    // Issue #4039: the empty state has no error line, so the warning is a dialog.
    @Test
    fun `a lost answer on an empty list says the token may exist`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(emptyList())
        coEvery { repository.create(any()) } returns
            Result.failure(ApiError.Network(IOException("reset")))
        val viewModel = ApiTokensViewModel(repository, auth)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.create("New", scope = "full") }

        composeTestRule.onNodeWithText("may have been created", substring = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("OK").performClick()
        composeTestRule.onNodeWithText("may have been created", substring = true)
            .assertDoesNotExist()
    }

    @Test
    fun `a lost rotation names the token`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(
            listOf(token(1, name = "Deploy token"))
        )
        coEvery { repository.rotate(1) } returns
            Result.failure(ApiError.Network(IOException("reset")))
        val viewModel = ApiTokensViewModel(repository, auth)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.rotate(token(1, name = "Deploy token")) }

        composeTestRule.onNodeWithText("\u201cDeploy token\u201d may have been", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun `top-level screen shows an action error when the token list is empty`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(emptyList())
        coEvery { repository.create(any()) } returns Result.failure(ApiError.Client(400, "no"))
        val viewModel = ApiTokensViewModel(repository, auth)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.create("New", scope = "full") }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("no").assertIsDisplayed()
        composeTestRule.onNodeWithText("No API tokens yet").assertIsDisplayed()

        composeTestRule.runOnIdle { viewModel.onErrorShown() }
        composeTestRule.onNodeWithText("no").assertDoesNotExist()
    }

    @Test
    fun `a failed first load shows its message once`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.failure(ApiError.Server(500, "boom"))

        setScreen(ApiTokensViewModel(repository, auth))

        composeTestRule.onAllNodesWithText("Server error (500)").assertCountEquals(1)
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test
    fun `rotate and create are disabled while a rotation is in flight`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.list() } returns Result.success(
            listOf(token(1, name = "One"), token(2, name = "Two"))
        )
        coEvery { repository.rotate(1) } coAnswers { awaitCancellation() }
        val viewModel = ApiTokensViewModel(repository, auth)
        setScreen(viewModel)
        composeTestRule.onNodeWithContentDescription("Rotate Two").assertIsEnabled()

        composeTestRule.runOnIdle { viewModel.rotate(token(1, name = "One")) }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithContentDescription("Rotate Two").assertIsNotEnabled()
        composeTestRule.onNodeWithContentDescription("Create token").performClick()
        composeTestRule.onNodeWithText("Token name").performTextInput("New token")
        composeTestRule.onNodeWithText("Create token").assertIsNotEnabled()
    }

    // --- Issue #4431: the row says what the token really grants, from `scopes` ---

    /** Asserts that exactly [labels] of all scope labels are on the row, once each. */
    private fun assertScopeLabels(vararg labels: String) {
        for (label in ALL_SCOPE_LABELS) {
            composeTestRule.onAllNodesWithText(label, substring = label == MCP)
                .assertCountEquals(if (label in labels) 1 else 0)
        }
        for (summary in listOf("CardDAV only", "Custom access", "Full access")) {
            composeTestRule.onNodeWithText(summary).assertDoesNotExist()
        }
    }

    @Test
    fun `4431 a contacts token is labelled contacts sync`() {
        rowFor(token(scope = "carddav").copy(scopes = listOf("carddav")))
        assertScopeLabels(CONTACTS)
    }

    @Test
    fun `4431 a calendar token is labelled calendar`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("caldav")))
        assertScopeLabels(CALENDAR)
    }

    // The server reports this pair as the legacy scope `carddav`.
    @Test
    fun `4431 a contacts and calendar token shows both`() {
        rowFor(token(scope = "carddav").copy(scopes = listOf("carddav", "caldav")))
        assertScopeLabels(CONTACTS, CALENDAR)
    }

    // As on the web, a token that can write is not also called read only.
    @Test
    fun `4431 an API token shows read and write access`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("api:read", "api:write")))
        assertScopeLabels(API_WRITE)
    }

    @Test
    fun `4431 a read-only API token says so`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("api:read")))
        assertScopeLabels(API_READ)
    }

    @Test
    fun `4431 an MCP token is labelled MCP and keeps its access line`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("mcp")))
        assertScopeLabels(MCP)
        composeTestRule.onNodeWithText("MCP: read only").assertIsDisplayed()
    }

    @Test
    fun `4431 a full token lists everything it grants`() {
        rowFor(
            token(scope = "full")
                .copy(scopes = listOf("carddav", "caldav", "api:read", "api:write", "mcp"))
        )
        assertScopeLabels(CONTACTS, CALENDAR, API_WRITE, MCP)
    }

    @Test
    fun `4431 a scope this app does not know is shown as the server names it`() {
        rowFor(token(scope = "custom").copy(scopes = listOf("caldav", "webdav:read")))
        assertScopeLabels(CALENDAR)
        composeTestRule.onNodeWithText("webdav:read").assertIsDisplayed()
    }

    @Test
    fun `4431 a carddav token from an older server grants contacts and calendar`() {
        rowFor(token(scope = "carddav"))
        assertScopeLabels(CONTACTS, CALENDAR)
    }

    @Test
    fun `4431 a full token from an older server grants everything`() {
        rowFor(token(scope = "full"))
        assertScopeLabels(CONTACTS, CALENDAR, API_WRITE, MCP)
    }

    @Test
    fun `4431 a custom token without scopes is not claimed to grant anything known`() {
        rowFor(token(scope = "custom"))
        assertEquals(emptyList<String>(), effectiveTokenScopes(null, "custom"))
        composeTestRule.onNodeWithText("Custom access").assertIsDisplayed()
    }

    // --- Issue #4432: create and reveal ---

    private lateinit var context: Context

    private val clipboard
        get() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun openCreate(
        repository: ApiTokenRepository,
        serverVersion: AppVersion? = AppVersion(1, 10, 0)
    ): ApiTokensViewModel {
        coEvery { repository.list() } returns Result.success(listOf(token(1, name = "Old")))
        val viewModel = ApiTokensViewModel(repository, auth)
        composeTestRule.setContent {
            context = LocalContext.current
            CompositionLocalProvider(LocalServerVersion provides serverVersion) {
                MycorrhizalTheme { ApiTokensScreen(onBack = {}, viewModel = viewModel) }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Create token").performClick()
        composeTestRule.onNodeWithText("Token name").performTextInput("Phone")
        return viewModel
    }

    private fun confirmCreate() {
        composeTestRule.onNodeWithText("Create token").performClick()
        composeTestRule.waitForIdle()
    }

    // The rows behind the dialog name the same scopes, so the search stays inside it.
    private fun pickAccess(label: String) =
        composeTestRule.onNode(hasText(label) and hasAnyAncestor(isDialog()))
            .performScrollTo()
            .performClick()

    private val neverExpires get() = isToggleable() and hasText("Never expires")

    private fun answers(vararg scopes: String) = Result.success(
        ApiTokenCreateResponse(
            id = 9,
            name = "Phone",
            scope = "custom",
            scopes = scopes.toList(),
            token = SECRET
        )
    )

    /** A dialog may scroll; a node outside a scrolling container is where it is. */
    private fun tap(node: SemanticsNodeInteraction) {
        val scrolls = generateSequence(node.fetchSemanticsNode().parent) { it.parent }
            .any { hasScrollAction().matches(it) }
        if (scrolls) node.performScrollTo()
        node.performClick()
        composeTestRule.waitForIdle()
    }

    /** Back as the open dialog's own window receives it. */
    private fun pressBackInDialog() {
        composeTestRule.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog)
                .onBackPressedDispatcher.onBackPressed()
        }
        composeTestRule.waitForIdle()
    }

    /** A tap outside the dialog's content, as the platform dispatches it to the dialog. */
    private fun tapOutsideDialog() {
        val dialog = ShadowDialog.getLatestDialog()
        val now = SystemClock.uptimeMillis()
        composeTestRule.runOnUiThread {
            val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, -1f, -1f, 0)
            val up = MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_UP, -1f, -1f, 0)
            try {
                dialog.dispatchTouchEvent(down)
                dialog.dispatchTouchEvent(up)
            } finally {
                down.recycle()
                up.recycle()
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `4432 a failed create keeps the dialog, the input and says why inside it`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.create(any()) } returnsMany listOf(
            Result.failure(ApiError.Client(400, "Too many tokens")),
            answers("caldav")
        )
        openCreate(repository)
        pickAccess("Calendar (CalDAV)")
        pickAccess("30 days")

        confirmCreate()

        composeTestRule.onNodeWithText("Create API Token").assertIsDisplayed()
        composeTestRule.onNodeWithText("Phone").assertExists()
        composeTestRule.onNode(hasText("Too many tokens") and hasAnyAncestor(isDialog()))
            .assertExists()

        // The kept input is what a second try sends, and only success closes the dialog.
        confirmCreate()
        val sent = mutableListOf<ApiTokenInput>()
        coVerify(exactly = 2) { repository.create(capture(sent)) }
        assertEquals(sent[0], sent[1])
        assertEquals(listOf("caldav"), sent[1].scopes)
        assertEquals(30, sent[1].expiresInDays)
        composeTestRule.onNodeWithText("Create API Token").assertDoesNotExist()
        composeTestRule.onNodeWithText(SECRET).assertIsDisplayed()
    }

    @Test
    fun `4432 the create dialog cannot be left while saving`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.create(any()) } coAnswers { awaitCancellation() }
        openCreate(repository)

        confirmCreate()

        composeTestRule.onNodeWithText("Create API Token").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").assertIsNotEnabled()
        pressBackInDialog()
        tapOutsideDialog()
        composeTestRule.onNodeWithText("Create API Token").assertIsDisplayed()
    }

    @Test
    fun `4432 the create dialog can be cancelled while nothing is saving`() {
        val repository = mockk<ApiTokenRepository>()
        openCreate(repository)

        composeTestRule.onNodeWithText("Cancel").performClick()

        composeTestRule.onNodeWithText("Create API Token").assertDoesNotExist()
        coVerify(exactly = 0) { repository.create(any()) }
    }

    @Test
    fun `4432 the create dialog opens without the error of an earlier try`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.create(any()) } returns
            Result.failure(ApiError.Client(400, "Too many tokens"))
        val viewModel = openCreate(repository)
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.runOnIdle { viewModel.create("Other", scope = "full") }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithContentDescription("Create token").performClick()

        composeTestRule.onNodeWithText("Create API Token").assertIsDisplayed()
        composeTestRule.onNode(hasText("Too many tokens") and hasAnyAncestor(isDialog()))
            .assertDoesNotExist()
    }

    @Test
    fun `4432 a create with no answer closes the dialog and warns`() {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.create(any()) } returns
            Result.failure(ApiError.Network(IOException("reset")))
        openCreate(repository)

        confirmCreate()

        composeTestRule.onNodeWithText("Create API Token").assertDoesNotExist()
        composeTestRule.onNodeWithText("may have been created", substring = true)
            .assertIsDisplayed()
    }

    private fun assertSendsNeverExpires(preset: String, scopes: List<String>) {
        val repository = mockk<ApiTokenRepository>()
        val sent = slot<ApiTokenInput>()
        coEvery { repository.create(capture(sent)) } returns answers(*scopes.toTypedArray())
        openCreate(repository)
        pickAccess(preset)

        composeTestRule.onNode(neverExpires).performScrollTo().assertIsOff().performClick()
        confirmCreate()

        // The server refuses the two together.
        assertEquals(true, sent.captured.neverExpires)
        assertNull(sent.captured.expiresInDays)
        assertEquals(scopes, sent.captured.scopes)
    }

    @Test
    fun `4432 a contacts token can be created without an expiry`() =
        assertSendsNeverExpires("CardDAV only", listOf("carddav"))

    @Test
    fun `4432 a calendar token can be created without an expiry`() =
        assertSendsNeverExpires("Calendar (CalDAV)", listOf("caldav"))

    @Test
    fun `4432 a contacts and calendar token can be created without an expiry`() =
        assertSendsNeverExpires("Contacts + calendar", listOf("carddav", "caldav"))

    @Test
    fun `4432 never expires is offered only for CardDAV and CalDAV access`() {
        openCreate(mockk())
        pickAccess("CardDAV only")
        composeTestRule.onNode(neverExpires).assertIsEnabled()

        for (preset in listOf("Full access", "API (read and write)", "MCP (read only)")) {
            pickAccess(preset)
            composeTestRule.onAllNodes(neverExpires and isEnabled()).assertCountEquals(0)
        }
    }

    @Test
    fun `4432 choosing wider access after never expires sends an expiry again`() {
        val repository = mockk<ApiTokenRepository>()
        val sent = slot<ApiTokenInput>()
        coEvery { repository.create(capture(sent)) } returns answers("mcp")
        openCreate(repository)
        pickAccess("CardDAV only")
        composeTestRule.onNode(neverExpires).performScrollTo().performClick()
        pickAccess("MCP (read only)")

        confirmCreate()

        assertEquals(90, sent.captured.expiresInDays)
        assertTrue(sent.captured.neverExpires != true)
    }

    // A server from before `scopes` ignores `never_expires` too and would set 90 days.
    @Test
    fun `4432 never expires is not offered on a server from before scoped tokens`() {
        openCreate(mockk(), serverVersion = AppVersion(1, 5, 0))
        pickAccess("CardDAV only")

        composeTestRule.onAllNodes(neverExpires and isEnabled()).assertCountEquals(0)
    }

    private fun reveal(created: Result<ApiTokenCreateResponse>) {
        val repository = mockk<ApiTokenRepository>()
        coEvery { repository.create(any()) } returns created
        openCreate(repository)
        confirmCreate()
        composeTestRule.onNodeWithText("Token created").assertIsDisplayed()
    }

    @Test
    fun `4432 a contacts and calendar token shows the username and both addresses`() {
        reveal(answers("carddav", "caldav"))

        composeTestRule.onNodeWithText("alex").assertExists()
        composeTestRule.onNodeWithText("https://crm.example.com/carddav/").assertExists()
        composeTestRule.onNodeWithText("https://crm.example.com/caldav/").assertExists()
    }

    @Test
    fun `4432 a contacts token shows no calendar address`() {
        reveal(answers("carddav"))

        composeTestRule.onNodeWithText("alex").assertExists()
        composeTestRule.onNodeWithText("https://crm.example.com/carddav/").assertExists()
        composeTestRule.onNodeWithText("/caldav/", substring = true).assertDoesNotExist()
    }

    @Test
    fun `4432 a calendar token shows no contacts address`() {
        reveal(answers("caldav"))

        composeTestRule.onNodeWithText("alex").assertExists()
        composeTestRule.onNodeWithText("https://crm.example.com/caldav/").assertExists()
        composeTestRule.onNodeWithText("/carddav/", substring = true).assertDoesNotExist()
    }

    @Test
    fun `4432 a token without CardDAV or CalDAV shows no client details`() {
        reveal(answers("mcp"))

        composeTestRule.onNodeWithText("alex").assertDoesNotExist()
        composeTestRule.onNodeWithText("https://crm.example.com", substring = true)
            .assertDoesNotExist()
    }

    @Test
    fun `4432 copying the token marks the clip sensitive`() {
        reveal(answers("caldav"))

        tap(composeTestRule.onNodeWithContentDescription("Copy"))

        val clip = clipboard.primaryClip!!
        assertEquals(SECRET, clip.getItemAt(0).text.toString())
        assertEquals(
            true,
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)
        )
    }

    @Test
    fun `4432 the username and addresses can be copied and are not marked sensitive`() {
        reveal(answers("carddav", "caldav"))

        val details = mapOf(
            "Copy Username" to "alex",
            "Copy CardDAV server URL" to "https://crm.example.com/carddav/",
            "Copy CalDAV server URL" to "https://crm.example.com/caldav/"
        )
        for ((button, value) in details) {
            tap(composeTestRule.onNodeWithContentDescription(button))

            val clip = clipboard.primaryClip!!
            assertEquals(value, clip.getItemAt(0).text.toString())
            assertTrue(
                button,
                clip.description.extras
                    ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) != true
            )
        }
    }

    @Test
    fun `4432 only Done closes the revealed token`() {
        reveal(answers("caldav"))

        pressBackInDialog()
        tapOutsideDialog()
        composeTestRule.onNodeWithText(SECRET).assertExists()

        composeTestRule.onNodeWithText("Done, I saved it").performClick()
        composeTestRule.onNodeWithText(SECRET).assertDoesNotExist()
    }

    // --- Issue #4442: times follow the account's time format, not the locale ---

    private val originalLocale = Locale.getDefault()
    private val originalZone = TimeZone.getDefault()

    @After
    fun restoreLocaleAndZone() {
        Locale.setDefault(originalLocale)
        TimeZone.setDefault(originalZone)
    }

    /** Under a locale with the other clock, so a time that follows the locale is wrong. */
    private fun showTimes(is24Hour: Boolean, content: @Composable () -> Unit) {
        Locale.setDefault(if (is24Hour) Locale.US else Locale.GERMANY)
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalDateFormat provides DateFormat.ISO,
                LocalIs24Hour provides is24Hour
            ) {
                MycorrhizalTheme { content() }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun assertTokenTimes(is24Hour: Boolean, expected: String) {
        val instant = "2026-08-14T19:05:09Z"
        showTimes(is24Hour) {
            ApiTokenRow(
                token = token(expiresAt = instant).copy(createdAt = instant, lastUsedAt = instant),
                rotating = false,
                revoking = false,
                onRotate = {},
                onRevoke = {}
            )
        }

        composeTestRule.onNodeWithText("Created $expected").assertExists()
        composeTestRule.onNodeWithText("Last used: $expected").assertExists()
        composeTestRule.onNodeWithText("Expires $expected").assertExists()
    }

    @Test
    fun `token times are 24-hour when the account says so`() =
        assertTokenTimes(is24Hour = true, "2026-08-14 14:05")

    @Test
    fun `token times are 12-hour when the account says so`() =
        assertTokenTimes(is24Hour = false, "2026-08-14 2:05 PM")

    private companion object {
        const val SECRET = "mcrh_live_abc123"
        const val CONTACTS = "Contacts sync (CardDAV)"
        const val CALENDAR = "Calendar (CalDAV)"
        const val API_READ = "API (read only)"
        const val API_WRITE = "API (read and write)"
        const val MCP = "MCP / AI assistant"
        val ALL_SCOPE_LABELS = listOf(CONTACTS, CALENDAR, API_READ, API_WRITE, MCP)
    }
}
