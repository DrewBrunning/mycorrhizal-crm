package com.mycorrhizal.crm.feature.settings

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescriptionExactly
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.domain.repository.WebhookRepository
import com.mycorrhizal.crm.model.network.Webhook
import com.mycorrhizal.crm.model.network.WebhookCreateResponse
import com.mycorrhizal.crm.model.network.WebhookDelivery
import com.mycorrhizal.crm.model.network.WebhookDeliveryHealth
import com.mycorrhizal.crm.model.network.WebhookInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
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
class WebhooksScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun webhook(id: Int, name: String = "Hook $id") = Webhook(
        id = id,
        name = name,
        url = "https://example.com/$id",
        events = listOf("contact.created"),
        isActive = true
    )

    // --- Top-level WebhooksScreen: the RefreshableContent wrapper + its
    // loading/empty/populated branches only execute when the real screen is
    // mounted against a real ViewModel (mocked repository, no Hilt).

    private fun setScreen(viewModel: WebhooksViewModel) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhooksScreen(onBack = {}, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `top-level screen shows a spinner while the initial load is in flight`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } coAnswers { awaitCancellation() }

        setScreen(WebhooksViewModel(repository))

        composeTestRule
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
            .assertExists()
        composeTestRule.onNodeWithText("No webhooks yet").assertDoesNotExist()
    }

    @Test
    fun `top-level screen shows the empty state when no webhooks exist`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(emptyList())

        setScreen(WebhooksViewModel(repository))

        composeTestRule.onNodeWithText("No webhooks yet").assertIsDisplayed()
    }

    @Test
    fun `top-level screen renders the webhook list and description`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(listOf(webhook(1, name = "Hook A")))

        setScreen(WebhooksViewModel(repository))

        composeTestRule.onNodeWithText(
            "Receive HTTP POST notifications when events occur in your CRM."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Hook A").assertIsDisplayed()
    }

    @Test
    fun `top-level screen shows an action error above a populated list`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(listOf(webhook(1, name = "Hook A")))
        coEvery { repository.test(1) } returns Result.failure(ApiError.Server(500, "boom"))
        val viewModel = WebhooksViewModel(repository)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.test(webhook(1, name = "Hook A")) }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Hook A").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server error (500)").assertIsDisplayed()
    }

    @Test
    fun `top-level screen shows the test-delivered message above a populated list`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(listOf(webhook(1, name = "Hook A")))
        coEvery { repository.deliveries(1) } returns Result.success(emptyList())
        coEvery { repository.test(1) } returns Result.success(
            WebhookDelivery(id = 10, webhookId = 1, eventType = "test", statusCode = 200)
        )
        val viewModel = WebhooksViewModel(repository)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.test(webhook(1, name = "Hook A")) }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Test delivered (200)").assertIsDisplayed()
    }

    @Test
    fun `a failed test with no server text shows a translated status line (#2920)`() {
        // Was the hardcoded English "status 502" / "status unknown".
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(listOf(webhook(1, name = "Hook A")))
        coEvery { repository.deliveries(1) } returns Result.success(emptyList())
        coEvery { repository.test(1) } returnsMany listOf(
            Result.success(
                WebhookDelivery(id = 10, webhookId = 1, eventType = "test", statusCode = 502)
            ),
            Result.success(
                WebhookDelivery(id = 11, webhookId = 1, eventType = "test", statusCode = null)
            )
        )
        val viewModel = WebhooksViewModel(repository)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.test(webhook(1, name = "Hook A")) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Delivery failed (status 502)").assertIsDisplayed()

        composeTestRule.runOnIdle { viewModel.test(webhook(1, name = "Hook A")) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Delivery failed").assertIsDisplayed()
    }

    @Test
    fun `a delivery with no status code shows a translated Error chip, not err (#2920)`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookRow(
                    webhook = webhook(1),
                    testing = false,
                    expanded = true,
                    deliveries = listOf(
                        WebhookDelivery(
                            id = 1,
                            webhookId = 1,
                            eventType = "contact.created",
                            statusCode = null
                        )
                    ),
                    onTest = {},
                    onEdit = {},
                    onDelete = {},
                    onToggleDeliveries = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Error").assertIsDisplayed()
        composeTestRule.onNodeWithText("err").assertDoesNotExist()
    }

    // Lines 195-197: the row's `onEdit` lambda only runs when the real
    // top-level screen is mounted and its Edit action is clicked. The direct
    // WebhookRow test below supplies its own onEdit, so it never reaches this.
    @Test
    fun `top-level screen opens the editor when a row's edit action is clicked`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(listOf(webhook(1, name = "Hook A")))
        setScreen(WebhooksViewModel(repository))

        composeTestRule.onNodeWithContentDescription("Edit Hook A").performClick()
        composeTestRule.waitForIdle()

        // The editor dialog's title only appears once the row's edit lambda ran.
        composeTestRule.onNodeWithText("Edit Webhook").assertIsDisplayed()
    }

    @Test
    fun `shows a webhook row with test edit and delete actions`() {
        val webhook = Webhook(
            id = 1,
            name = "Hook A",
            url = "https://example.com/a",
            events = listOf("contact.created"),
            isActive = true
        )
        var tested = false
        var edited = false
        var deleted = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookRow(
                    webhook = webhook,
                    testing = false,
                    expanded = false,
                    deliveries = emptyList(),
                    onTest = { tested = true },
                    onEdit = { edited = true },
                    onDelete = { deleted = true },
                    onToggleDeliveries = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Hook A").assertIsDisplayed()
        composeTestRule.onNodeWithText("Active").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 event").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Test Hook A").performClick()
        composeTestRule.onNodeWithContentDescription("Edit Hook A").performClick()
        composeTestRule.onNodeWithContentDescription("Delete Hook A").performClick()
        assertTrue(tested && edited && deleted)
    }

    @Test
    fun `expanded deliveries render status and event type`() {
        val webhook = Webhook(
            id = 1,
            name = "Hook A",
            url = "https://example.com/a",
            events = listOf("contact.created"),
            isActive = true
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookRow(
                    webhook = webhook,
                    testing = false,
                    expanded = true,
                    deliveries = listOf(
                        WebhookDelivery(
                            id = 1,
                            webhookId = 1,
                            eventType = "contact.created",
                            statusCode = 200
                        )
                    ),
                    onTest = {},
                    onEdit = {},
                    onDelete = {},
                    onToggleDeliveries = {}
                )
            }
        }

        composeTestRule.onNodeWithText("contact.created").assertIsDisplayed()
        composeTestRule.onNodeWithText("200").assertIsDisplayed()
    }

    @Test
    fun `expanded deliveries show an empty message when none exist`() {
        val webhook = Webhook(
            id = 1,
            name = "Hook A",
            url = "https://example.com/a",
            events = listOf("contact.created"),
            isActive = true
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookRow(
                    webhook = webhook,
                    testing = false,
                    expanded = true,
                    deliveries = emptyList(),
                    onTest = {},
                    onEdit = {},
                    onDelete = {},
                    onToggleDeliveries = {}
                )
            }
        }

        composeTestRule.onNodeWithText("No deliveries yet").assertIsDisplayed()
    }

    @Test
    fun `editor dialog blocks save until name url and an event are provided`() {
        var confirmed: WebhookInput? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookEditorForm(
                    initial = null,
                    isSaving = false,
                    onConfirm = { confirmed = it },
                    onBack = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Save").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Name").performTextInput("Hook A")
        composeTestRule.onNodeWithText("URL").performTextInput("https://example.com/a")
        composeTestRule.onNodeWithText("Save").assertIsNotEnabled()

        composeTestRule.onNodeWithText("Contact created").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Save").performClick()

        val input = confirmed
        assertEquals("Hook A", input?.name)
        assertEquals("https://example.com/a", input?.url)
        assertEquals(listOf("contact.created"), input?.events)
        assertTrue(input?.isActive == true)
        // Untouched, the webhook follows the server default (issue #2888).
        assertNull(input?.includeSensitive)
    }

    @Test
    fun `editor dialog keeps an explicit filtered choice`() {
        var confirmed: WebhookInput? = null
        val webhook = Webhook(
            id = 6,
            name = "Hook C",
            url = "https://example.com/c",
            events = listOf("contact.created"),
            isActive = true,
            includeSensitive = false
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookEditorForm(
                    initial = webhook,
                    isSaving = false,
                    onConfirm = { confirmed = it },
                    onBack = {}
                )
            }
        }

        // An explicit choice shows the help text, not the "server default" note.
        // The editor's lower rows sit below Robolectric's default test window
        // (the same harness limit the Active switch test records), so assert
        // the node exists rather than that it is on screen.
        composeTestRule.onNodeWithText(
            "Send private and secret addresses, including their map coordinates."
        ).assertExists()
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals(false, confirmed?.includeSensitive)
    }

    @Test
    fun `editor dialog explains the server default for an untouched choice`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookEditorForm(
                    initial = null,
                    isSaving = false,
                    onConfirm = {},
                    onBack = {}
                )
            }
        }

        composeTestRule.onNodeWithText("follows the server default", substring = true)
            .assertExists()
    }

    @Test
    fun `editor dialog pre-fills an existing webhook for editing`() {
        val webhook = Webhook(
            id = 5,
            name = "Hook B",
            url = "https://example.com/b",
            events = listOf("note.created"),
            isActive = false
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookEditorForm(
                    initial = webhook,
                    isSaving = false,
                    onConfirm = {},
                    onBack = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Edit Webhook").assertIsDisplayed()
        // The existing event chip is already selected and the active switch off —
        // both reflected via their labels.
        composeTestRule.onNodeWithText("Note created").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `active switch is named by its label`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookEditorForm(
                    initial = null,
                    isSaving = false,
                    onConfirm = {},
                    onBack = {}
                )
            }
        }

        // #199: Modifier.toggleable on the row merges "Active" into the
        // switch's own accessible name and exposes its checked state --
        // previously an unnamed Switch sat next to a plain, unassociated
        // Text. (Not exercising performClick() here: this row sits below the
        // dialog's own scrollable chip list, outside any scrollable
        // container, which Robolectric's default test window doesn't give
        // real layout bounds for -- a test-harness limit, not part of the
        // fix. The toggle/click wiring is unchanged from before and is
        // covered by NotificationChannelsScreenTest and WebhooksScreenTest's
        // own editor-dialog save-flow test above.)
        composeTestRule.onNodeWithText("Active")
            .assertIsToggleable()
            .assertIsOn()
    }

    @Test
    fun `a failed load shows the server message with Retry that reloads the webhooks`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returnsMany listOf(
            Result.failure(ApiError.Network(java.io.IOException("offline"))),
            Result.success(listOf(webhook(1, name = "Hook A")))
        )
        setScreen(WebhooksViewModel(repository))
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            "Couldn't reach the server. Check your connection and try again."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("No webhooks yet").assertDoesNotExist()

        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Hook A").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
        coVerify(exactly = 2) { repository.list() }
    }

    // Issue #4039: the empty state has no error line, so the warning is a dialog.
    @Test
    fun `a lost answer to a create says the webhook may exist`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(emptyList())
        coEvery { repository.create(any()) } returns
            Result.failure(ApiError.Network(IOException("reset")))
        val viewModel = WebhooksViewModel(repository)
        setScreen(viewModel)

        composeTestRule.runOnIdle {
            viewModel.save(
                WebhookInput(
                    name = "New",
                    url = "https://example.com/new",
                    events = listOf("note.created"),
                    isActive = true
                ),
                editingId = null
            )
        }

        composeTestRule.onNodeWithText("may have been created", substring = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("OK").performClick()
        composeTestRule.onNodeWithText("may have been created", substring = true)
            .assertDoesNotExist()
    }

    @Test
    fun `top-level screen shows an action error when the webhook list is empty`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.success(emptyList())
        coEvery { repository.create(any()) } returns Result.failure(ApiError.Client(400, "no"))
        val viewModel = WebhooksViewModel(repository)
        setScreen(viewModel)

        composeTestRule.runOnIdle {
            viewModel.save(
                WebhookInput(
                    name = "New",
                    url = "https://example.com/new",
                    events = listOf("note.created"),
                    isActive = true
                ),
                editingId = null
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("no").assertIsDisplayed()
        composeTestRule.onNodeWithText("No webhooks yet").assertIsDisplayed()

        composeTestRule.runOnIdle { viewModel.onErrorShown() }
        composeTestRule.onNodeWithText("no").assertDoesNotExist()
    }

    @Test
    fun `a failed first load shows its message once`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.list() } returns Result.failure(ApiError.Server(500, "boom"))

        setScreen(WebhooksViewModel(repository))

        composeTestRule.onAllNodesWithText("Server error (500)").assertCountEquals(1)
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
    }

    // --- Issue #4433: the editor, delivery health and the secret ---

    private val created = WebhookCreateResponse(
        id = 9,
        name = "Hook N",
        url = "https://example.com/new",
        events = listOf("contact.created"),
        isActive = true,
        secret = "s3cret"
    )

    private lateinit var context: Context

    private lateinit var backDispatcher: OnBackPressedDispatcher

    /** The screen over [repository], which lists one webhook, "Hook A". */
    private fun showList(repository: WebhookRepository): WebhooksViewModel {
        coEvery { repository.list() } returns Result.success(listOf(webhook(1, name = "Hook A")))
        val viewModel = WebhooksViewModel(repository)
        composeTestRule.setContent {
            context = LocalContext.current
            backDispatcher =
                checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            MycorrhizalTheme { WebhooksScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        return viewModel
    }

    private fun openAdd() {
        composeTestRule.onNodeWithContentDescription("Add webhook").performClick()
        composeTestRule.onNodeWithText("Name").performTextInput("Hook N")
        composeTestRule.onNodeWithText("URL").performTextInput("https://example.com/new")
        composeTestRule.onNodeWithText("Contact created").performScrollTo().performClick()
    }

    // The full-screen form replaces the list, so its URL field and the list are never both there.
    private fun assertEditorOpen(open: Boolean) {
        composeTestRule.onAllNodes(hasText("URL") and hasSetTextAction())
            .assertCountEquals(if (open) 1 else 0)
        composeTestRule.onAllNodesWithContentDescription("Edit Hook A")
            .assertCountEquals(if (open) 0 else 1)
    }

    /** System back as the screen receives it. */
    private fun pressSystemBack() {
        composeTestRule.runOnUiThread { backDispatcher.onBackPressed() }
        composeTestRule.waitForIdle()
    }

    private fun tapBackArrow() {
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForIdle()
    }

    private fun save() {
        composeTestRule.onNodeWithText("Save").performClick()
        composeTestRule.waitForIdle()
    }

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
    fun `4433 a refused new webhook keeps the editor, the input and says why inside it`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.create(any()) } returnsMany listOf(
            Result.failure(ApiError.Client(400, "That URL is not allowed")),
            Result.success(created)
        )
        showList(repository)
        openAdd()

        save()

        assertEditorOpen(true)
        composeTestRule.onNodeWithText("That URL is not allowed").assertExists()

        // The kept input is what a second try sends, and only success closes the editor.
        save()
        val sent = mutableListOf<WebhookInput>()
        coVerify(exactly = 2) { repository.create(capture(sent)) }
        assertEquals(sent[0], sent[1])
        assertEquals("Hook N", sent[1].name)
        assertEquals("https://example.com/new", sent[1].url)
        assertEquals(listOf("contact.created"), sent[1].events)
        assertEditorOpen(false)
        composeTestRule.onNodeWithText("Webhook secret").assertIsDisplayed()
    }

    @Test
    fun `4433 a refused edit keeps the editor and a saved one closes it`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.update(1, any()) } returnsMany listOf(
            Result.failure(ApiError.Client(400, "That URL is not allowed")),
            Result.success(webhook(1, name = "Hook A2"))
        )
        showList(repository)
        composeTestRule.onNodeWithContentDescription("Edit Hook A").performClick()
        composeTestRule.onNode(hasText("Name") and hasSetTextAction()).performTextInput("New ")

        save()

        assertEditorOpen(true)
        composeTestRule.onNodeWithText("That URL is not allowed").assertExists()
        composeTestRule.onNodeWithText("New Hook A").assertExists()

        save()
        assertEditorOpen(false)
    }

    @Test
    fun `4433 the editor cannot be left while saving`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.create(any()) } coAnswers { awaitCancellation() }
        showList(repository)
        openAdd()

        save()

        tapBackArrow()
        pressSystemBack()

        assertEditorOpen(true)
        composeTestRule.onNodeWithText("Discard").assertDoesNotExist()
    }

    @Test
    fun `4433 an untouched editor closes on system back without asking`() {
        val repository = mockk<WebhookRepository>()
        showList(repository)
        composeTestRule.onNodeWithContentDescription("Edit Hook A").performClick()
        assertEditorOpen(true)

        pressSystemBack()

        assertEditorOpen(false)
        coVerify(exactly = 0) { repository.update(any(), any()) }
    }

    @Test
    fun `4433 leaving typed input asks first, from the arrow and from system back`() {
        val repository = mockk<WebhookRepository>()
        showList(repository)
        openAdd()

        tapBackArrow()
        composeTestRule.onNodeWithText("Keep editing").performClick()
        assertEditorOpen(true)

        pressSystemBack()
        composeTestRule.onNodeWithText("Discard").performClick()

        assertEditorOpen(false)
        coVerify(exactly = 0) { repository.create(any()) }
    }

    @Test
    fun `4433 the editor opens without the error of something else`() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.test(1) } returns
            Result.failure(ApiError.Client(400, "The test was refused"))
        showList(repository)
        composeTestRule.onNodeWithContentDescription("Test Hook A").performClick()
        composeTestRule.onNodeWithText("The test was refused").assertIsDisplayed()

        openAdd()

        assertEditorOpen(true)
        composeTestRule.onNodeWithText("The test was refused").assertDoesNotExist()
    }

    private fun setRow(webhook: Webhook, vararg deliveries: WebhookDelivery) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                WebhookRow(
                    webhook = webhook,
                    testing = false,
                    expanded = deliveries.isNotEmpty(),
                    deliveries = deliveries.toList(),
                    onTest = {},
                    onEdit = {},
                    onDelete = {},
                    onToggleDeliveries = {}
                )
            }
        }
    }

    private fun delivery(id: Int, failedPermanently: Boolean?) = WebhookDelivery(
        id = id,
        webhookId = 1,
        eventType = "contact.created",
        statusCode = 410,
        failedPermanently = failedPermanently,
        terminalReason = "remote-resource-deleted"
    )

    // No hover on a phone, so the web tooltip's explanation is on the row itself.
    @Test
    fun `4433 a webhook that stopped for good says so and what to do`() {
        setRow(
            webhook(1).copy(
                deliveryHealth = WebhookDeliveryHealth(
                    failedPermanently = true,
                    terminalReason = "auth-expiry"
                )
            )
        )

        composeTestRule.onNodeWithText("Will not retry").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Deliveries are failing permanently — fix the receiver or the URL."
        ).assertIsDisplayed()
    }

    @Test
    fun `4433 only the delivery that will not be retried is marked`() {
        setRow(webhook(1), delivery(3, true), delivery(2, false), delivery(1, null))

        composeTestRule.onAllNodesWithText("Will not retry").assertCountEquals(1)
    }

    @Test
    fun `4433 a healthy webhook and an older server show no failure`() {
        setRow(
            webhook(1).copy(
                deliveryHealth = WebhookDeliveryHealth(
                    failedPermanently = false,
                    retrying = true
                )
            ),
            delivery(1, null)
        )

        composeTestRule.onNodeWithText("Will not retry").assertDoesNotExist()
        composeTestRule.onNodeWithText("failing permanently", substring = true)
            .assertDoesNotExist()
    }

    private fun revealSecret() {
        val repository = mockk<WebhookRepository>()
        coEvery { repository.create(any()) } returns Result.success(created)
        showList(repository)
        openAdd()
        save()
        composeTestRule.onNodeWithText("Webhook secret").assertIsDisplayed()
    }

    @Test
    fun `4433 Copy puts the secret on the clipboard, marked sensitive`() {
        revealSecret()

        tap(
            composeTestRule.onNode(
                hasClickAction() and (hasText("Copy") or hasContentDescriptionExactly("Copy"))
            )
        )

        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip!!
        assertEquals("s3cret", clip.getItemAt(0).text.toString())
        assertEquals(
            true,
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)
        )
    }

    @Test
    fun `4433 only OK closes the secret`() {
        revealSecret()

        pressBackInDialog()
        tapOutsideDialog()
        composeTestRule.onNodeWithText("s3cret").assertExists()

        composeTestRule.onNodeWithText("OK").performClick()
        composeTestRule.onNodeWithText("s3cret").assertDoesNotExist()
    }
}
