package com.mycorrhizal.crm.feature.contacts

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.Birthday
import com.mycorrhizal.crm.model.network.CadenceHealth
import com.mycorrhizal.crm.model.network.CadencePolicy
import com.mycorrhizal.crm.model.network.DashboardContactRelationship
import com.mycorrhizal.crm.model.network.DashboardRandomContact
import com.mycorrhizal.crm.model.network.DashboardReminder
import com.mycorrhizal.crm.model.network.DashboardResponse
import com.mycorrhizal.crm.model.network.DataDecayHealth
import com.mycorrhizal.crm.model.network.DataDecayPolicy
import com.mycorrhizal.crm.model.network.OverdueCadence
import com.mycorrhizal.crm.model.network.OverdueDataDecayPolicy
import com.mycorrhizal.crm.model.network.ReachOutKind
import com.mycorrhizal.crm.model.network.ReachOutSuggestion
import com.mycorrhizal.crm.model.network.UpcomingOccasion
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalToday
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val TODAY: java.time.LocalDate = java.time.LocalDate.of(2026, 11, 13)

/**
 * Renders the dashboard's four widget sections from a real [DashboardUiState]
 * against real composables. The ViewModel state machine and the wire parse
 * are pinned elsewhere (DashboardViewModelTest, ApiClientTest) — this pins
 * that the *screen* renders every widget, shows the right empty states,
 * navigates on card taps, and wires complete/skip (including the skip
 * confirmation dialog) to the callbacks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DashboardScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val listTag = "dashboard-list"

    private fun populatedState() = DashboardUiState(
        // Issue #212: the favorites quick-access block, rendered first.
        favorites = listOf(
            DashboardRandomContact(id = 9, firstname = "Zebra", lastname = "Smith", nickname = "Z")
        ),
        birthdays = listOf(
            Birthday(name = "Alice Wonder", birthday = "1990-12-25", contactId = 1L)
        ),
        upcomingReminders = listOf(
            DashboardReminder(
                id = 7,
                message = "Call Dana",
                remindAt = "2026-08-15T09:00:00Z",
                recurrence = "weekly",
                byMail = true,
                contactId = 3,
                contactName = "Bobby Smith"
            )
        ),
        randomContacts = listOf(
            DashboardRandomContact(
                id = 4,
                firstname = "Rex",
                lastname = "Jones",
                nickname = "Rex",
                relationship = DashboardContactRelationship(
                    hasCadence = true,
                    daysUntilDue = 4,
                    daysSinceLastInteraction = 10
                )
            )
        ),
        overdueCadences = listOf(
            OverdueCadence(
                policy = CadencePolicy(id = "c1", entityId = "u3"),
                health = CadenceHealth(overdueBy = 3, nextDue = "2026-08-01T00:00:00Z"),
                contactId = 3L,
                contactName = "Carol Davis"
            )
        ),
        // Issue #177: pending event-driven reach-out suggestions.
        reachOutSuggestions = listOf(
            ReachOutSuggestion(
                id = "s1",
                kind = "organization",
                oldValue = "OldCo",
                newValue = "NewCo",
                contactId = 5L,
                contactName = "Dana Prince"
            )
        ),
        // Issue #352: contacts whose info is due for re-verification.
        dataDecayOverdue = listOf(
            OverdueDataDecayPolicy(
                policy = DataDecayPolicy(id = "d1", entityId = "u6"),
                health = DataDecayHealth(overdueBy = 40, nextDue = "2026-08-01T00:00:00Z"),
                contactId = 6L,
                contactName = "Eve Stale"
            )
        )
    )

    private fun setContent(
        state: DashboardUiState,
        dateFormat: String = DateFormat.EU,
        onOpenContact: (Int) -> Unit = {},
        onCompleteReminder: (id: Int, skip: Boolean) -> Unit = { _, _ -> },
        onDismissReachOutSuggestion: (id: String) -> Unit = {},
        onVerifyDataDecay: (id: String) -> Unit = {},
        onBackUpNow: () -> Unit = {},
        onDismissBackupReminder: () -> Unit = {},
        onCreateReminder: () -> Unit = {},
        onAddActivity: (Int) -> Unit = {},
        onOccasionsDaysChange: (Int) -> Unit = {},
        darkTheme: Boolean = false,
        fontScale: Float = 1f
    ) {
        composeTestRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalToday provides TODAY
            ) {
                MycorrhizalTheme(darkTheme = darkTheme) {
                    DashboardContent(
                        state = state,
                        dateFormat = dateFormat,
                        onOpenContact = onOpenContact,
                        onCompleteReminder = onCompleteReminder,
                        onDismissReachOutSuggestion = onDismissReachOutSuggestion,
                        onVerifyDataDecay = onVerifyDataDecay,
                        onBackUpNow = onBackUpNow,
                        onDismissBackupReminder = onDismissBackupReminder,
                        onCreateReminder = onCreateReminder,
                        onAddActivity = onAddActivity,
                        onOccasionsDaysChange = onOccasionsDaysChange
                    )
                }
            }
        }
    }

    /** Scrolls the lazy list until a node matching [text] is composed (off-screen items aren't). */
    private fun scrollTo(text: String) {
        composeTestRule.onNodeWithTag(listTag).performScrollToNode(hasText(text, substring = true))
    }

    /** Scrolls to a content-description node (for the icon-button actions). */
    private fun scrollToContentDescription(description: String) {
        composeTestRule.onNodeWithTag(
            listTag
        ).performScrollToNode(hasContentDescription(description))
    }

    @Test
    fun `a populated dashboard renders all widget sections`() {
        setContent(populatedState())

        // Favorites (issue #212): first section, the shared components-first
        // display name (issue #1762) — not the old nickname-only variant.
        composeTestRule.onNodeWithText("Favourites").assertIsDisplayed()
        composeTestRule.onNodeWithText("Zebra \"Z\" Smith").assertIsDisplayed()

        // Overdue cadences.
        scrollTo("Overdue relationships")
        composeTestRule.onNodeWithText("Carol Davis").assertIsDisplayed()
        composeTestRule.onNodeWithText("3 days overdue").assertIsDisplayed()

        // Data decay (issue #352).
        scrollTo("Info needs a check")
        composeTestRule.onNodeWithText("Eve Stale").assertIsDisplayed()
        composeTestRule.onNodeWithText("40 days overdue").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Confirm still current").assertIsDisplayed()

        // Reach-out suggestions (issue #177).
        scrollTo("Reasons to reach out")
        composeTestRule.onNodeWithText("Dana Prince").assertIsDisplayed()
        composeTestRule.onNodeWithText("OldCo → NewCo").assertIsDisplayed()
        composeTestRule.onNodeWithText("New employer").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Dismiss suggestion").assertIsDisplayed()

        // Birthdays: age rendered from the full date, in the eu date format.
        scrollTo("Alice Wonder")
        val age = TODAY.year - 1990
        composeTestRule.onNodeWithText("Alice Wonder").assertIsDisplayed()
        composeTestRule.onNodeWithText("25.12. ($age years old)").assertIsDisplayed()

        // Upcoming reminders: message, embedded contact name, recurrence + by-mail chips.
        scrollTo("Call Dana")
        composeTestRule.onNodeWithText("Call Dana").assertIsDisplayed()
        composeTestRule.onNodeWithText("Bobby Smith").assertIsDisplayed()
        composeTestRule.onNodeWithText("Weekly").assertIsDisplayed()
        composeTestRule.onNodeWithText("Email").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Complete reminder").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Skip reminder").assertIsDisplayed()

        // Stay in touch: the same display-name rule as the contact list, plus
        // the issue #1761 reason subtitle from the server's cadence-derived
        // day counts.
        scrollTo("Rex \"Rex\" Jones")
        composeTestRule.onNodeWithText("Rex \"Rex\" Jones").assertIsDisplayed()
        composeTestRule.onNodeWithText("Due in 4 days").assertIsDisplayed()
    }

    // Issue #1776: at Expanded width the dashboard is two columns, not one 840dp stack.
    @Test
    @Config(qualifiers = "w1000dp-h800dp")
    fun `expanded width splits the dashboard into two populated columns`() {
        setContent(populatedState())

        composeTestRule.onNodeWithTag("dashboard-column-one").assertIsDisplayed()
        composeTestRule.onNodeWithTag("dashboard-column-two").assertIsDisplayed()
        composeTestRule.onNodeWithTag("dashboard-list").assertDoesNotExist()
        // Column one carries favorites/overdue/reach-out; column two birthdays/reminders/stay-in-touch.
        composeTestRule.onNodeWithText("Favourites").assertIsDisplayed()
        composeTestRule.onNodeWithText("Alice Wonder").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w700dp-h900dp")
    fun `medium width keeps the dashboard in one column`() {
        setContent(populatedState())

        composeTestRule.onNodeWithTag("dashboard-list").assertIsDisplayed()
        composeTestRule.onNodeWithTag("dashboard-column-one").assertDoesNotExist()
        composeTestRule.onNodeWithTag("dashboard-column-two").assertDoesNotExist()
    }

    @Test
    fun `a favorite that also shows up in random contacts does not crash on a duplicate lazy key`() {
        // All five widget sections share one LazyColumn (DashboardContent),
        // so a key must be unique across sections, not just within one. A
        // contact can legitimately be both favorited and drawn into the
        // random "stay in touch" pick -- if both sections key by the raw
        // contact id, Compose throws "Key \"9\" was already used" the moment
        // that happens, which crashed the app on login in practice.
        val state = populatedState().copy(
            favorites = listOf(
                DashboardRandomContact(
                    id = 9,
                    firstname = "Zebra",
                    lastname = "Smith",
                    nickname = "Z"
                )
            ),
            randomContacts = listOf(
                DashboardRandomContact(
                    id = 9,
                    firstname = "Zebra",
                    lastname = "Smith",
                    nickname = "Z"
                )
            )
        )

        setContent(state)

        composeTestRule.onNodeWithText("Zebra \"Z\" Smith").assertIsDisplayed()
    }

    @Test
    fun `empty widgets show their empty text and the overdue section stays hidden`() {
        setContent(DashboardUiState())

        composeTestRule.onNodeWithText("No favourites yet").assertIsDisplayed()
        scrollTo("No upcoming birthdays")
        composeTestRule.onNodeWithText("No upcoming birthdays").assertIsDisplayed()
        scrollTo("No upcoming reminders")
        composeTestRule.onNodeWithText("No upcoming reminders").assertIsDisplayed()
        scrollTo("No contacts available")
        composeTestRule.onNodeWithText("No contacts available").assertIsDisplayed()
        // Web parity: an all-clear dashboard hides the overdue section entirely.
        composeTestRule.onNodeWithText("Overdue relationships").assertDoesNotExist()
        // Same treatment for reach-out suggestions (issue #177).
        composeTestRule.onNodeWithText("Reasons to reach out").assertDoesNotExist()
        // Same treatment for data decay (issue #352).
        composeTestRule.onNodeWithText("Info needs a check").assertDoesNotExist()
    }

    // ADR 0024 part 3 (issue #2521): the upcoming-occasions card.
    private fun occasion(
        contact: Int,
        name: String,
        source: String,
        label: String,
        days: Int,
        kind: String? = null
    ) = UpcomingOccasion(
        contactId = contact,
        contactName = name,
        source = source,
        label = label,
        date = TODAY.plusDays(days.toLong()).toString(),
        daysUntil = days,
        kind = kind
    )

    @Test
    fun `occasions list the source, kind, countdown and open the contact`() {
        var opened: Int? = null
        setContent(
            populatedState().copy(
                occasions = listOf(
                    occasion(21, "Pat Doe", "birthday", "Birthday", 0),
                    occasion(22, "Quin Roe", "obligation", "Xmas card", 1, kind = "card"),
                    occasion(23, "Rae Poe", "life_event", "New job", 12)
                )
            ),
            onOpenContact = { opened = it }
        )

        scrollTo("Upcoming occasions")
        composeTestRule.onNodeWithText("Pat Doe").assertIsDisplayed()
        scrollTo("Rae Poe")
        // Only non-birthday/anniversary rows repeat the label after the name.
        composeTestRule.onNodeWithText("Quin Roe — Xmas card").assertIsDisplayed()
        composeTestRule.onNodeWithText("Rae Poe — New job").assertIsDisplayed()
        composeTestRule.onNodeWithText("Today").assertIsDisplayed()
        composeTestRule.onNodeWithText("in 1 day").assertIsDisplayed()
        composeTestRule.onNodeWithText("in 12 days").assertIsDisplayed()
        composeTestRule.onNodeWithText("Obligation").assertIsDisplayed()
        composeTestRule.onNodeWithText("Card").assertIsDisplayed()
        composeTestRule.onNodeWithText("Life event").assertIsDisplayed()

        composeTestRule.onNodeWithText("Quin Roe — Xmas card").performClick()
        assertEquals(22, opened)
    }

    @Test
    fun `an upcoming occasion card is exposed as a clickable button`() {
        setContent(
            populatedState().copy(
                occasions = listOf(occasion(21, "Pat Doe", "birthday", "Birthday", 3))
            )
        )

        scrollTo("Upcoming occasions")
        val card = composeTestRule.onNode(hasClickAction().and(hasText("Pat Doe")))
        card.assertIsDisplayed()
        assertEquals(Role.Button, card.fetchSemanticsNode().config[SemanticsProperties.Role])
    }

    @Test
    fun `an occasion counts down from the device date, not the server's days_until`() {
        // The audit repro: the server's zone had already rolled to the next day, so it sent
        // days_until 0 for a date that is still tomorrow on the device.
        setContent(
            populatedState().copy(
                occasions = listOf(
                    occasion(21, "Eve Doe", "birthday", "Birthday", 0)
                        .copy(date = TODAY.plusDays(1).toString())
                )
            )
        )
        scrollTo("Upcoming occasions")
        composeTestRule.onNodeWithText("in 1 day").assertIsDisplayed()
        composeTestRule.onNodeWithText("Today").assertDoesNotExist()
    }

    @Test
    fun `an empty window says so`() {
        setContent(populatedState().copy(occasions = emptyList()))
        scrollTo("Upcoming occasions")
        composeTestRule.onNodeWithText("No upcoming occasions in this window.").assertIsDisplayed()
    }

    @Test
    fun `an occasions failure shows its own message and not the empty text`() {
        setContent(
            populatedState().copy(
                occasionsError = com.mycorrhizal.crm.network.ApiError.Client(500, "occ boom")
            )
        )
        scrollTo("Upcoming occasions")
        composeTestRule.onNodeWithText("occ boom").assertIsDisplayed()
        composeTestRule.onNodeWithText("No upcoming occasions in this window.").assertDoesNotExist()
    }

    @Test
    fun `the window chips report the chosen window`() {
        var chosen = 0
        setContent(populatedState(), onOccasionsDaysChange = { chosen = it })
        scrollTo("Upcoming occasions")
        composeTestRule.onNodeWithText("90 days").performClick()
        assertEquals(90, chosen)
    }

    @Test
    fun `tapping a birthday card opens the contact`() {
        var opened: Int? = null
        setContent(populatedState(), onOpenContact = { opened = it })

        scrollTo("Alice Wonder")
        composeTestRule.onNodeWithText("Alice Wonder").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun `tapping a favorites card opens the contact`() {
        var opened: Int? = null
        setContent(populatedState(), onOpenContact = { opened = it })

        composeTestRule.onNodeWithText("Zebra \"Z\" Smith").performClick()

        assertEquals(9, opened)
    }

    @Test
    fun `tapping an overdue card opens the contact`() {
        var opened: Int? = null
        setContent(populatedState(), onOpenContact = { opened = it })

        scrollTo("Overdue relationships")
        composeTestRule.onNodeWithText("Carol Davis").performClick()

        assertEquals(3, opened)
    }

    @Test
    fun `tapping a reach-out suggestion card opens the contact`() {
        var opened: Int? = null
        setContent(populatedState(), onOpenContact = { opened = it })

        scrollTo("Reasons to reach out")
        composeTestRule.onNodeWithText("Dana Prince").performClick()

        assertEquals(5, opened)
    }

    @Test
    fun `dismissing a reach-out suggestion calls the callback and does not navigate`() {
        var opened: Int? = null
        var dismissed: String? = null
        setContent(
            populatedState(),
            onOpenContact = { opened = it },
            onDismissReachOutSuggestion = { dismissed = it }
        )

        scrollToContentDescription("Dismiss suggestion")
        composeTestRule.onNodeWithContentDescription("Dismiss suggestion").performClick()

        assertEquals("s1", dismissed)
        assertEquals(null, opened)
    }

    // Issue #1798: a target_behind suggestion localizes the tier and formats the
    // last qualifying interaction instead of the org/title/address from→to text.
    @Test
    fun `a target_behind suggestion renders its label and formatted last-contact date`() {
        val suggestion = ReachOutSuggestion(
            id = "s2",
            kind = ReachOutKind.TARGET_BEHIND,
            oldValue = "close",
            newValue = "2026-08-01T10:00:00Z",
            contactId = 5L,
            contactName = "Dana Prince"
        )
        setContent(populatedState().copy(reachOutSuggestions = listOf(suggestion)))

        scrollTo("Reasons to reach out")

        composeTestRule.onNodeWithText("Behind target").assertIsDisplayed()
        val lastContact = DateFormat.formatTimestamp("2026-08-01T10:00:00Z", DateFormat.EU)
        composeTestRule
            .onNodeWithText("Behind your Close target · last contact $lastContact")
            .assertIsDisplayed()
    }

    @Test
    fun `tapping a data decay card opens the contact`() {
        var opened: Int? = null
        setContent(populatedState(), onOpenContact = { opened = it })

        scrollTo("Info needs a check")
        composeTestRule.onNodeWithText("Eve Stale").performClick()

        assertEquals(6, opened)
    }

    @Test
    fun `confirming a data decay policy calls the callback and does not navigate`() {
        var opened: Int? = null
        var verified: String? = null
        setContent(
            populatedState(),
            onOpenContact = { opened = it },
            onVerifyDataDecay = { verified = it }
        )

        scrollToContentDescription("Confirm still current")
        composeTestRule.onNodeWithContentDescription("Confirm still current").performClick()

        assertEquals("d1", verified)
        assertEquals(null, opened)
    }

    @Test
    fun `tapping a stay-in-touch card opens the contact`() {
        var opened: Int? = null
        setContent(populatedState(), onOpenContact = { opened = it })

        scrollTo("Rex \"Rex\" Jones")
        composeTestRule.onNodeWithText("Rex \"Rex\" Jones").performClick()

        assertEquals(4, opened)
    }

    @Test
    fun `tapping a reminder card opens the contact`() {
        var opened: Int? = null
        setContent(populatedState(), onOpenContact = { opened = it })

        scrollTo("Call Dana")
        composeTestRule.onNodeWithText("Call Dana").performClick()

        assertEquals(3, opened)
    }

    // --- Issue #3269: Overdue / Upcoming groups and relative dates ----------

    private fun reminder(id: Int, message: String, days: Long) = DashboardReminder(
        id = id,
        message = message,
        remindAt = "${TODAY.plusDays(days)}T00:00:00Z"
    )

    @Test
    fun `reminders are grouped overdue then upcoming with relative dates`() {
        setContent(
            DashboardUiState(
                upcomingReminders = listOf(
                    reminder(1, "Late", -3),
                    reminder(2, "Soon", 28)
                )
            )
        )

        scrollTo("Overdue")
        composeTestRule.onNodeWithText("Overdue").assertIsDisplayed()
        composeTestRule.onNodeWithText("3 days ago").assertIsDisplayed()

        scrollTo("Soon")
        composeTestRule.onNodeWithText("Upcoming").assertIsDisplayed()
        composeTestRule.onNodeWithText("in 4 weeks").assertIsDisplayed()
    }

    @Test
    fun `only overdue reminders render one group and omit the empty upcoming heading`() {
        setContent(DashboardUiState(upcomingReminders = listOf(reminder(1, "Late", -1))))

        scrollTo("yesterday")
        composeTestRule.onNodeWithText("Overdue").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Upcoming").assertCountEquals(0)
    }

    @Test
    fun `only upcoming reminders render one group and omit the empty overdue heading`() {
        setContent(DashboardUiState(upcomingReminders = listOf(reminder(1, "Soon", 5))))

        scrollTo("in 5 days")
        composeTestRule.onNodeWithText("Upcoming").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Overdue").assertCountEquals(0)
    }

    @Test
    fun `a reminder due today is upcoming`() {
        setContent(DashboardUiState(upcomingReminders = listOf(reminder(1, "Today", 0))))

        scrollTo("today")
        composeTestRule.onNodeWithText("today").assertIsDisplayed()
        composeTestRule.onNodeWithText("Upcoming").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Overdue").assertCountEquals(0)
    }

    @Test
    fun `a relative reminder keeps the absolute date in its accessible name`() {
        val due = TODAY.plusDays(28)
        setContent(DashboardUiState(upcomingReminders = listOf(reminder(1, "Soon", 28))))

        scrollTo("Soon")
        val absolute = DateFormat.formatTimestamp("${due}T00:00:00Z", DateFormat.EU)
        composeTestRule.onNodeWithContentDescription(
            "$absolute, in 4 weeks, ${due}T00:00:00Z"
        ).assertIsDisplayed()
    }

    @Test
    fun `completing a reminder calls complete without skip`() {
        var completed: Pair<Int, Boolean>? = null
        setContent(populatedState(), onCompleteReminder = { id, skip -> completed = id to skip })

        scrollToContentDescription("Complete reminder")
        composeTestRule.onNodeWithContentDescription("Complete reminder").performClick()

        assertEquals(7 to false, completed)
    }

    @Test
    fun `skipping a reminder confirms before skipping`() {
        var completed: Pair<Int, Boolean>? = null
        setContent(populatedState(), onCompleteReminder = { id, skip -> completed = id to skip })

        scrollToContentDescription("Skip reminder")
        composeTestRule.onNodeWithContentDescription("Skip reminder").performClick()

        // The confirmation dialog is up; nothing has been called yet.
        composeTestRule.onNodeWithText("Skip this reminder?", substring = true).assertIsDisplayed()
        assertEquals(null, completed)

        composeTestRule.onNodeWithText("Skip").performClick()

        assertEquals(7 to true, completed)
    }

    @Test
    fun `cancelling the skip dialog does not skip`() {
        var completed = false
        setContent(populatedState(), onCompleteReminder = { _, _ -> completed = true })

        scrollToContentDescription("Skip reminder")
        composeTestRule.onNodeWithContentDescription("Skip reminder").performClick()

        composeTestRule.onNodeWithText("Cancel").performClick()

        assertFalse(completed)
    }

    // --- Issue #214: Compose semantics a11y sweep (the axe-core analog) -----
    //
    // Deliberately mounts the real DashboardScreen (Scaffold + TopAppBar +
    // hamburger included) via a mocked-repository DashboardViewModel — the
    // same construction DashboardViewModelTest uses — rather than
    // DashboardContent above: the sweep needs the whole top-level screen,
    // chrome included, and it's the chrome (the menu IconButton) that
    // surfaced this ticket's touch-target finding.

    private fun fullDashboard() = populatedState().let { state ->
        DashboardResponse(
            birthdays = state.birthdays,
            randomContacts = state.randomContacts,
            upcomingReminders = state.upcomingReminders,
            overdue = state.overdueCadences,
            favorites = state.favorites
        )
    }

    private fun setScreenContent(
        darkTheme: Boolean,
        onCreateNote: () -> Unit = {},
        onCreateReminder: () -> Unit = {},
        onCreateActivity: () -> Unit = {}
    ) {
        val apiClient = mockk<ApiClient>()
        coEvery { apiClient.getUpcomingOccasions(any()) } returns
            Result.success(com.mycorrhizal.crm.model.network.UpcomingOccasionsResponse())
        val authRepository = mockk<AuthRepository>()
        val sessionManager = mockk<SessionManager>()
        every { authRepository.observeSession() } returns flowOf(SessionState())
        every { sessionManager.observeActiveProfile() } returns flowOf(null)
        coEvery { apiClient.getDashboard() } returns Result.success(fullDashboard())
        val viewModel = DashboardViewModel(
            apiClient,
            authRepository,
            mockk<com.mycorrhizal.crm.domain.repository.BundleBackupRepository> {
                every { observeStatus() } returns flowOf(
                    com.mycorrhizal.crm.domain.backup.BundleBackupStatus()
                )
            },
            mockk<com.mycorrhizal.crm.domain.repository.UnsentRepository>(relaxed = true),
            sessionManager
        )

        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = darkTheme) {
                DashboardScreen(
                    onOpenContact = {},
                    onMenuClick = {},
                    onCreateNote = onCreateNote,
                    onCreateReminder = onCreateReminder,
                    onCreateActivity = onCreateActivity,
                    viewModel = viewModel
                )
            }
        }
    }

    @Test
    fun `dashboard has no accessibility violations (light)`() {
        setScreenContent(darkTheme = false)

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `dashboard has no accessibility violations (dark)`() {
        setScreenContent(darkTheme = true)

        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `section headers are marked as headings`() {
        setContent(populatedState())

        // #208: section titles carried no heading semantics, so TalkBack's
        // heading navigation found nothing on the dashboard.
        scrollTo("Upcoming birthdays")
        composeTestRule.onNodeWithText("Upcoming birthdays")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        scrollTo("Overdue relationships")
        composeTestRule.onNodeWithText("Overdue relationships")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        scrollTo("Reasons to reach out")
        composeTestRule.onNodeWithText("Reasons to reach out")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    // --- Issue #1264: local-profile backup reminder banner -----------------------

    @Test
    fun `the backup banner is absent by default`() {
        setContent(populatedState())

        composeTestRule.onNodeWithTag("backup-reminder-banner").assertDoesNotExist()
    }

    @Test
    fun `the backup banner renders with its title and both actions`() {
        setContent(populatedState().copy(showBackupReminder = true))

        composeTestRule.onNodeWithTag("backup-reminder-banner").assertIsDisplayed()
        composeTestRule.onNodeWithText("Back up your data").assertIsDisplayed()
        composeTestRule.onNodeWithText("Back up now").assertIsDisplayed()
        composeTestRule.onNodeWithText("Dismiss").assertIsDisplayed()
    }

    @Test
    fun `back up now and dismiss invoke their callbacks`() {
        var backedUp = 0
        var dismissed = 0
        setContent(
            populatedState().copy(showBackupReminder = true),
            onBackUpNow = { backedUp++ },
            onDismissBackupReminder = { dismissed++ }
        )

        composeTestRule.onNodeWithText("Back up now").performClick()
        composeTestRule.onNodeWithText("Dismiss").performClick()

        assertEquals(1, backedUp)
        assertEquals(1, dismissed)
    }

    // Issue #3257: the one-line summary under the title.
    @Test
    fun `summary line joins non-zero parts into one non-interactive node`() {
        setContent(
            populatedState().copy(summary = DashboardSummary(25, 0, 1))
        )

        composeTestRule.onNodeWithTag("dashboard-summary")
            .assertIsDisplayed()
            .assert(hasText("25 people · 1 reminder this week"))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun `summary line uses singular forms and wraps at 200 percent font scale`() {
        setContent(
            populatedState().copy(summary = DashboardSummary(1, 3, 2)),
            fontScale = 2f
        )

        composeTestRule.onNodeWithTag("dashboard-summary")
            .assertIsDisplayed()
            .assert(hasText("1 person · 3 favourites · 2 reminders this week"))
    }

    @Test
    fun `summary line renders nothing when every count is zero or absent`() {
        setContent(populatedState().copy(summary = DashboardSummary(0, 0, 0)))
        composeTestRule.onAllNodesWithTag("dashboard-summary").assertCountEquals(0)
    }

    // Issue #1824: "Showing N of M" under a block the server capped.

    private fun scrollToTag(tag: String) {
        composeTestRule.onNodeWithTag(listTag).performScrollToNode(hasTestTag(tag))
    }

    @Test
    fun `every capped block shows a showing-of-total caption when truncated`() {
        // populatedState() has one row per block, so a larger total is truncation.
        setContent(
            populatedState().copy(
                totals = DashboardTotals(
                    birthdays = 40,
                    upcomingReminders = 60,
                    overdue = 26,
                    reachOutSuggestions = 30,
                    dataDecayOverdue = 27
                )
            )
        )

        scrollToTag("dashboard-truncated-cadence")
        composeTestRule.onNodeWithTag(
            "dashboard-truncated-cadence"
        ).assertIsDisplayed().assert(hasText("Showing 1 of 26"))
        scrollToTag("dashboard-truncated-data-decay")
        composeTestRule.onNodeWithTag(
            "dashboard-truncated-data-decay"
        ).assertIsDisplayed().assert(hasText("Showing 1 of 27"))
        scrollToTag("dashboard-truncated-reach-out")
        composeTestRule.onNodeWithTag(
            "dashboard-truncated-reach-out"
        ).assertIsDisplayed().assert(hasText("Showing 1 of 30"))
        scrollToTag("dashboard-truncated-birthday")
        composeTestRule.onNodeWithTag(
            "dashboard-truncated-birthday"
        ).assertIsDisplayed().assert(hasText("Showing 1 of 40"))
        scrollToTag("dashboard-truncated-reminder")
        composeTestRule.onNodeWithTag(
            "dashboard-truncated-reminder"
        ).assertIsDisplayed().assert(hasText("Showing 1 of 60"))
    }

    @Test
    fun `the caption is plain text with no link because no list screen exists to open`() {
        setContent(populatedState().copy(totals = DashboardTotals(upcomingReminders = 60)))

        scrollToTag("dashboard-truncated-reminder")
        composeTestRule.onNodeWithTag("dashboard-truncated-reminder")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }

    @Test
    fun `no caption when a block is not truncated or its total is absent`() {
        // total == shown: nothing hidden. Absent total (older server): unknown.
        setContent(
            populatedState().copy(
                totals = DashboardTotals(birthdays = 1, upcomingReminders = null, overdue = 1)
            )
        )

        scrollTo("Call Dana")
        listOf("birthday", "reminder", "cadence", "data-decay", "reach-out").forEach {
            composeTestRule.onNodeWithTag("dashboard-truncated-$it").assertDoesNotExist()
        }
    }

    @Test
    fun `truncation is only reported when the total exceeds the shown rows`() {
        assertTrue(isDashboardTruncated(shown = 25, total = 60))
        assertFalse(isDashboardTruncated(shown = 25, total = 25))
        assertFalse(isDashboardTruncated(shown = 24, total = null))
    }

    // --- Issue #1761: dashboard polish ------------------------------------------

    @Test
    fun `stay in touch rows explain why each contact is listed`() {
        val contacts = listOf(
            DashboardRandomContact(
                id = 11,
                firstname = "Overdue",
                lastname = "Olive",
                relationship = DashboardContactRelationship(
                    hasCadence = true,
                    daysUntilDue = -5,
                    daysSinceLastInteraction = 20
                )
            ),
            DashboardRandomContact(
                id = 12,
                firstname = "Due",
                lastname = "Dana",
                relationship = DashboardContactRelationship(
                    hasCadence = true,
                    daysUntilDue = 4,
                    daysSinceLastInteraction = 10
                )
            ),
            DashboardRandomContact(
                id = 13,
                firstname = "Today",
                lastname = "Tara",
                relationship = DashboardContactRelationship(
                    hasCadence = true,
                    daysUntilDue = 0,
                    daysSinceLastInteraction = 30
                )
            ),
            DashboardRandomContact(
                id = 14,
                firstname = "Recent",
                lastname = "Rui",
                relationship = DashboardContactRelationship(daysSinceLastInteraction = 0)
            ),
            DashboardRandomContact(
                id = 15,
                firstname = "Ago",
                lastname = "Ada",
                relationship = DashboardContactRelationship(daysSinceLastInteraction = 3)
            ),
            DashboardRandomContact(
                id = 16,
                firstname = "Quiet",
                lastname = "Quinn",
                relationship = DashboardContactRelationship()
            ),
            DashboardRandomContact(id = 17, firstname = "Legacy", lastname = "Lee")
        )
        setContent(DashboardUiState(randomContacts = contacts))

        scrollTo("Overdue Olive")
        composeTestRule.onNodeWithText("5 days overdue").assertIsDisplayed()
        scrollTo("Due Dana")
        composeTestRule.onNodeWithText("Due in 4 days").assertIsDisplayed()
        scrollTo("Today Tara")
        composeTestRule.onNodeWithText("Due today").assertIsDisplayed()
        scrollTo("Recent Rui")
        composeTestRule.onNodeWithText("Last talked today").assertIsDisplayed()
        scrollTo("Ago Ada")
        composeTestRule.onNodeWithText("Last talked 3 days ago").assertIsDisplayed()
        scrollTo("Quiet Quinn")
        composeTestRule.onNodeWithText("No interactions yet").assertIsDisplayed()
        scrollTo("Legacy Lee")
        composeTestRule.onNodeWithText("Keep in touch").assertIsDisplayed()
    }

    @Test
    fun `the empty reminders card offers an Add reminder action`() {
        var added = false
        setContent(DashboardUiState(), onCreateReminder = { added = true })

        scrollTo("No upcoming reminders")
        composeTestRule.onNodeWithText("Add reminder").assertIsDisplayed().performClick()

        assertTrue(added)
    }

    @Test
    fun `each empty card explains itself with a body under its title (3173)`() {
        setContent(DashboardUiState())

        // Same copy as the web dashboard (#3164), split at the first sentence.
        scrollTo("No favourites yet")
        composeTestRule.onNodeWithText("No favourites yet").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Favourites keep the people you check in with most one click away — " +
                "star someone in Contacts or on their page."
        ).assertIsDisplayed()
        scrollTo("No upcoming birthdays")
        composeTestRule.onNodeWithText("No upcoming birthdays").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Birthdays come from your contacts — add one on a contact's page to " +
                "see it here as it comes up."
        ).assertIsDisplayed()
        scrollTo("No upcoming reminders")
        composeTestRule.onNodeWithText("No upcoming reminders").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Reminders bring a follow-up back to you on the day you choose — " +
                "set one from a contact's page."
        ).assertIsDisplayed()
    }

    @Test
    fun `the empty favourites and birthdays cards add no button and announce as a live region (3173)`() {
        setContent(DashboardUiState())

        scrollTo("No favourites yet")
        // Web parity: only the reminders card has an action ("Add reminder").
        composeTestRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
                .and(hasText("No favourites yet"))
        ).assertIsDisplayed()
        scrollTo("No upcoming birthdays")
        composeTestRule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
                .and(hasText("No upcoming birthdays"))
        ).assertIsDisplayed()
    }

    @Test
    fun `the overdue status chip sits below the contact name`() {
        setContent(populatedState())

        scrollTo("Overdue relationships")
        val name = composeTestRule.onNodeWithText(
            "Carol Davis",
            useUnmergedTree = true
        ).getUnclippedBoundsInRoot()
        val chip = composeTestRule.onNodeWithText(
            "3 days overdue",
            useUnmergedTree = true
        ).getUnclippedBoundsInRoot()

        assertTrue(
            "the chip must be below the name, not share the row with it",
            chip.top >= name.bottom
        )
    }

    @Test
    fun `the reach-out kind chip sits below its text`() {
        setContent(populatedState())

        scrollTo("Reasons to reach out")
        val name = composeTestRule.onNodeWithText(
            "Dana Prince",
            useUnmergedTree = true
        ).getUnclippedBoundsInRoot()
        val chip = composeTestRule.onNodeWithText(
            "New employer",
            useUnmergedTree = true
        ).getUnclippedBoundsInRoot()

        assertTrue("the chip must be below the name/change text", chip.top >= name.bottom)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun `the overdue date fits on one line at 360dp`() {
        val cadence = OverdueCadence(
            policy = CadencePolicy(id = "c-line", entityId = "u-line"),
            health = CadenceHealth(overdueBy = 25, nextDue = "2026-09-21T00:00:00Z"),
            contactId = 21L,
            contactName = "Line Test"
        )
        setContent(
            DashboardUiState(overdueCadences = listOf(cadence)),
            dateFormat = DateFormat.EU
        )

        scrollTo("Overdue relationships")
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        composeTestRule.onNodeWithText("Next due: 21.09.2026")
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)

        assertEquals(
            "the date must not wrap at the acceptance width",
            1,
            layouts.single().lineCount
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun `the overdue date keeps a readable width at font scale 2`() {
        // Issue #1761's follow-up: at font scale 2.0 the status chip used to
        // hold a fixed share of the row and squeeze the date column to a few
        // characters. With the chip under the name, the date keeps most of the
        // card width (it may wrap at word boundaries, but not mid-word).
        val cadence = OverdueCadence(
            policy = CadencePolicy(id = "c-scale", entityId = "u-scale"),
            health = CadenceHealth(overdueBy = 25, nextDue = "2026-09-21T00:00:00Z"),
            contactId = 31L,
            contactName = "Björk Guðmundsdóttir"
        )
        setContent(
            DashboardUiState(overdueCadences = listOf(cadence)),
            dateFormat = DateFormat.EU_MMMM,
            fontScale = 2f
        )

        scrollTo("Overdue relationships")
        val expectedDate = DateFormat.formatTimestamp("2026-09-21T00:00:00Z", DateFormat.EU_MMMM)
        val dateBounds = composeTestRule
            .onNodeWithText("Next due: $expectedDate", useUnmergedTree = true)
            .getUnclippedBoundsInRoot()

        assertTrue(
            "the date column must keep a readable width at font scale 2.0, not be squeezed by the chip",
            dateBounds.right - dateBounds.left > 200.dp
        )
    }

    @Test
    fun `the quick capture note and reminder entries invoke their callbacks`() {
        var note = false
        var reminder = false
        setScreenContent(
            darkTheme = false,
            onCreateNote = { note = true },
            onCreateReminder = { reminder = true }
        )

        composeTestRule.onNodeWithTag("dashboard-quick-capture").performClick()
        composeTestRule.onNodeWithText("New note").performClick()
        assertTrue(note)

        composeTestRule.onNodeWithTag("dashboard-quick-capture").performClick()
        composeTestRule.onNodeWithText("New reminder").performClick()
        assertTrue(reminder)
    }

    @Test
    fun `the quick capture FAB opens the sheet with note and reminder entries`() {
        setScreenContent(darkTheme = false)

        composeTestRule.onNodeWithTag("dashboard-quick-capture").performClick()

        composeTestRule.onNodeWithText("Log interaction").assertIsDisplayed()
        composeTestRule.onNodeWithText("New note").assertIsDisplayed()
        composeTestRule.onNodeWithText("New reminder").assertIsDisplayed()
        composeTestRule.onNodeWithText("New activity").assertIsDisplayed()
    }

    // --- Issue #3831: quick add-activity actions on Android ---

    @Test
    fun `the quick action menu's activity entry invokes its callback`() {
        var activity = false
        setScreenContent(darkTheme = false, onCreateActivity = { activity = true })

        composeTestRule.onNodeWithTag("dashboard-quick-capture").performClick()
        composeTestRule.onNodeWithText("New activity").performClick()

        assertTrue(activity)
    }

    @Test
    fun `the quick action interaction entry opens the quick capture form`() {
        setScreenContent(darkTheme = false)

        composeTestRule.onNodeWithTag("dashboard-quick-capture").performClick()
        composeTestRule.onNodeWithText("Log interaction").performClick()

        composeTestRule.onNodeWithText("No contact").assertIsDisplayed()
        composeTestRule.onNodeWithText("New note").assertDoesNotExist()
    }

    @Test
    fun `swiping a favorite contact card left reveals add activity for that contact`() {
        var addedFor: Int? = null
        setContent(populatedState(), onAddActivity = { addedFor = it })

        composeTestRule.onNodeWithTag("dashboard-favorite-9").performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Add activity for Zebra \"Z\" Smith")
            .assertIsDisplayed()
            .performClick()

        assertEquals(9, addedFor)
    }

    @Test
    fun `swiping a stay in touch contact card left reveals add activity for that contact`() {
        var addedFor: Int? = null
        setContent(populatedState(), onAddActivity = { addedFor = it })

        scrollTo("Rex \"Rex\" Jones")
        composeTestRule.onNodeWithTag("dashboard-random-4").performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Add activity for Rex \"Rex\" Jones")
            .assertIsDisplayed()
            .performClick()

        assertEquals(4, addedFor)
    }

    @Test
    fun `the add activity swipe action is also exposed as a custom accessibility action`() {
        var addedFor: Int? = null
        setContent(populatedState(), onAddActivity = { addedFor = it })

        composeTestRule.onNodeWithTag("dashboard-favorite-9")
            .performCustomAccessibilityActionWithLabel("Add activity for Zebra \"Z\" Smith")

        assertEquals(9, addedFor)
    }

    // Issue #4603: a failure that appears on screen is announced.
    @Test
    fun `the occasions failure is an assertive live region`() {
        setContent(
            populatedState().copy(
                occasionsError = com.mycorrhizal.crm.network.ApiError.Client(500, "occ boom")
            )
        )
        scrollTo("Upcoming occasions")
        composeTestRule.onNodeWithText("occ boom").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        )
    }
}
