package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.domain.repository.CalendarSubscriptionRepository
import com.mycorrhizal.crm.domain.repository.ContactSubscriptionRepository
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.model.network.CalendarSyncResult
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import java.util.Locale
import java.util.TimeZone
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CalendarSyncScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `shows a calendar row with sync edit and delete actions`() {
        val calendar = CalendarSubscription(
            id = 1,
            name = "Personal",
            url = "https://example.com/a.ics"
        )
        var synced = false
        var edited = false
        var deleted = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSubscriptionRow(
                    calendar = calendar,
                    syncing = false,
                    onSync = { synced = true },
                    onEdit = { edited = true },
                    onDelete = { deleted = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Personal").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("More actions for Personal").performClick()
        composeTestRule.onNodeWithText("Sync now").performClick()
        composeTestRule.onNodeWithContentDescription("More actions for Personal").performClick()
        composeTestRule.onNodeWithText("Edit").performClick()
        composeTestRule.onNodeWithContentDescription("More actions for Personal").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()
        assertTrue(synced && edited && deleted)
    }

    @Test
    fun `a disabled calendar shows the disabled label`() {
        val calendar = CalendarSubscription(
            id = 1,
            name = "Personal",
            url = "https://example.com/a.ics",
            syncEnabled = false
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSubscriptionRow(
                    calendar = calendar,
                    syncing = false,
                    onSync = {},
                    onEdit = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Disabled").assertIsDisplayed()
    }

    @Test
    fun `a standing failure shows the failing-since line with the consecutive count`() {
        val calendar = CalendarSubscription(
            id = 1,
            name = "Personal",
            url = "https://example.com/a.ics",
            lastSyncStatus = "error",
            consecutiveFailures = 3,
            incidentFirstFailureAt = "2026-01-01T00:00:00Z"
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSubscriptionRow(
                    calendar = calendar,
                    syncing = false,
                    onSync = {},
                    onEdit = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Sync failed (3 times)").assertIsDisplayed()
        composeTestRule.onNodeWithText("consecutive failures", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText("last success: never", substring = true).assertIsDisplayed()
    }

    @Test
    fun `a healthy sync shows the last run tallies`() {
        val calendar = CalendarSubscription(
            id = 1,
            name = "Personal",
            url = "https://example.com/a.ics",
            lastSyncStatus = "success",
            lastRunStats = mapOf("created" to 2, "updated" to 1, "skipped" to 0)
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSubscriptionRow(
                    calendar = calendar,
                    syncing = false,
                    onSync = {},
                    onEdit = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText(
            "Last sync: 2 created, 1 updated, 0 skipped"
        ).assertIsDisplayed()
    }

    @Test
    fun `a terminal failure shows the dedicated notice instead of the failing-since line`() {
        val calendar = CalendarSubscription(
            id = 1,
            name = "Personal",
            url = "https://example.com/a.ics",
            consecutiveFailures = 5,
            terminalFailureAt = "2026-01-01T00:00:00Z",
            terminalReason = "auth-expiry"
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSubscriptionRow(
                    calendar = calendar,
                    syncing = false,
                    onSync = {},
                    onEdit = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Sync stopped").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "credentials have expired",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "consecutive failures",
            substring = true
        ).assertDoesNotExist()
    }

    private fun assertTerminalNotice(
        reason: String,
        params: Map<String, String>,
        expected: String
    ) {
        val calendar = CalendarSubscription(
            id = 1,
            name = "Personal",
            url = "https://example.com/a.ics",
            terminalFailureAt = "2026-01-01T00:00:00Z",
            terminalReason = reason,
            terminalReasonParams = params
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSubscriptionRow(
                    calendar = calendar,
                    syncing = false,
                    onSync = {},
                    onEdit = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText(expected, substring = true).assertIsDisplayed()
    }

    @Test
    fun `a revoked-access terminal failure explains the revocation`() {
        assertTerminalNotice(
            "authz-revoked",
            emptyMap(),
            "Access was revoked"
        )
    }

    @Test
    fun `a deleted-remote terminal failure explains the missing resource`() {
        assertTerminalNotice(
            "remote-resource-deleted",
            emptyMap(),
            "no longer exists"
        )
    }

    @Test
    fun `a redirected terminal failure names the new address`() {
        assertTerminalNotice(
            "redirected",
            mapOf("url" to "https://example.com/new/"),
            "moved this address book or calendar to https://example.com/new/"
        )
    }

    @Test
    fun `a redirected terminal failure without a url falls back to generic wording`() {
        assertTerminalNotice(
            "redirected",
            emptyMap(),
            "redirected this address book or calendar elsewhere"
        )
    }

    @Test
    fun `an unknown terminal reason shows the generic notice`() {
        assertTerminalNotice(
            "something-new",
            emptyMap(),
            "Syncing has stopped after repeated failures"
        )
    }

    @Test
    fun `a contact subscription row shows its last run and pending conflicts`() {
        val subscription = ContactSubscription(
            id = 1,
            name = "Address Book",
            url = "https://example.com/carddav/",
            lastSyncStatus = "success",
            lastRunStats = mapOf("created" to 1, "updated" to 0, "archived" to 0, "skipped" to 0),
            pendingConflicts = 2
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(contactSubscriptions = listOf(subscription)),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Address Book").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Last sync: 1 created, 0 updated, 0 archived, 0 skipped"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("2 unreviewed conflicts").assertIsDisplayed()
    }

    @Test
    fun `the editor dialog confirms with trimmed input`() {
        val editor = CalendarEditorState()
        var confirmedName = ""
        var confirmedUrl = ""
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarEditorDialog(
                    editor = editor,
                    onConfirm = { input ->
                        confirmedName = input.name
                        confirmedUrl = input.url
                    },
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Name").performTextInput("Personal")
        composeTestRule.onNodeWithText(
            "Calendar URL"
        ).performTextInput(" https://example.com/a.ics ")
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals("Personal", confirmedName)
        assertEquals("https://example.com/a.ics", confirmedUrl)
    }

    @Test
    fun `an insecure url with credentials shows a warning`() {
        val editor = CalendarEditorState()
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarEditorDialog(
                    editor = editor,
                    onConfirm = {},
                    onDismiss = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Calendar URL").performTextInput("http://example.com/a.ics")
        composeTestRule.onNodeWithText("Username").performTextInput("alice")

        composeTestRule.onNodeWithText("not encrypted", substring = true).assertIsDisplayed()
    }

    // --- CalendarSyncContent: the full screen body, split from CalendarSyncScreen
    // (mirroring TwoFactorScreen/TwoFactorContent) so every loading/empty/error/
    // dialog branch is directly testable with a plain CalendarSyncUiState.

    @Test
    fun `loading with no data yet shows only a spinner`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(isLoading = true),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("No calendars yet").assertDoesNotExist()
    }

    @Test
    fun `no calendars and no contact subscriptions shows the empty state`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("No calendars yet").assertIsDisplayed()
    }

    @Test
    fun `an action error is shown as a banner`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(
                        calendars = listOf(CalendarSubscription(id = 1, name = "Personal")),
                        error = ApiError.Server(500, "hidden")
                    ),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Server error (500)").assertIsDisplayed()
    }

    @Test
    fun `a sync result is shown as a success banner`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(
                        calendars = listOf(CalendarSubscription(id = 1, name = "Personal")),
                        lastSyncResult = CalendarSyncResult(created = 2, updated = 1, skipped = 0),
                        lastSyncName = "Personal"
                    ),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText(
            "Personal: Synced: 2 created, 1 updated, 0 skipped"
        ).assertIsDisplayed()
    }

    @Test
    fun `contact subscriptions render below a divider even with no calendars`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(
                        contactSubscriptions = listOf(
                            ContactSubscription(id = 1, name = "Address Book")
                        )
                    ),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("No calendars yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Contact sync").assertIsDisplayed()
        composeTestRule.onNodeWithText("Address Book").assertIsDisplayed()
    }

    @Test
    fun `the back button invokes onBack`() {
        var backed = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(
                        calendars = listOf(CalendarSubscription(id = 1, name = "Personal"))
                    ),
                    onBack = { backed = true },
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertTrue(backed)
    }

    @Test
    fun `the sync-now button on a row invokes onSync with that calendar`() {
        var synced: CalendarSubscription? = null
        val calendar = CalendarSubscription(id = 1, name = "Personal")
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(calendars = listOf(calendar)),
                    onBack = {},
                    onSync = { synced = it },
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("More actions for Personal").performClick()
        composeTestRule.onNodeWithText("Sync now").performClick()
        assertEquals(calendar, synced)
    }

    /** The content wired to a form state the way the view model keeps it. */
    private fun setContentWithEditor(
        calendars: List<CalendarSubscription>,
        onSave: (CalendarSubscriptionInput, Int?) -> Unit
    ) {
        composeTestRule.setContent {
            var editor by remember { mutableStateOf<CalendarEditorState?>(null) }
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(calendars = calendars, calendarEditor = editor),
                    onBack = {},
                    onSync = {},
                    onDelete = {},
                    onOpenCalendarEditor = { editor = CalendarEditorState(subscription = it) },
                    onSaveCalendar = { onSave(it, editor?.subscription?.id) }
                )
            }
        }
    }

    @Test
    fun `the fab opens the add dialog and confirming saves a new calendar`() {
        var savedName: String? = null
        var savedEditingId: Int? = -1
        setContentWithEditor(listOf(CalendarSubscription(id = 1, name = "Personal"))) { input, id ->
            savedName = input.name
            savedEditingId = id
        }

        composeTestRule.onNodeWithContentDescription("Add calendar").performClick()
        composeTestRule.onNodeWithText("Name").performTextInput("New Calendar")
        composeTestRule.onNodeWithText(
            "Calendar URL"
        ).performTextInput("https://example.com/new.ics")
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals("New Calendar", savedName)
        assertNull(savedEditingId)
    }

    @Test
    fun `the edit button on a row opens a pre-filled dialog and confirming saves that calendar`() {
        var savedEditingId: Int? = null
        val calendar = CalendarSubscription(
            id = 7,
            name = "Personal",
            url = "https://example.com/a.ics"
        )
        setContentWithEditor(listOf(calendar)) { _, id -> savedEditingId = id }

        composeTestRule.onNodeWithContentDescription("More actions for Personal").performClick()
        composeTestRule.onNodeWithText("Edit").performClick()
        composeTestRule.onNodeWithText("Edit calendar").assertIsDisplayed()
        composeTestRule.onNodeWithText("Save").performClick()

        assertEquals(7, savedEditingId)
    }

    private fun setDialog(editor: CalendarEditorState, onDismiss: () -> Unit = {}) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarEditorDialog(editor = editor, onConfirm = {}, onDismiss = onDismiss)
            }
        }
    }

    @Test
    fun `an unanswered save cannot be cancelled or saved again`() {
        val editor = CalendarEditorState(isSaving = true)
        editor.draft.name = "Club"
        editor.draft.url = "https://example.com/club.ics"
        setDialog(editor)

        composeTestRule.onNodeWithText("Cancel").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun `a failed save shows its error and can be cancelled`() {
        var dismissed = false
        setDialog(
            CalendarEditorState(error = ApiError.Server(500, "boom"))
        ) { dismissed = true }

        composeTestRule.onNodeWithText("Server error (500)").assertExists()
        composeTestRule.onNodeWithText("Cancel").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun `a password lost with the screen is mentioned`() {
        val editor = CalendarEditorState(
            subscription = CalendarSubscription(id = 1, name = "Personal", hasPassword = true)
        )
        editor.draft.passwordTyped = true
        setDialog(editor)

        composeTestRule.onNodeWithText("The password you typed was not kept. Type it again.")
            .assertExists()
    }

    private fun confirmed(
        editor: CalendarEditorState,
        type: () -> Unit
    ): CalendarSubscriptionInput {
        var sent: CalendarSubscriptionInput? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarEditorDialog(editor = editor, onConfirm = { sent = it }, onDismiss = {})
            }
        }
        type()
        composeTestRule.onNodeWithText("Save").performClick()
        return checkNotNull(sent)
    }

    @Test
    fun `a typed password is sent as typed`() {
        val editor = CalendarEditorState(
            subscription = CalendarSubscription(
                id = 1,
                name = "Personal",
                url = "https://example.com/a.ics",
                username = "drew",
                hasPassword = true
            )
        )

        val sent = confirmed(editor) {
            composeTestRule.onNodeWithText("Password").performTextInput(" fake pass ")
        }

        assertEquals(" fake pass ", sent.password)
        assertEquals(false, sent.clearPassword)
        assertTrue(editor.draft.passwordTyped)
    }

    @Test
    fun `removing the user name of a protected calendar clears its password`() {
        val editor = CalendarEditorState(
            subscription = CalendarSubscription(
                id = 1,
                name = "Personal",
                url = "https://example.com/a.ics",
                username = "drew",
                hasPassword = true
            )
        )
        editor.draft.username = ""

        assertEquals(true, confirmed(editor) {}.clearPassword)
    }

    @Test
    fun `an unconfirmed calendar sync names the calendar`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(unconfirmedCalendarSyncName = "Personal"),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Personal: the server did not confirm", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun `a failed calendar read is not shown as no calendars`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(calendarListFailed = true),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithText("No calendars yet").assertDoesNotExist()
    }

    @Test
    fun `a calendar being deleted has its actions off`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(
                        calendars = listOf(CalendarSubscription(id = 1, name = "Personal")),
                        deletingIds = setOf(1)
                    ),
                    onBack = {},
                    onSync = {},
                    onDelete = {}
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("More actions for Personal").performClick()
        listOf("Sync now", "Edit", "Delete").forEach {
            composeTestRule.onNodeWithText(it).assertIsNotEnabled()
        }
    }

    @Test
    fun `the delete button on a row confirms before invoking onDelete`() {
        var deleted: CalendarSubscription? = null
        val calendar = CalendarSubscription(id = 1, name = "Personal")
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(
                    state = CalendarSyncUiState(calendars = listOf(calendar)),
                    onBack = {},
                    onSync = {},
                    onDelete = { deleted = it }
                )
            }
        }

        composeTestRule.onNodeWithContentDescription("More actions for Personal").performClick()
        composeTestRule.onNodeWithText("Delete").performClick()
        // Confirmation dialog: not deleted yet.
        assertEquals(null, deleted)
        composeTestRule.onNodeWithText("Delete calendar?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Delete").performClick()

        assertEquals(calendar, deleted)
    }

    // --- Top-level CalendarSyncScreen: mounts the real screen so the
    // `onRefresh = viewModel::load` wiring inside CalendarSyncContent executes
    // against a real ViewModel (mocked repositories, no Hilt).

    @Test
    fun `the top-level screen renders calendars with the real view model`() {
        val calendarRepository = mockk<CalendarSubscriptionRepository>()
        val contactSubscriptionRepository = mockk<ContactSubscriptionRepository>()
        coEvery { calendarRepository.list() } returns Result.success(
            listOf(
                CalendarSubscription(id = 1, name = "Personal", url = "https://example.com/a.ics")
            )
        )
        coEvery { contactSubscriptionRepository.list() } returns Result.success(emptyList())
        val viewModel = CalendarSyncViewModel(calendarRepository, contactSubscriptionRepository)

        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncScreen(onBack = {}, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Personal").assertIsDisplayed()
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

    private fun assertSyncTimes(is24Hour: Boolean, expected: String) {
        val instant = "2026-08-14T19:05:09Z"
        showTimes(is24Hour) {
            CalendarSubscriptionRow(
                calendar = CalendarSubscription(
                    id = 1,
                    name = "Personal",
                    url = "https://example.com/a.ics",
                    lastSyncedAt = instant,
                    lastSyncStatus = "error",
                    lastSuccessAt = instant,
                    consecutiveFailures = 3,
                    incidentFirstFailureAt = instant
                ),
                syncing = false,
                onSync = {},
                onEdit = {},
                onDelete = {}
            )
        }

        composeTestRule.onNodeWithText("Last synced $expected")
            .assertExists()
        composeTestRule.onNodeWithText(
            "Failing since $expected — 3 consecutive failures · last success $expected"
        ).assertExists()
    }

    @Test
    fun `sync times are 24-hour when the account says so`() =
        assertSyncTimes(is24Hour = true, "2026-08-14 14:05")

    @Test
    fun `sync times are 12-hour when the account says so`() =
        assertSyncTimes(is24Hour = false, "2026-08-14 2:05 PM")

    // Issue #4600: the editor's auto-sync switch and its label are one node.
    @Test
    fun `auto sync is one labelled switch row`() {
        setDialog(CalendarEditorState())
        composeTestRule.onNode(isToggleable() and hasText("Sync automatically"))
            .performScrollTo()
            .assertIsOn()
            .performClick()
            .assertIsOff()
    }

    // Issue #4603: the section title is a heading.
    @Test
    fun `the contact sync title is a heading`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                CalendarSyncContent(state = CalendarSyncUiState(calendars = emptyList()))
            }
        }
        composeTestRule.onNode(hasText("Contact sync") and isHeading()).assertExists()
    }
}
