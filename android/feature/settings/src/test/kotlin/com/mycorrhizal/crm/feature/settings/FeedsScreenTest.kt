package com.mycorrhizal.crm.feature.settings

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasContentDescriptionExactly
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.RAW_SERVER_TEXT
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.TOKEN
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.ada
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.address
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.news
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.timeout
import com.mycorrhizal.crm.feature.settings.FakeFeedServer.Companion.weekly
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog

/**
 * Issue #3902: Settings > Integrations > Feeds, over its real view model and a fake server. TC
 * numbers are the ticket's. A row is found by its test tag, "feed-row-<id>". The window is tall, so
 * the list does not scroll, and 320dp wide because a text field in a dialog hangs Robolectric in a
 * wider one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeedsScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val originalZone = TimeZone.getDefault()

    /** Six hours behind UTC in winter, so a time shown in UTC is a different time. */
    @Before
    fun pinZone() = TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))

    @After
    fun restoreZone() = TimeZone.setDefault(originalZone)

    private var backs = 0

    private fun show(
        server: FakeFeedServer,
        dateFormat: String = DateFormat.EU,
        is24Hour: Boolean = true
    ): FeedsViewModel {
        val viewModel = server.viewModel()
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalDateFormat provides dateFormat,
                LocalIs24Hour provides is24Hour
            ) {
                MycorrhizalTheme { FeedsScreen(onBack = { backs++ }, viewModel = viewModel) }
            }
        }
        composeTestRule.waitForIdle()
        return viewModel
    }

    private fun assertShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).onFirst()
            .reveal()
            .assertIsDisplayed()

    private fun assertNotShown(text: String) =
        composeTestRule.onAllNodes(hasText(text, substring = true)).assertCountEquals(0)

    /** A dialog may scroll; a node outside a scrolling container is where it is. */
    private fun SemanticsNodeInteraction.reveal() = apply {
        if (generateSequence(fetchSemanticsNode().parent) { it.parent }
                .any { hasScrollAction().matches(it) }
        ) {
            performScrollTo()
        }
    }

    private fun tap(node: SemanticsNodeInteraction) {
        node.reveal().assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
    }

    /** A button with this text, or an icon button with this name. */
    private fun isButton(name: String) =
        hasClickAction() and (hasText(name) or hasContentDescriptionExactly(name))

    private val inDialog = hasAnyAncestor(isDialog())

    private fun dialogButton(name: String) = composeTestRule.onNode(inDialog and isButton(name))

    private fun assertDialog(open: Boolean) =
        composeTestRule.onAllNodes(isDialog()).assertCountEquals(if (open) 1 else 0)

    private fun pressBack() {
        composeTestRule.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog)
                .onBackPressedDispatcher.onBackPressed()
        }
        composeTestRule.waitForIdle()
    }

    /** A tap outside the dialog's content, as the platform dispatches it to the dialog. */
    private fun tapOutside() {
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

    private fun complete(gate: CompletableDeferred<Unit>) {
        composeTestRule.runOnUiThread { gate.complete(Unit) }
        composeTestRule.waitForIdle()
    }

    // --- The list --------------------------------------------------------------------------------

    private fun assertRow(id: String, shown: Boolean) = composeTestRule
        .onAllNodes(hasTestTag("feed-row-$id"), useUnmergedTree = true)
        .assertCountEquals(if (shown) 1 else 0)

    /** Everything the row of feed [id] shows, whichever way it is split into texts. */
    private fun rowText(id: String): String = composeTestRule
        .onAllNodes(hasAnyAncestor(hasTestTag("feed-row-$id")), useUnmergedTree = true)
        .fetchSemanticsNodes()
        .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
        .joinToString(" | ") { it.text }

    private fun assertRowShows(id: String, vararg texts: String) {
        val row = rowText(id)
        texts.forEach { assertTrue("\"$it\" is not in the row: $row", it in row) }
    }

    private fun assertRowDoesNotShow(id: String, vararg texts: String) {
        val row = rowText(id)
        texts.forEach { assertFalse("\"$it\" is in the row: $row", it in row) }
    }

    private fun rotateButton(name: String) = composeTestRule.onNode(isButton("Rotate feed $name"))

    private fun revokeButton(name: String) = composeTestRule.onNode(isButton("Revoke feed $name"))

    private val revokeAll get() = composeTestRule.onNode(isButton(REVOKE_ALL) and !inDialog)

    @Test
    fun `each row shows name, kind, detail and last access, day first and 24-hour`() {
        show(FakeFeedServer(weekly, ada))

        composeTestRule.onNodeWithText("Feeds").assertIsDisplayed()
        assertShown("Anyone with a feed's URL can read it until you revoke it.")
        assertRowShows("f-weekly", "Weekly", "All contacts", "Headlines", "Last accessed", "Never")
        assertRowShows("f-ada", "Ada", "Full", "Last accessed", "22.12.2026 13:05")
        assertRowDoesNotShow("f-ada", "Never", "Headlines")
        assertRowDoesNotShow("f-weekly", "Full", "null")
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `the last access follows a month-first and 12-hour preference`() {
        show(FakeFeedServer(ada), DateFormat.US, is24Hour = false)

        assertRowShows("f-ada", "12/22/2026 1:05 PM")
    }

    @Test
    fun `TC8 a contact feed is not shown as one of all contacts, nor by its raw id`() {
        show(FakeFeedServer(ada))

        // "One contact" or, with the name looked up as on the web, "Contact: ...".
        val row = rowText("f-ada")
        assertTrue(row, "One contact" in row || "Contact: " in row)
        assertRowDoesNotShow("f-ada", "All contacts", ada.entityId)
        rotateButton("Ada").assertIsEnabled()
        revokeButton("Ada").assertIsEnabled()
    }

    @Test
    fun `a kind and detail of a newer server are not passed off as known ones`() {
        val server = FakeFeedServer(weekly.copy(kind = "circle", detail = "summary"), news)
        show(server)

        assertRowShows("f-weekly", "Weekly")
        assertRowDoesNotShow("f-weekly", "All contacts", "One contact", "Headlines", "Full")

        tap(revokeButton("Weekly"))
        tap(dialogButton(REVOKE))
        assertRow("f-weekly", shown = false)
        assertRow("f-news", shown = true)
    }

    @Test
    fun `without feeds the screen says so and there is nothing to revoke`() {
        show(FakeFeedServer())

        assertShown(EMPTY)
        assertNotShown(RETRY)
        composeTestRule.onAllNodes(isCreate).onFirst().assertIsDisplayed().assertIsEnabled()
        val enabled = composeTestRule.onAllNodes(isButton(REVOKE_ALL)).fetchSemanticsNodes()
            .filter { it.config.getOrNull(SemanticsProperties.Disabled) == null }
        assertEquals("Revoke all can be tapped", 0, enabled.size)
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `while loading it claims neither an empty list nor an error`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeFeedServer(weekly).apply { listGate = gate })

        assertNotShown(EMPTY)
        assertNotShown(RETRY)

        complete(gate)
        assertRow("f-weekly", shown = true)
    }

    @Test
    fun `a failed load offers Retry and is not reported as no feeds`() {
        val server = FakeFeedServer(weekly).apply { listError = noConnection() }
        show(server)

        assertShown(OFFLINE)
        assertNotShown(EMPTY)

        server.listError = null
        tap(composeTestRule.onNodeWithText(RETRY))

        assertRow("f-weekly", shown = true)
        assertNotShown(OFFLINE)
    }

    @Test
    fun `the back button goes back`() {
        show(FakeFeedServer(weekly))

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, backs)
    }

    // --- Creating --------------------------------------------------------------------------------

    private val isCreate = isButton("Create feed") and !inDialog

    private val nameField get() =
        composeTestRule.onNode(hasSetTextAction() and hasText("Feed name"))

    private val create get() = composeTestRule.onNode(isButton("Create"))

    private val backArrow get() = composeTestRule.onNodeWithContentDescription("Back")

    /** The arrow in the top bar, and Discard when the form asks. */
    private fun leaveForm() {
        tap(backArrow)
        val discard = composeTestRule.onAllNodes(inDialog and isButton("Discard"))
        if (discard.fetchSemanticsNodes().isNotEmpty()) tap(discard.onFirst())
    }

    private fun pressSystemBack() {
        composeTestRule.runOnUiThread {
            composeTestRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeTestRule.waitForIdle()
    }

    /** An empty list may have a second Create button in its text. */
    private fun openCreate() {
        tap(composeTestRule.onAllNodes(isCreate).onFirst())
        nameField.assertIsDisplayed()
    }

    private fun typeName(text: String) {
        nameField.reveal().performTextReplacement(text)
        composeTestRule.waitForIdle()
    }

    private val isDropDown =
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)

    /** Works for two selectable rows as on the web, and for a LabelledDropdown. */
    private fun pickDetail(label: String) {
        val closed = composeTestRule.onAllNodes(isDropDown)
        if (closed.fetchSemanticsNodes().isNotEmpty()) tap(closed.onFirst())
        tap(composeTestRule.onNode(hasText(label) and hasClickAction() and !isDropDown))
    }

    private fun assertDetail(label: String) = listOf("Headlines", "Full").forEach {
        val chosen = (isSelected() and hasText(it)) or
            (isDropDown and hasContentDescription(", $it", substring = true))
        composeTestRule.onAllNodes(chosen).assertCountEquals(if (it == label) 1 else 0)
    }

    private fun createWeekly() {
        openCreate()
        typeName("Weekly")
        tap(create)
    }

    private fun assertAddressShown(expected: String) {
        composeTestRule.onNode(inDialog and hasText(expected)).assertIsDisplayed()
        assertShown("This URL is shown once.")
    }

    private fun assertNoAddress() = assertNotShown(TOKEN)

    private fun closeAddress() {
        tap(dialogButton(DONE))
        assertDialog(open = false)
        assertNoAddress()
    }

    @Test
    fun `TC3 a new feed is sent as headlines of all contacts and shows its address`() {
        val server = FakeFeedServer(ada)
        show(server)
        openCreate()
        assertDetail("Headlines")
        assertShown("A feed reader keeps its own copy of everything the feed contains")
        composeTestRule.assertAccessibleSemantics()
        typeName("Weekly")
        assertEquals("typing alone sends something", 0, server.count("create"))
        tap(create)

        val sent = server.creates.single()
        assertEquals(
            listOf("Weekly", "aggregate", null, "headlines"),
            listOf(sent.name, sent.kind, sent.entityId, sent.detail)
        )
        assertShown("Feed created")
        assertAddressShown(address(1))
        dialogButton(COPY).assertIsDisplayed().assertIsEnabled()
        dialogButton(SHARE).assertIsDisplayed().assertIsEnabled()
        composeTestRule.assertAccessibleSemantics()

        closeAddress()
        assertRowShows("new-1", "Weekly", "All contacts", "Headlines", "Never")
        assertRow("f-ada", shown = true)
    }

    @Test
    fun `only the full level warns that note text is copied, and it is sent as full`() {
        val server = FakeFeedServer()
        show(server)
        openCreate()
        typeName("Weekly")
        assertNotShown(FULL_WARNING)

        pickDetail("Full")
        assertDetail("Full")
        assertShown(FULL_WARNING)
        pickDetail("Headlines")
        assertDetail("Headlines")
        assertNotShown(FULL_WARNING)
        pickDetail("Full")
        tap(create)

        assertEquals("full", server.creates.single().detail)
        closeAddress()
        assertRowShows("new-1", "Full")
    }

    @Test
    fun `TC9 Create is disabled while the name is blank or has 101 characters`() {
        val server = FakeFeedServer()
        show(server)
        openCreate()

        listOf("", "   ", "n".repeat(101)).forEach { name ->
            typeName("")
            typeName(name)
            create.assertIsNotEnabled().performClick()
            composeTestRule.waitForIdle()
        }

        assertEquals(0, server.count("create"))
    }

    private fun assertNameAccepted(name: String) {
        val server = FakeFeedServer()
        show(server)
        openCreate()
        typeName(name)

        tap(create)

        assertEquals(name, server.creates.single().name)
        assertAddressShown(address(1))
    }

    @Test
    fun `TC9 a name of one character is accepted`() = assertNameAccepted("n")

    @Test
    fun `TC9 a name of 100 characters is accepted in full`() = assertNameAccepted("n".repeat(100))

    private fun assertCreatesNothing(leave: () -> Unit) {
        val server = FakeFeedServer(weekly)
        show(server)
        openCreate()
        typeName("Never made")

        leave()

        assertDialog(open = false)
        assertEquals(listOf("list"), server.calls)
        assertNotShown("Never made")
    }

    @Test
    fun `leaving the form creates nothing`() = assertCreatesNothing(::leaveForm)

    @Test
    fun `system back out of the form creates nothing and stays on the screen`() {
        assertCreatesNothing {
            pressSystemBack()
            tap(dialogButton("Discard"))
        }
        assertEquals(0, backs)
        assertFalse(composeTestRule.activity.isFinishing)
        assertRow(weekly.id, shown = true)
    }

    // Issue #4457: a body that scrolls is a full-screen form (docs/android-app.md).
    @Test
    fun `creating opens a full-screen form in place of the list`() {
        show(FakeFeedServer(weekly))
        openCreate()

        assertDialog(open = false)
        composeTestRule.onNodeWithText("Create Feed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("form-save-bar").assertIsDisplayed()
        assertRow(weekly.id, shown = false)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp", fontScale = 2f)
    fun `with large text Create stays on screen and the whole form can be reached`() {
        show(FakeFeedServer())
        openCreate()
        assertDialog(open = false)

        listOf("Headlines", "Full").forEach { label ->
            pickDetail(label)
            assertDetail(label)
            create.assertIsDisplayed()
        }
        assertShown("A feed reader keeps its own copy of everything the feed contains")
        create.assertIsDisplayed()
    }

    @Test
    fun `leaving a changed form asks first, and keeping it keeps what was typed`() {
        val server = FakeFeedServer()
        show(server)
        openCreate()
        typeName("Weekly")

        tap(backArrow)
        tap(dialogButton("Keep editing"))

        composeTestRule.onNode(hasSetTextAction() and hasText("Weekly")).assertExists()
        tap(create)
        assertEquals("Weekly", server.creates.single().name)
    }

    @Test
    fun `an unchanged form closes without a question`() {
        show(FakeFeedServer(weekly))
        openCreate()

        tap(backArrow)

        assertDialog(open = false)
        assertRow(weekly.id, shown = true)
        assertEquals(0, backs)
    }

    @Test
    fun `the form cannot be left while its feed is being created`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeFeedServer().apply { createGate = gate })
        createWeekly()

        backArrow.performClick()
        pressSystemBack()

        assertDialog(open = false)
        composeTestRule.onNode(hasSetTextAction() and hasText("Weekly")).assertExists()
        assertEquals(0, backs)
        assertFalse(composeTestRule.activity.isFinishing)
        complete(gate)
        assertAddressShown(address(1))
    }

    @Test
    fun `Create is disabled while a feed is being created`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer().apply { createGate = gate }
        show(server)
        createWeekly()

        val again = composeTestRule.onAllNodes(isButton("Create"))
        if (again.fetchSemanticsNodes().isNotEmpty()) {
            again.onFirst().assertIsNotEnabled().performClick()
        }
        assertNoAddress()
        complete(gate)

        assertEquals(1, server.count("create"))
        assertAddressShown(address(1))
    }

    @Test
    fun `a failed create says so, keeps what was typed and can be tried again`() {
        val server = FakeFeedServer().apply { createError = serverError() }
        show(server)
        openCreate()
        typeName("Weekly")
        pickDetail("Full")
        tap(create)

        assertShown(SERVER_ERROR)
        assertNotShown(RAW_SERVER_TEXT)
        assertNoAddress()
        composeTestRule.onNode(hasSetTextAction() and hasText("Weekly")).assertExists()
        assertDetail("Full")

        server.createError = null
        tap(create)

        assertAddressShown(address(1))
        assertEquals(listOf("full", "full"), server.creates.map { it.detail })
        closeAddress()
        assertNotShown(SERVER_ERROR)
    }

    @Test
    fun `the limit of 50 feeds is explained`() {
        val server = FakeFeedServer(weekly).apply {
            createError = ApiError.Client(
                422,
                RAW_SERVER_TEXT,
                ErrorReason(ErrorReasonCode.FEED_LIMIT_REACHED, mapOf("max" to 50))
            )
        }
        show(server)
        createWeekly()

        assertShown("maximum 50 active feeds")
        assertNotShown(RAW_SERVER_TEXT)
    }

    @Test
    fun `the address is shown even when reading the list again fails`() {
        val server = FakeFeedServer(ada)
        show(server)
        server.listError = noConnection()

        createWeekly()

        assertAddressShown(address(1))
        closeAddress()
        assertRow("f-ada", shown = true)
    }

    @Test
    fun `nothing can be created until the list was read`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer().apply {
            listGate = gate
            listError = noConnection()
        }
        show(server)
        composeTestRule.onAllNodes(isCreate).onFirst().assertIsNotEnabled()

        complete(gate)

        composeTestRule.onAllNodes(isCreate).onFirst().assertIsNotEnabled()
    }

    @Test
    fun `turning the phone keeps what was typed into the create form`() {
        val viewModel = FakeFeedServer().viewModel()
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent {
            MycorrhizalTheme { FeedsScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        openCreate()
        typeName("Weekly")
        pickDetail("Full")

        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.waitForIdle()

        composeTestRule.onNode(hasSetTextAction() and hasText("Weekly")).assertExists()
        assertDetail("Full")
    }

    @Test
    fun `a new form starts afresh`() {
        show(FakeFeedServer())
        openCreate()
        typeName("Weekly")
        pickDetail("Full")
        leaveForm()

        openCreate()

        composeTestRule.onNode(hasSetTextAction() and hasText("All contacts")).assertExists()
        assertDetail("Headlines")
    }

    @Test
    fun `a create without an answer says the feed may exist`() {
        show(FakeFeedServer().apply { createLostAnswer = timeout() })

        createWeekly()

        assertShown("\u201cWeekly\u201d may have been created")
    }

    @Test
    fun `a rotation without an answer says the old address may be dead`() {
        show(FakeFeedServer(weekly).apply { rotateLostAnswer = noConnection() })

        tap(rotateButton("Weekly"))
        tap(dialogButton("Rotate"))

        assertShown("The old address of \u201cWeekly\u201d may have stopped working")
    }

    @Test
    fun `the screen cannot be left while a new address is on its way`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeFeedServer(weekly).apply { rotateGate = gate })
        tap(rotateButton("Weekly"))
        tap(dialogButton("Rotate"))

        composeTestRule.onNodeWithContentDescription("Back").assertIsNotEnabled()
        composeTestRule.runOnUiThread {
            composeTestRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeTestRule.waitForIdle()
        assertFalse(composeTestRule.activity.isFinishing)

        complete(gate)
        assertAddressShown(address(1))
    }

    @Test
    fun `rows left from before a failed re-read are marked and can be retried`() {
        val server = FakeFeedServer(weekly, news)
        show(server)
        server.listError = noConnection()
        tap(revokeButton("Weekly"))
        tap(dialogButton("Revoke"))

        assertShown(OFFLINE)
        server.listError = null
        tap(composeTestRule.onNodeWithText(RETRY))

        assertNotShown(OFFLINE)
        assertRow("f-news", shown = true)
    }

    // --- Copy and Share --------------------------------------------------------------------------

    private val clipboard get() = composeTestRule.activity
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    @Test
    fun `TC3 Copy puts exactly the address on the clipboard, and nothing does so by itself`() {
        show(FakeFeedServer())
        createWeekly()
        assertNull("copied without asking", clipboard.primaryClip)

        tap(dialogButton(COPY))

        val clip = clipboard.primaryClip!!
        assertEquals(1, clip.itemCount)
        assertEquals(address(1), clip.getItemAt(0).text.toString())
        // Android shows the label to other apps and in its own clipboard overlay.
        assertFalse("in the label", TOKEN in "${clip.description.label}")
        assertEquals(
            "the clipped address is a credential",
            true,
            clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE)
        )
        assertAddressShown(address(1))
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp", fontScale = 2f)
    fun `on a small screen with large text the dialog scrolls to Copy`() {
        show(FakeFeedServer())
        createWeekly()

        tap(dialogButton(COPY))

        assertEquals(address(1), clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test
    fun `Back does not close the dialog with the address`() {
        show(FakeFeedServer())
        createWeekly()

        pressBack()

        assertAddressShown(address(1))
        assertDialog(open = true)
        closeAddress()
    }

    @Test
    fun `a tap outside does not close the dialog with the address`() {
        show(FakeFeedServer())
        createWeekly()

        tapOutside()

        assertAddressShown(address(1))
        assertDialog(open = true)
        closeAddress()
    }

    @Suppress("DEPRECATION") // Bundle.get: whatever the type of an extra is.
    @Test
    fun `TC3 Share sends exactly the address as plain text, and only that`() {
        show(FakeFeedServer())
        createWeekly()
        val shadow = shadowOf(composeTestRule.activity)
        assertNull("shared without asking", shadow.peekNextStartedActivity())

        tap(dialogButton(SHARE))

        val started = shadow.nextStartedActivity
        val send = if (started.action == Intent.ACTION_CHOOSER) {
            assertFalse("in the title", TOKEN in "${started.extras?.get(Intent.EXTRA_TITLE)}")
            started.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
        } else {
            started
        }
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertNull("the user picks the app", send.component ?: send.`package`)
        assertNull(send.data)
        assertEquals(address(1), send.getStringExtra(Intent.EXTRA_TEXT))
        send.extras!!.keySet().minus(Intent.EXTRA_TEXT).forEach { key ->
            assertFalse("also in $key", TOKEN in "${send.extras!!.get(key)}")
        }
        assertNull("shared twice", shadow.nextStartedActivity)
        assertNull("copied as well", clipboard.primaryClip)
        assertAddressShown(address(1))
    }

    // --- Rotating --------------------------------------------------------------------------------

    @Test
    fun `TC5 rotating asks first, then shows the new address for the one row`() {
        val server = FakeFeedServer(weekly, news)
        show(server)

        tap(rotateButton("Weekly"))
        assertShown("Rotating \"Weekly\" immediately revokes its URL")
        assertEquals("before the confirmation", listOf("list"), server.calls)
        composeTestRule.assertAccessibleSemantics()
        tap(dialogButton("Rotate"))

        assertEquals(1, server.count("rotate f-weekly"))
        assertShown("Feed rotated")
        assertAddressShown(address(1))
        tap(dialogButton(COPY))
        assertEquals(address(1), clipboard.primaryClip!!.getItemAt(0).text.toString())

        closeAddress()
        assertRow("f-weekly", shown = false)
        assertRowShows("new-1", "Weekly")
        assertRow("f-news", shown = true)
    }

    @Test
    fun `rotating again needs a new confirmation and shows the second address`() {
        val server = FakeFeedServer(weekly)
        show(server)

        (1..2).forEach { number ->
            tap(rotateButton("Weekly"))
            assertNoAddress()
            tap(dialogButton("Rotate"))
            assertAddressShown(address(number))
            closeAddress()
        }

        assertEquals(1, server.count("rotate f-weekly"))
        assertEquals(1, server.count("rotate new-1"))
    }

    @Test
    fun `a feed that is being rotated cannot be rotated again`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeFeedServer(weekly).apply { rotateGate = gate }
        show(server)
        tap(rotateButton("Weekly"))
        tap(dialogButton("Rotate"))

        // Either the dialog stays, with its button disabled, or the row's button is.
        val confirm = composeTestRule.onAllNodes(inDialog and isButton("Rotate"))
        if (confirm.fetchSemanticsNodes().isNotEmpty()) {
            confirm.onFirst().assertIsNotEnabled().performClick()
        } else {
            rotateButton("Weekly").assertIsNotEnabled()
        }
        complete(gate)

        assertEquals(1, server.count("rotate f-weekly"))
        assertAddressShown(server.working.values.single())
    }

    @Test
    fun `a failed rotation says so, shows no address and keeps the row`() {
        val server = FakeFeedServer(weekly).apply { rotateError = noConnection() }
        show(server)

        tap(rotateButton("Weekly"))
        tap(dialogButton("Rotate"))

        assertShown(OFFLINE)
        assertNoAddress()
        assertRow("f-weekly", shown = true)
    }

    // --- Revoking --------------------------------------------------------------------------------

    @Test
    fun `TC6 nothing is revoked until the dialog is confirmed, then the row disappears`() {
        val server = FakeFeedServer(weekly, news)
        show(server)

        tap(revokeButton("Weekly"))
        assertShown("Are you sure you want to revoke \"Weekly\"?")
        assertEquals(listOf("list"), server.calls)
        assertRow("f-weekly", shown = true)

        tap(dialogButton(REVOKE))

        assertDialog(open = false)
        assertEquals(1, server.count("revoke f-weekly"))
        assertRow("f-weekly", shown = false)
        assertRow("f-news", shown = true)
    }

    @Test
    fun `a failed revoke says so and keeps the row`() {
        val server = FakeFeedServer(weekly).apply { revokeError = serverError() }
        show(server)

        tap(revokeButton("Weekly"))
        tap(dialogButton(REVOKE))

        assertShown(SERVER_ERROR)
        assertNotShown(RAW_SERVER_TEXT)
        assertRow("f-weekly", shown = true)
    }

    @Test
    fun `revoking a feed already gone on the server removes the row without an error`() {
        val server = FakeFeedServer(weekly, news)
        show(server)
        server.revokeElsewhere("f-weekly")

        tap(revokeButton("Weekly"))
        tap(dialogButton(REVOKE))

        assertRow("f-weekly", shown = false)
        assertRow("f-news", shown = true)
        assertNotShown(OFFLINE)
        assertNotShown(SERVER_ERROR)
    }

    private fun assertChangesNothing(leave: () -> Unit) {
        val server = FakeFeedServer(weekly, news)
        show(server)

        listOf(rotateButton("Weekly"), revokeButton("Weekly"), revokeAll).forEach {
            tap(it)
            assertDialog(open = true)
            leave()
            assertDialog(open = false)
        }

        assertEquals(listOf("list"), server.calls)
        assertRow("f-weekly", shown = true)
        assertRow("f-news", shown = true)
        assertNoAddress()
    }

    @Test
    fun `TC6 Cancel changes nothing in any of the three confirmations`() =
        assertChangesNothing { tap(dialogButton(CANCEL)) }

    @Test
    fun `TC6 Back changes nothing in any of the three confirmations`() =
        assertChangesNothing { pressBack() }

    private fun revokeAll(server: FakeFeedServer, question: String) {
        show(server)
        tap(revokeAll)
        assertShown(question)
        assertEquals("before the confirmation", listOf("list"), server.calls)
        tap(dialogButton(REVOKE_ALL))
        assertDialog(open = false)
        assertEquals(1, server.count("revokeAll"))
    }

    @Test
    fun `TC7 revoking all asks with the count, empties the list and says how many`() {
        revokeAll(
            FakeFeedServer(weekly, ada, news),
            "Are you sure you want to revoke all 3 feeds?"
        )

        assertShown("3 feeds revoked")
        assertShown(EMPTY)
        listOf("f-weekly", "f-ada", "f-news").forEach { assertRow(it, shown = false) }
    }

    @Test
    fun `one feed is singular in the question and in the result`() {
        revokeAll(FakeFeedServer(weekly), "Are you sure you want to revoke 1 feed?")

        assertShown("1 feed revoked")
    }

    @Test
    fun `no feed left to revoke is reported as 0`() {
        // They were all revoked on the web after this list was loaded.
        revokeAll(FakeFeedServer(weekly).apply { revokedCount = 0 }, "revoke 1 feed?")

        assertShown("0 feeds revoked")
    }

    @Test
    fun `a failed revoke all says so, reports no count and keeps the rows`() {
        val server = FakeFeedServer(weekly, news).apply { revokeAllError = noConnection() }
        revokeAll(server, "revoke all 2 feeds?")

        assertShown(OFFLINE)
        assertNotShown("feeds revoked")
        assertRow("f-weekly", shown = true)
        assertRow("f-news", shown = true)
    }

    // --- Where the address must not be -----------------------------------------------------------

    /** The state the system keeps when it stops the app, dialogs included. */
    private fun savedState(): String {
        val saved = Bundle()
        composeTestRule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation()
                .callActivityOnSaveInstanceState(composeTestRule.activity, saved)
        }
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(saved)
            String(parcel.marshall(), Charsets.ISO_8859_1)
        } finally {
            parcel.recycle()
        }
    }

    /** Last in a test: afterwards the compose rule no longer finds the screen. */
    private fun assertNotSaved() {
        val saved = savedState()
        listOf(Charsets.UTF_8, Charsets.UTF_16LE).forEach { charset ->
            val secret = String(TOKEN.toByteArray(charset), Charsets.ISO_8859_1)
            assertFalse("saved as $charset", secret in saved)
        }
    }

    @Test
    fun `TC4 a new address is not in the saved instance state while it is shown`() {
        show(FakeFeedServer())
        createWeekly()
        assertAddressShown(address(1))

        assertNotSaved()
    }

    @Test
    fun `TC4 a rotated address is not in the saved instance state while it is shown`() {
        show(FakeFeedServer(weekly))
        tap(rotateButton("Weekly"))
        tap(dialogButton("Rotate"))
        assertAddressShown(address(1))

        assertNotSaved()
    }

    @Test
    fun `TC4 a closed address is not in the saved instance state`() {
        show(FakeFeedServer())
        createWeekly()
        closeAddress()

        assertNotSaved()
    }

    @Test
    fun `turning the phone keeps the address, a closed one stays closed after a restart`() {
        val server = FakeFeedServer()
        var viewModel = server.viewModel()
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent {
            MycorrhizalTheme { FeedsScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        createWeekly()

        // The view model outlives a configuration change.
        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.waitForIdle()
        assertAddressShown(address(1))
        assertEquals(1, server.count("create"))
        closeAddress()

        // It does not outlive the process.
        viewModel = server.viewModel()
        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.waitForIdle()
        assertRow("new-1", shown = true)
        assertNoAddress()
        assertDialog(open = false)
    }

    @Test
    fun `TC10 the address is never logged`() {
        ShadowLog.clear()
        val server = FakeFeedServer()
        show(server)
        createWeekly()
        tap(dialogButton(COPY))
        tap(dialogButton(SHARE))
        closeAddress()
        tap(rotateButton("Weekly"))
        tap(dialogButton("Rotate"))
        closeAddress()
        server.rotateError = serverError()
        tap(rotateButton("Weekly"))
        tap(dialogButton("Rotate"))
        assertEquals(2, server.issued.size)

        val leaks = ShadowLog.getLogs()
            .filter { TOKEN in "${it.msg} ${it.throwable?.stackTraceToString()}" }
        assertEquals(emptyList<String>(), leaks.map { "${it.tag}: ${it.msg}" })
    }

    // --- The row in Integrations -----------------------------------------------------------------

    private var opened = 0

    private fun showIntegrations(
        version: AppVersion?,
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown
    ) {
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                MycorrhizalTheme {
                    IntegrationsSettingsScreen(onBack = {}, onFeeds = { opened++ })
                }
            }
        }
        composeTestRule.onNodeWithText("Integrations").assertIsDisplayed()
    }

    private fun assertRowOpensTheScreen() {
        tap(composeTestRule.onNode(hasText("Feeds") and hasClickAction()))
        assertEquals(1, opened)
    }

    @Test
    fun `TC11 a 1_2_0 server does not get the row`() {
        showIntegrations(AppVersion(1, 2, 0))
        composeTestRule.onNodeWithText("Webhooks").assertIsDisplayed()
        assertNotShown("Feeds")
    }

    @Test
    fun `TC11 a 1_3_0 server gets the row, which opens the screen`() {
        showIntegrations(AppVersion(1, 3, 0))
        assertRowOpensTheScreen()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `a server whose version is unknown gets the row`() {
        showIntegrations(version = null)
        assertRowOpensTheScreen()
    }

    @Test
    fun `TC11 the on-device server does not get the row`() {
        showIntegrations(AppVersion(1, 10, 0), embedded)
        assertNotShown("Feeds")
    }

    @Test
    fun `TC11 the gate follows the server version and the deployment`() {
        var version by mutableStateOf<AppVersion?>(AppVersion(1, 2, 0))
        var capabilities by mutableStateOf(ServerCapabilitiesInfo.Unknown)
        var supported: Boolean? = null
        composeTestRule.setContent {
            CompositionLocalProvider(
                LocalServerVersion provides version,
                LocalServerCapabilities provides capabilities
            ) {
                supported = rememberSettingsGating().feedsSupported
            }
        }

        listOf(
            Triple(AppVersion(1, 2, 0), ServerCapabilitiesInfo.Unknown, false),
            Triple(AppVersion(1, 3, 0), ServerCapabilitiesInfo.Unknown, true),
            Triple(null, ServerCapabilitiesInfo.Unknown, true),
            Triple(AppVersion(1, 3, 0), embedded, false),
            Triple(null, embedded, false)
        ).forEach { (candidate, deployment, expected) ->
            composeTestRule.runOnIdle {
                version = candidate
                capabilities = deployment
            }
            composeTestRule.runOnIdle {
                assertEquals("$candidate ${deployment.deployment}", expected, supported)
            }
        }
    }

    @Test
    fun `the route is the ticket's`() = assertEquals("settings/feeds", SettingsRoutes.FEEDS)

    private companion object {
        val embedded =
            ServerCapabilitiesInfo(deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED)

        const val EMPTY = "No feeds yet"
        const val RETRY = "Retry"
        const val CANCEL = "Cancel"
        const val REVOKE = "Revoke"
        const val REVOKE_ALL = "Revoke all"
        const val COPY = "Copy"
        const val SHARE = "Share"
        const val DONE = "Done, I saved it"
        const val FULL_WARNING = "will be copied into your feed reader"
        const val SERVER_ERROR = "Server error (500)"
        const val OFFLINE = "Couldn't reach the server"
    }
}
