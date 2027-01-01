package com.mycorrhizal.crm.feature.settings

import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.FAMILY_URL
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.NEW_PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.RAW_SERVER_TEXT
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.STORED_PASSWORD
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.family
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.loginRefused
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.noConnection
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.serverError
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.timeout
import com.mycorrhizal.crm.feature.settings.FakeContactSyncServer.Companion.work
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSyncResult
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog

/**
 * Issue #3901: the Contact sync section over its real view model and a fake server. TC numbers are
 * the ticket's. The window is tall, so the screen does not scroll, and 320dp wide because a text
 * field in a dialog hangs Robolectric in a wider one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactSyncScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun show(server: FakeContactSyncServer): CalendarSyncViewModel {
        val viewModel = server.viewModel()
        composeTestRule.setContent {
            MycorrhizalTheme { CalendarSyncScreen(onBack = {}, viewModel = viewModel) }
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

    /** The form may scroll; a node outside a scrolling container is where it is. */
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

    private fun button(text: String) = composeTestRule.onNode(hasClickAction() and hasText(text))

    // --- The section -----------------------------------------------------------------------------

    /** A button with this text, or an icon button with this name. */
    private val isAdd =
        hasClickAction() and (hasText(ADD) or hasContentDescription(ADD))

    private fun openAdd() {
        tap(composeTestRule.onNode(isAdd))
        nameField.assertIsDisplayed()
    }

    private fun openMenu(name: String) =
        tap(composeTestRule.onNodeWithContentDescription("More actions for $name"))

    private fun choose(name: String, action: String) {
        openMenu(name)
        tap(button(action))
    }

    @Test
    fun `the section is there with an Add action when nothing is connected yet`() {
        show(FakeContactSyncServer(books = emptyList()))

        assertShown("Contact sync")
        assertShown("Import contacts from a CardDAV address book.")
        assertShown("No address books connected yet.")
        assertShown("No calendars yet")
        composeTestRule.onNode(isAdd).assertIsDisplayed().assertIsEnabled()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `an address book has a menu with Edit, Sync now and Delete`() {
        show(FakeContactSyncServer(listOf(family(), work())))
        assertNotShown("No address books connected yet.")
        assertNotShown("from the web app")

        openMenu("Work")

        listOf("Edit", "Sync now", "Delete").forEach { button(it).assertIsEnabled() }
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `only a protected address book says that its password is set`() {
        show(FakeContactSyncServer(listOf(family(), work())))
        assertShown("Password set")
    }

    @Test
    fun `an unprotected address book does not say that a password is set`() {
        show(FakeContactSyncServer(listOf(work())))
        assertShown("Work")
        assertNotShown("Password set")
    }

    @Test
    fun `address books that could not be loaded are not reported as none`() {
        val server = FakeContactSyncServer().apply { listError = noConnection() }
        val viewModel = show(server)

        assertShown(OFFLINE)
        assertNotShown("No address books connected yet.")

        server.listError = null
        composeTestRule.runOnUiThread { viewModel.load() }
        composeTestRule.waitForIdle()
        assertShown("Family")
        assertNotShown(OFFLINE)
    }

    @Test
    fun `address books that are still loading are not reported as none`() {
        val gate = CompletableDeferred<Unit>()
        show(FakeContactSyncServer().apply { listGate = gate })
        assertNotShown("No address books connected yet.")

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        assertShown("Family")
    }

    // Issue #4442: the row's "Last synced" line is shared with calendars.
    @Test
    fun `an address book's last sync time follows the account's time format`() {
        val locale = Locale.getDefault()
        val zone = TimeZone.getDefault()
        try {
            // A locale with the other clock, so a time that follows the locale is wrong.
            Locale.setDefault(Locale.GERMANY)
            TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
            val book = family().copy(lastSyncedAt = "2026-08-14T19:05:09Z")
            val viewModel = FakeContactSyncServer(listOf(book)).viewModel()
            composeTestRule.setContent {
                CompositionLocalProvider(
                    LocalDateFormat provides DateFormat.ISO,
                    LocalIs24Hour provides false
                ) {
                    MycorrhizalTheme { CalendarSyncScreen(onBack = {}, viewModel = viewModel) }
                }
            }
            composeTestRule.waitForIdle()

            assertShown("Last synced 2026-08-14 2:05 PM")
        } finally {
            Locale.setDefault(locale)
            TimeZone.setDefault(zone)
        }
    }

    // --- The form --------------------------------------------------------------------------------

    private fun field(label: String) = composeTestRule.onNode(hasSetTextAction() and hasText(label))

    private val nameField get() = field("Name")
    private val urlField get() = field("Address book URL")
    private val usernameField get() = field("Username")
    private val passwordField get() = field("Password")

    private fun switch(label: String) =
        composeTestRule.onNode(isToggleable() and (hasText(label) or hasContentDescription(label)))

    private val save get() = button("Save")

    private fun SemanticsNodeInteraction.typed() =
        fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun type(field: SemanticsNodeInteraction, text: String) {
        field.reveal().performTextReplacement(text)
        composeTestRule.waitForIdle()
    }

    private fun assertFormClosed() =
        composeTestRule.onAllNodes(hasSetTextAction()).assertCountEquals(0)

    @Test
    fun `TC2 adding an address book from the form shows it in the section`() {
        val server = FakeContactSyncServer(books = emptyList())
        show(server)
        openAdd()

        assertShown("Enter the direct URL of a CardDAV address book collection.")
        listOf(nameField, urlField, usernameField, passwordField).forEach {
            assertEquals("", it.typed())
        }
        switch(AUTO_SYNC).assertIsOn()
        // There is no stored password to keep or to clear yet.
        assertNotShown(KEEP)
        assertNotShown(CLEAR)
        composeTestRule.assertAccessibleSemantics()

        type(nameField, "Friends")
        type(urlField, " https://dav.example.com/friends/ ")
        type(usernameField, "drew")
        type(passwordField, NEW_PASSWORD)
        tap(switch(AUTO_SYNC))
        assertEquals("typing alone sends something", 0, server.creates.size)
        tap(save)

        val sent = server.creates.single()
        assertEquals("Friends", sent.name)
        assertEquals("https://dav.example.com/friends/", sent.url)
        assertEquals("drew", sent.username)
        assertEquals(NEW_PASSWORD, sent.password)
        assertEquals(false, sent.syncEnabled)
        assertEquals("the first sync did not start at once", listOf(1), server.syncs)
        assertFormClosed()
        assertShown("Friends")
        assertShown("Password set")
        assertNotShown("No address books connected yet.")
    }

    @Test
    fun `TC3 Save is disabled while the name or the URL is blank`() {
        val server = FakeContactSyncServer(books = emptyList())
        show(server)
        openAdd()
        save.assertIsDisplayed().assertIsNotEnabled()

        type(nameField, "Friends")
        save.assertIsNotEnabled()
        type(urlField, "  ")
        save.assertIsNotEnabled()
        type(urlField, FAMILY_URL)
        save.assertIsEnabled()
        type(nameField, "  ")
        save.assertIsNotEnabled()
        nameField.reveal().performTextClearance()
        save.assertIsNotEnabled().performClick()
        composeTestRule.waitForIdle()

        assertEquals(0, server.creates.size)
    }

    /**
     * At [max] characters the text is saved in full. One more must not be sent, and must not be cut
     * off without a word: either Save is disabled or the field did not take it.
     */
    private fun assertLimit(label: String, max: Int, text: (Int) -> String) {
        val server = FakeContactSyncServer(books = emptyList())
        show(server)
        openAdd()
        type(nameField, "Friends")
        type(urlField, FAMILY_URL)
        val before = field(label).typed()

        type(field(label), text(max + 1))
        val disabled = save.fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Disabled) != null
        assertTrue(
            "$label: ${max + 1} characters can be saved",
            disabled || field(label).typed() == before
        )

        type(field(label), text(max))
        tap(save)

        val sent = server.creates.single()
        val value = when (label) {
            "Name" -> sent.name
            "Username" -> sent.username
            "Password" -> sent.password
            else -> sent.url
        }
        assertEquals(text(max), value)
        assertFormClosed()
    }

    @Test
    fun `a name has at most 100 characters`() = assertLimit("Name", 100) { "n".repeat(it) }

    @Test
    fun `a URL has at most 2048 characters`() =
        assertLimit("Address book URL", 2048) { FAMILY_URL.padEnd(it, 'u') }

    @Test
    fun `a user name has at most 200 characters`() = assertLimit("Username", 200) { "u".repeat(it) }

    @Test
    fun `a password has at most 500 characters`() = assertLimit("Password", 500) { "p".repeat(it) }

    @Test
    fun `the password is hidden while typing`() {
        show(FakeContactSyncServer())
        choose("Family", "Edit")

        type(passwordField, NEW_PASSWORD)

        passwordField.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        assertFalse("shown as typed", NEW_PASSWORD in passwordField.typed())
        assertEquals(NEW_PASSWORD.length, passwordField.typed().length)
    }

    // --- Editing and the stored password ---------------------------------------------------------

    @Test
    fun `TC4 the edit form is filled in, says the password is kept, and keeps it`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")

        assertShown("Edit address book")
        assertEquals("Family", nameField.typed())
        assertEquals(FAMILY_URL, urlField.typed())
        assertEquals("drew", usernameField.typed())
        assertEquals("", passwordField.typed())
        switch(AUTO_SYNC).assertIsOn()
        switch(CLEAR).assertIsOff()
        assertShown(KEEP)
        composeTestRule.assertAccessibleSemantics()

        type(nameField, "Relatives")
        tap(save)

        val sent = server.updates.single().input
        assertNull("a password that was not typed is sent", sent.password)
        assertNotEquals(true, sent.clearPassword)
        assertEquals(family().copy(name = "Relatives"), server.book(1))
        assertEquals(STORED_PASSWORD, server.passwords[1])
        assertFormClosed()
        assertShown("Relatives")
        assertShown("Password set")
    }

    @Test
    fun `the form of an unprotected address book has nothing to keep or to clear`() {
        show(FakeContactSyncServer(listOf(work())))
        choose("Work", "Edit")

        assertEquals("", usernameField.typed())
        switch(AUTO_SYNC).assertIsOff()
        assertNotShown(KEEP)
        assertNotShown(CLEAR)
    }

    @Test
    fun `TC5 after Clear password the row no longer says that it is set`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")

        tap(switch(CLEAR))
        switch(CLEAR).assertIsOn()
        tap(save)

        assertEquals(true, server.updates.single().input.clearPassword)
        assertNull(server.passwords[1])
        assertFormClosed()
        assertShown("Family")
        assertNotShown("Password set")
    }

    @Test
    fun `turning Clear password on empties and disables the password field`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")

        type(passwordField, NEW_PASSWORD)
        tap(switch(CLEAR))
        switch(CLEAR).assertIsOn()
        val disabledPassword = composeTestRule.onNode(
            hasText("Password") and SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText)
        )
        disabledPassword.assertIsNotEnabled()
        assertEquals(
            "the typed password was kept",
            "",
            disabledPassword.typed()
        )

        tap(switch(CLEAR))
        switch(CLEAR).assertIsOff()
        passwordField.assertIsEnabled()
        tap(switch(CLEAR))
        tap(save)

        val sent = server.updates.single().input
        assertEquals(true, sent.clearPassword)
        assertNull("both sent", sent.password)
        assertNull(server.passwords[1])
    }

    @Test
    fun `Clear password turned on and off again keeps the password`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")
        tap(switch(CLEAR))
        tap(switch(CLEAR))
        tap(save)

        assertNotEquals(true, server.updates.single().input.clearPassword)
        assertEquals(STORED_PASSWORD, server.passwords[1])
    }

    @Test
    fun `a password typed and removed again is not sent`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")
        type(passwordField, NEW_PASSWORD)
        passwordField.reveal().performTextClearance()
        tap(save)

        assertNull(server.updates.single().input.password)
        assertEquals(STORED_PASSWORD, server.passwords[1])
    }

    private fun cancel() = tap(button("Cancel"))

    private fun pressBack() {
        composeTestRule.runOnUiThread {
            (ShadowDialog.getLatestDialog() as ComponentDialog)
                .onBackPressedDispatcher.onBackPressed()
        }
        composeTestRule.waitForIdle()
    }

    private fun assertDiscards(close: () -> Unit) {
        val server = FakeContactSyncServer(listOf(family(), work()))
        show(server)
        choose("Family", "Edit")
        type(nameField, "Relatives")
        type(passwordField, NEW_PASSWORD)
        tap(switch(CLEAR))

        close()
        assertFormClosed()

        // Nothing of it is left, for this address book or for another one.
        choose("Family", "Edit")
        assertEquals("Family", nameField.typed())
        assertEquals("", passwordField.typed())
        switch(CLEAR).assertIsOff()
        close()
        choose("Work", "Edit")
        assertEquals("Work", nameField.typed())
        assertEquals("", passwordField.typed())
        close()
        openAdd()
        assertEquals("", nameField.typed())
        assertEquals("", passwordField.typed())
        assertEquals(0, server.creates.size + server.updates.size)
    }

    @Test
    fun `clearing the user name also clears the stored password`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")

        type(usernameField, " ")
        tap(save)

        val sent = server.updates.single().input
        assertTrue(sent.username.isNullOrEmpty())
        assertEquals(true, sent.clearPassword)
        assertNull(sent.password)
        assertNull(server.passwords[1])
        assertFormClosed()
        assertShown("Family")
        assertNotShown("Password set")
    }

    @Test
    fun `Cancel saves nothing and forgets what was typed`() = assertDiscards { cancel() }

    @Test
    fun `Back saves nothing and forgets what was typed`() = assertDiscards { pressBack() }

    @Test
    fun `the password field is empty again after a save`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")
        type(passwordField, NEW_PASSWORD)
        tap(save)
        assertEquals(NEW_PASSWORD, server.passwords[1])

        choose("Family", "Edit")

        assertEquals("", passwordField.typed())
    }

    // --- An insecure address ---------------------------------------------------------------------

    @Test
    fun `TC10 an http address shows the warning and can still be saved`() {
        val server = FakeContactSyncServer(books = emptyList())
        show(server)
        openAdd()
        type(nameField, "Friends")
        type(usernameField, "drew")
        type(passwordField, NEW_PASSWORD)
        assertNotShown(INSECURE)

        type(urlField, "https://dav.example.com/?next=http://example.com")
        assertNotShown(INSECURE)
        listOf("HTTP://dav.example.com/", "  http://dav.example.com/").forEach {
            type(urlField, it)
            assertShown(INSECURE)
        }
        composeTestRule.assertAccessibleSemantics()
        tap(save)

        assertEquals("http://dav.example.com/", server.creates.single().url)
        assertFormClosed()
    }

    @Test
    fun `TC10 an http address without a user name or password does not warn`() {
        show(FakeContactSyncServer(books = emptyList()))
        openAdd()
        type(nameField, "Friends")

        type(urlField, "http://dav.example.com/")
        assertNotShown(INSECURE)

        type(usernameField, "drew")
        assertShown(INSECURE)
    }

    @Test
    fun `a stored password on an http address shows the warning when the form opens`() {
        show(FakeContactSyncServer(listOf(family().copy(url = "http://dav.example.com/"))))

        choose("Family", "Edit")

        assertShown(INSECURE)
    }

    // --- Saving fails ----------------------------------------------------------------------------

    @Test
    fun `a refused address shows the reason in the form and keeps what was typed`() {
        val server = FakeContactSyncServer(books = emptyList())
        show(server)
        openAdd()
        type(nameField, "Friends")
        type(urlField, "ftp://dav.example.com/")
        type(usernameField, "drew")
        type(passwordField, NEW_PASSWORD)
        tap(switch(AUTO_SYNC))
        tap(save)

        assertShown("must be an http or https URL")
        assertNotShown(RAW_SERVER_TEXT)
        assertEquals("Friends", nameField.typed())
        assertEquals("ftp://dav.example.com/", urlField.typed())
        assertEquals("drew", usernameField.typed())
        assertEquals(NEW_PASSWORD.length, passwordField.typed().length)
        switch(AUTO_SYNC).assertIsOff()
        composeTestRule.assertAccessibleSemantics()

        type(urlField, FAMILY_URL)
        tap(save)

        // A password lost on the way would be saved as none.
        assertEquals(NEW_PASSWORD, server.creates.last().password)
        assertFormClosed()
    }

    @Test
    fun `without a connection the form stays, says so, and works later`() {
        val server = FakeContactSyncServer().apply { updateError = noConnection() }
        show(server)
        choose("Family", "Edit")
        type(nameField, "Relatives")
        tap(save)

        assertShown(OFFLINE)
        assertEquals("Relatives", nameField.typed())

        server.updateError = null
        tap(save)
        assertFormClosed()
        assertShown("Relatives")
        assertNotShown(OFFLINE)
    }

    @Test
    fun `moving a protected address book to another server asks for the password`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")
        type(urlField, "https://other.example.com/dav/")
        tap(save)

        assertShown("re-enter the password when changing the server")

        type(passwordField, NEW_PASSWORD)
        tap(save)
        assertFormClosed()
        assertEquals(NEW_PASSWORD, server.passwords[1])
    }

    @Test
    fun `Save is disabled while saving`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeContactSyncServer().apply { saveGate = gate }
        show(server)
        choose("Family", "Edit")
        type(nameField, "Relatives")
        tap(save)

        // The button may show a spinner instead of its text.
        composeTestRule.onAllNodes(hasClickAction() and hasText("Save")).fetchSemanticsNodes()
            .forEach {
                assertTrue(it.config.getOrNull(SemanticsProperties.Disabled) != null)
            }
        assertEquals("Relatives", nameField.typed())

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        assertFormClosed()
        assertEquals(1, server.updates.size)
    }

    @Test
    fun `Cancel and Back are ignored while saving, so a late refusal is shown`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeContactSyncServer().apply {
            saveGate = gate
            updateError = serverError()
        }
        show(server)
        choose("Family", "Edit")
        type(nameField, "Relatives")
        tap(save)

        button("Cancel").assertIsNotEnabled()
        pressBack()
        assertShown("Edit address book")
        assertEquals("Relatives", nameField.typed())

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        assertShown("Server error (500)")
        assertNotShown(RAW_SERVER_TEXT)
        assertEquals("Relatives", nameField.typed())
    }

    @Test
    fun `an unanswered save can be closed while the list is still being read`() {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Edit")
        type(nameField, "Relatives")
        server.lostAnswer = timeout()
        server.listGate = CompletableDeferred()
        tap(save)

        assertShown("Request timed out")
        cancel()
        assertFormClosed()
    }

    // --- Syncing ---------------------------------------------------------------------------------

    @Test
    fun `TC6 Sync now shows the four counts and the new time`() {
        val server = FakeContactSyncServer()
        show(server)
        assertShown("Never synced")

        choose("Family", "Sync now")

        assertEquals(listOf(1), server.syncs)
        assertShown("Sync complete: 3 created, 2 updated, 1 archived, 4 unchanged.")
        assertNotShown("Never synced")
        assertShown("Last synced")
    }

    @Test
    fun `a sync that changed nothing shows four zeros`() {
        val server = FakeContactSyncServer().apply { counts = ContactSyncResult() }
        show(server)

        choose("Family", "Sync now")

        assertShown("Sync complete: 0 created, 0 updated, 0 archived, 0 unchanged.")
    }

    @Test
    fun `TC7 a failed sync shows the reason and can be repeated`() {
        val server = FakeContactSyncServer().apply { syncError = loginRefused() }
        show(server)

        choose("Family", "Sync now")
        assertShown("authentication failed - check username and password")
        assertNotShown(RAW_SERVER_TEXT)
        assertNotShown("Sync complete")

        server.syncError = null
        choose("Family", "Sync now")
        assertShown("Sync complete")
        assertNotShown("authentication failed")
    }

    @Test
    fun `TC8 Sync now is disabled in the row that is syncing, not in the other`() {
        val gate = CompletableDeferred<Unit>()
        val server = FakeContactSyncServer(listOf(family(), work())).apply { syncGates[1] = gate }
        show(server)
        choose("Family", "Sync now")

        choose("Work", "Sync now")
        assertEquals(listOf(1, 2), server.syncs)

        openMenu("Family")
        button("Sync now").assertIsNotEnabled().performClick()
        composeTestRule.waitForIdle()
        assertEquals(listOf(1, 2), server.syncs)

        gate.complete(Unit)
        composeTestRule.waitForIdle()
        button("Sync now").assertIsEnabled()
    }

    // --- Deleting --------------------------------------------------------------------------------

    @Test
    fun `TC9 Delete asks first, naming the address book, and then removes it`() {
        val server = FakeContactSyncServer(listOf(family(), work()))
        show(server)

        choose("Family", "Delete")

        assertShown("Delete address book?")
        assertShown("\u201CFamily\u201D? Contacts that were already imported will be kept.")
        assertEquals("deleted without asking", emptyList<Int>(), server.deletes)
        composeTestRule.assertAccessibleSemantics()
        tap(button("Delete"))

        assertEquals(listOf(1), server.deletes)
        assertNotShown("Delete address book?")
        assertNotShown("Family")
        assertShown("Work")
    }

    private fun assertDeletesNothing(close: () -> Unit) {
        val server = FakeContactSyncServer()
        show(server)
        choose("Family", "Delete")

        close()

        assertNotShown("Delete address book?")
        assertShown("Family")
        assertEquals(emptyList<Int>(), server.deletes)
    }

    @Test
    fun `TC9 Cancel deletes nothing`() = assertDeletesNothing { cancel() }

    @Test
    fun `TC9 Back deletes nothing`() = assertDeletesNothing { pressBack() }

    @Test
    fun `deleting an address book already deleted elsewhere removes it`() {
        val server = FakeContactSyncServer(listOf(family(), work()))
        show(server)
        server.deleteElsewhere(1)

        choose("Family", "Delete")
        tap(button("Delete"))

        assertNotShown("Family")
        assertShown("Work")
        assertNotShown(OFFLINE)
    }

    @Test
    fun `a failed delete shows the error and keeps the address book`() {
        val server = FakeContactSyncServer().apply { deleteError = noConnection() }
        show(server)

        choose("Family", "Delete")
        tap(button("Delete"))

        assertShown(OFFLINE)
        assertShown("Family")
    }

    // --- Secrets ---------------------------------------------------------------------------------

    @Test
    fun `a typed password is not restored after the app was in the background`() {
        val viewModel = FakeContactSyncServer().viewModel()
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent {
            MycorrhizalTheme { CalendarSyncScreen(onBack = {}, viewModel = viewModel) }
        }
        choose("Family", "Edit")
        type(passwordField, NEW_PASSWORD)

        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.waitForIdle()

        // The form may be open or closed now.
        if (composeTestRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()) {
            choose("Family", "Edit")
        }
        assertEquals("", passwordField.typed())
    }

    @Test
    fun `a typed password is not in the saved instance state`() {
        show(FakeContactSyncServer())
        choose("Family", "Edit")
        type(passwordField, NEW_PASSWORD)

        val saved = Bundle()
        composeTestRule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation()
                .callActivityOnSaveInstanceState(composeTestRule.activity, saved)
        }

        val parcel = Parcel.obtain()
        val bytes = try {
            parcel.writeBundle(saved)
            parcel.marshall()
        } finally {
            parcel.recycle()
        }
        listOf(Charsets.UTF_8, Charsets.UTF_16LE).forEach { charset ->
            val secret = String(NEW_PASSWORD.toByteArray(charset), Charsets.ISO_8859_1)
            assertFalse("saved", secret in String(bytes, Charsets.ISO_8859_1))
        }
    }

    @Test
    fun `a password is never logged`() {
        ShadowLog.clear()
        val server = FakeContactSyncServer().apply { updateError = noConnection() }
        show(server)
        choose("Family", "Edit")
        type(passwordField, NEW_PASSWORD)
        tap(save)
        server.updateError = null
        tap(save)
        assertEquals(NEW_PASSWORD, server.passwords[1])
        choose("Family", "Sync now")

        val leaks = ShadowLog.getLogs()
            .filter { NEW_PASSWORD in "${it.msg} ${it.throwable?.stackTraceToString()}" }
        assertEquals(emptyList<String>(), leaks.map { "${it.tag}: ${it.msg}" })
    }

    private companion object {
        const val ADD = "Add address book"
        const val AUTO_SYNC = "Include in future automatic syncs"
        const val CLEAR = "Clear password"
        const val KEEP = "Leave empty to keep the stored password"
        const val INSECURE = "This address book uses an unencrypted http:// URL"
        const val OFFLINE = "Couldn't reach the server"
        const val PASSWORD_LOST = "The password you typed was not kept"
    }

    // --- Lost answers, unknown lists and results --------------------------------------------------

    @Test
    fun `address books that failed to load stay unknown after the error is gone`() {
        val vm = show(FakeContactSyncServer().apply { listError = noConnection() })
        composeTestRule.runOnIdle { vm.onErrorShown() }
        composeTestRule.waitForIdle()

        assertNotShown("No address books connected yet.")
    }

    @Test
    fun `Edit, Sync now and Delete are disabled while the row is being deleted`() {
        val server = FakeContactSyncServer(listOf(family(), work()))
        server.deleteGate = CompletableDeferred()
        show(server)
        choose("Family", "Delete")
        tap(button("Delete"))

        openMenu("Family")

        listOf("Edit", "Sync now", "Delete").forEach { button(it).assertIsNotEnabled() }
    }

    @Test
    fun `a sync that timed out is not reported as a plain failure`() {
        show(FakeContactSyncServer().apply { syncError = FakeContactSyncServer.timeout() })

        choose("Family", "Sync now")

        assertShown("Family: the server did not confirm this sync. It may still be running")
    }

    @Test
    fun `sync counts name the address book they belong to`() {
        show(FakeContactSyncServer(listOf(family(), work())))

        choose("Work", "Sync now")

        assertShown("Work: ")
    }

    @Test
    fun `what was typed survives a recreated screen, and a lost password is pointed out`() {
        val viewModel = FakeContactSyncServer().viewModel()
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent {
            MycorrhizalTheme { CalendarSyncScreen(onBack = {}, viewModel = viewModel) }
        }
        choose("Family", "Edit")
        type(nameField, "Relatives")
        type(urlField, "https://dav.example.com/relatives/")
        type(usernameField, "sam")
        type(passwordField, NEW_PASSWORD)
        tap(switch(AUTO_SYNC))
        assertNotShown(PASSWORD_LOST)

        restoration.emulateSavedInstanceStateRestore()
        composeTestRule.waitForIdle()

        assertEquals("Relatives", nameField.typed())
        assertEquals("https://dav.example.com/relatives/", urlField.typed())
        assertEquals("sam", usernameField.typed())
        switch(AUTO_SYNC).assertIsOff()
        assertEquals("", passwordField.typed())
        assertShown(PASSWORD_LOST)

        type(passwordField, NEW_PASSWORD)
        assertNotShown(PASSWORD_LOST)
    }

    @Test
    fun `the password field works again after a lost Clear password answer`() {
        val server = FakeContactSyncServer().apply { lostAnswer = noConnection() }
        show(server)
        choose("Family", "Edit")
        tap(switch(CLEAR))

        tap(save)

        passwordField.assertIsEnabled()
        type(passwordField, NEW_PASSWORD)
        server.lostAnswer = null
        tap(save)
        assertEquals(NEW_PASSWORD, server.passwords[1])
    }

    @Test
    fun `a long name leaves the labels visible`() {
        show(
            FakeContactSyncServer(
                listOf(family().copy(name = "Family and friends from the old neighbourhood"))
            )
        )

        composeTestRule.onNodeWithText("Password set").assertIsDisplayed()
    }

    @Test
    fun `sync counts are announced`() {
        show(FakeContactSyncServer())

        choose("Family", "Sync now")

        composeTestRule.onNode(hasText("Family: ", substring = true))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion))
    }

    // --- Process death: the saved state comes back, the view model does not -----------------------

    @Test
    fun `a form opened after process death starts from the list, not from the old form`() {
        val server = FakeContactSyncServer(listOf(family(), work()))
        // Not snapshot state: the old form must still be composed when its state is saved.
        var current = server.viewModel()
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent {
            MycorrhizalTheme { CalendarSyncScreen(onBack = {}, viewModel = current) }
        }

        fun endProcess() {
            current = server.viewModel()
            restoration.emulateSavedInstanceStateRestore()
            composeTestRule.waitForIdle()
        }

        fun typeAndClear() {
            choose("Family", "Edit")
            type(nameField, "Relatives")
            type(passwordField, NEW_PASSWORD)
            tap(switch(CLEAR))
            endProcess()
        }

        typeAndClear()
        choose("Work", "Edit")
        assertEquals("Work", nameField.typed())
        assertEquals(FakeContactSyncServer.WORK_URL, urlField.typed())
        assertNotShown(PASSWORD_LOST)
        tap(save)
        assertEquals(
            ContactSubscriptionInput(
                name = "Work",
                url = FakeContactSyncServer.WORK_URL,
                username = "",
                syncEnabled = false
            ),
            server.updates.single().input
        )
        assertEquals(2, server.updates.single().id)

        typeAndClear()
        choose("Family", "Edit")
        assertEquals("Family", nameField.typed())
        switch(CLEAR).assertIsOff()
        assertNotShown(PASSWORD_LOST)
        cancel()

        typeAndClear()
        openAdd()
        listOf(nameField, urlField, usernameField, passwordField).forEach {
            assertEquals("", it.typed())
        }
        assertNotShown(PASSWORD_LOST)
    }

    @Test
    fun `a new password is not cleared after two lost answers`() {
        val server = FakeContactSyncServer().apply { lostAnswer = noConnection() }
        show(server)
        choose("Family", "Edit")
        tap(switch(CLEAR))
        tap(save)
        type(passwordField, NEW_PASSWORD)
        tap(save)
        assertEquals(NEW_PASSWORD, server.passwords[1])

        server.lostAnswer = null
        tap(save)

        assertEquals(NEW_PASSWORD, server.passwords[1])
    }
}
