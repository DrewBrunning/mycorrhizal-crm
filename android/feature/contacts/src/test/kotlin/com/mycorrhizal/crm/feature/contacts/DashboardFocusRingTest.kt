package com.mycorrhizal.crm.feature.contacts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.requestFocus
import com.mycorrhizal.crm.model.network.Birthday
import com.mycorrhizal.crm.model.network.CadenceHealth
import com.mycorrhizal.crm.model.network.CadencePolicy
import com.mycorrhizal.crm.model.network.DashboardRandomContact
import com.mycorrhizal.crm.model.network.DashboardReminder
import com.mycorrhizal.crm.model.network.DataDecayHealth
import com.mycorrhizal.crm.model.network.DataDecayPolicy
import com.mycorrhizal.crm.model.network.OverdueCadence
import com.mycorrhizal.crm.model.network.OverdueDataDecayPolicy
import com.mycorrhizal.crm.model.network.ReachOutSuggestion
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.testing.RingSide
import com.mycorrhizal.crm.testing.focusRingSides
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every tappable dashboard card and quick action shows the whole keyboard focus ring (#3108):
 * it draws, and no parent (the swipe container, the sheet edge) clips a side of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h3000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DashboardFocusRingTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    @Test
    fun `every dashboard card shows the whole ring`() {
        val names = listOf("Fay", "Olga", "Dana", "Eve", "Alice", "Water plants", "Rex")
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                DashboardContent(
                    state = STATE,
                    dateFormat = DateFormat.EU,
                    onOpenContact = {},
                    onCompleteReminder = { _, _ -> },
                    onDismissReachOutSuggestion = {},
                    onVerifyDataDecay = {},
                    onBackUpNow = {},
                    onDismissBackupReminder = {},
                    onCreateReminder = {},
                    onAddActivity = {},
                    onOccasionsDaysChange = {}
                )
            }
        }
        names.forEach { assertRingOnAllSides(hasText(it, substring = true)) }
    }

    @Test
    fun `every quick action shows the whole ring inside the sheet`() {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme(themeId = THEME) {
                // The bottom sheet clips its content to its own edges.
                Box(Modifier.fillMaxWidth().clipToBounds()) {
                    DashboardQuickActionMenu({}, {}, {}, {})
                }
            }
        }
        listOf("New note", "Log interaction", "New reminder", "New activity").forEach {
            assertRingOnAllSides(hasText(it, ignoreCase = true))
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun assertRingOnAllSides(control: SemanticsMatcher) {
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        val node = composeTestRule.onNode(control and hasClickAction())
        node.requestFocus()
        composeTestRule.waitForIdle()
        node.assertIsFocused()
        assertEquals(
            "ring sides of ${control.description}",
            RingSide.entries.toSet(),
            focusRingSides(
                image = composeTestRule.onRoot().captureToImage(),
                bounds = node.fetchSemanticsNode().boundsInRoot,
                density = composeTestRule.density,
                color = GeneratedThemes.getValue(THEME).light.focusRing
            )
        )
    }

    private companion object {
        const val THEME = "mycorrhizal"
        const val DUE = "2026-08-01T00:00:00Z"

        val STATE = DashboardUiState(
            favorites = listOf(DashboardRandomContact(id = 1, firstname = "Fay")),
            overdueCadences = listOf(
                OverdueCadence(
                    policy = CadencePolicy(id = "c1", entityId = "u2"),
                    health = CadenceHealth(overdueBy = 3, nextDue = DUE),
                    contactId = 2L,
                    contactName = "Olga"
                )
            ),
            reachOutSuggestions = listOf(
                ReachOutSuggestion(
                    id = "s1",
                    kind = "organization",
                    oldValue = "OldCo",
                    newValue = "NewCo",
                    contactId = 3L,
                    contactName = "Dana"
                )
            ),
            dataDecayOverdue = listOf(
                OverdueDataDecayPolicy(
                    policy = DataDecayPolicy(id = "d1", entityId = "u4"),
                    health = DataDecayHealth(overdueBy = 40, nextDue = DUE),
                    contactId = 4L,
                    contactName = "Eve"
                )
            ),
            birthdays = listOf(Birthday(name = "Alice", birthday = "1990-12-25", contactId = 5L)),
            upcomingReminders = listOf(
                DashboardReminder(
                    id = 6,
                    message = "Water plants",
                    remindAt = DUE,
                    recurrence = "weekly",
                    byMail = false,
                    contactId = 6,
                    contactName = "Gus"
                )
            ),
            randomContacts = listOf(DashboardRandomContact(id = 7, firstname = "Rex"))
        )
    }
}
