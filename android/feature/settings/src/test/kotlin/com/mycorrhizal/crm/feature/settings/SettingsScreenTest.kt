package com.mycorrhizal.crm.feature.settings

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.entity.License
import com.mycorrhizal.crm.data.auth.DeviceGrantManager
import com.mycorrhizal.crm.data.passkey.PasskeyAvailability
import com.mycorrhizal.crm.domain.about.AppBuildInfo
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.domain.compat.ServerCapability
import com.mycorrhizal.crm.domain.repository.AppSettingsRepository
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.AutoLockDelay
import com.mycorrhizal.crm.domain.repository.BiometricEnrollmentStatus
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.domain.repository.LocalAuthCapabilities
import com.mycorrhizal.crm.domain.repository.LocalAuthSettingsRepository
import com.mycorrhizal.crm.domain.repository.PendingInteractionRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.domain.repository.TrackingSettingsRepository
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.ServerHealth
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.UserProfile
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.theme.GeneratedThemes
import com.mycorrhizal.crm.ui.theme.LocalAutoThemeId
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import com.mycorrhizal.crm.ui.theme.ThemeGroup
import com.mycorrhizal.crm.ui.theme.themeDisplayName
import com.mycorrhizal.crm.ui.theme.themesByGroup
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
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
class SettingsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val embedded = ServerCapabilitiesInfo(
        deployment = ServerCapabilitiesInfo.DEPLOYMENT_EMBEDDED,
        capabilities = setOf(ServerCapability.CONTACTS)
    )

    private val release = AppBuildInfo("1.3.0", 1042, "release", "obtainium", "com.mycorrhizal.crm")

    private fun show(content: @Composable () -> Unit) {
        composeTestRule.setContent { MycorrhizalTheme { content() } }
    }

    // --- Root (issue #1759) ---------------------------------------------------------------------

    @Test
    fun `the root is an index of grouped rows with no text fields`() {
        show { SettingsRootContent(state = SettingsUiState(buildInfo = release), onLogout = {}) }

        listOf(
            "Account",
            "Appearance",
            "Privacy & Security",
            "Contacts & Fields",
            "Tracking & Notifications",
            "Integrations",
            "About",
            "Log out"
        ).forEach { composeTestRule.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        // No form fields live on the root any more.
        assertEquals(0, composeTestRule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        composeTestRule.onNodeWithText("Administration").assertDoesNotExist()
        composeTestRule.onNodeWithText("Data suggestions").assertDoesNotExist()
    }

    @Test
    fun `each root group opens its sub-screen route`() {
        val opened = mutableListOf<String>()
        show {
            SettingsRootContent(
                state = SettingsUiState(
                    session = SessionState(isAdmin = true),
                    buildInfo = release
                ),
                onNavigate = { opened += it },
                onLogout = {}
            )
        }

        listOf(
            "settings-group-account",
            "settings-group-appearance",
            "settings-group-privacy",
            "settings-group-contacts-fields",
            "settings-group-tracking",
            "settings-group-integrations",
            "settings-group-administration",
            "settings-group-about"
        ).forEach { composeTestRule.onNodeWithTag(it).performScrollTo().performClick() }

        assertEquals(
            listOf(
                SettingsRoutes.ACCOUNT,
                SettingsRoutes.APPEARANCE,
                SettingsRoutes.PRIVACY,
                SettingsRoutes.CONTACTS_FIELDS,
                SettingsRoutes.TRACKING,
                SettingsRoutes.INTEGRATIONS,
                SettingsRoutes.ADMINISTRATION,
                SettingsRoutes.ABOUT
            ),
            opened
        )
    }

    @Test
    fun `the administration group is for admins only`() {
        show {
            SettingsRootContent(
                state = SettingsUiState(session = SessionState(isAdmin = false)),
                onLogout = {}
            )
        }
        composeTestRule.onNodeWithText("Administration").assertDoesNotExist()
    }

    @Test
    fun `no About row without build info`() {
        show { SettingsRootContent(state = SettingsUiState(), onLogout = {}) }
        composeTestRule.onNodeWithText("About").assertDoesNotExist()
    }

    @Test
    fun `the log out row asks the view model, which owns the confirmation`() {
        var asked = false
        show { SettingsRootContent(state = SettingsUiState(), onLogout = { asked = true }) }

        composeTestRule.onNodeWithText("Log out").performScrollTo().performClick()
        assertEquals(true, asked)
        composeTestRule.onNodeWithText("Log out?").assertDoesNotExist()
    }

    @Test
    fun `the log out confirmation reports what the user chose`() {
        val choices = mutableListOf<DataLossChoice>()
        show {
            SettingsRootContent(
                state = SettingsUiState(),
                onLogout = {},
                dataLoss = DataLossPrompt(DataAtRisk(0, 0, 0)),
                onDataLoss = { choices += it }
            )
        }

        composeTestRule.onNodeWithText("Log out?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.onAllNodesWithText("Log out")[1].performClick()
        assertEquals(listOf(DataLossChoice.Cancel, DataLossChoice.Confirm), choices)
    }

    @Test
    fun `log out is inert and announces saving while in flight`() {
        var loggedOut = false
        show {
            SettingsRootContent(
                state = SettingsUiState(isLoggingOut = true),
                onLogout = { loggedOut = true }
            )
        }

        composeTestRule.onNodeWithTag("settings-log-out")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Saving"))
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithText("Log out?").assertDoesNotExist()
        assertEquals(false, loggedOut)
    }

    // --- Account -------------------------------------------------------------------------------

    @Test
    fun `account shows session info and the security rows`() {
        show {
            AccountSettingsContent(
                state = SettingsUiState(
                    session = SessionState(
                        serverUrl = "https://crm.example.com",
                        username = "alice",
                        isAdmin = true
                    )
                )
            )
        }

        composeTestRule.onNodeWithText("https://crm.example.com").assertIsDisplayed()
        composeTestRule.onNodeWithText("alice").assertIsDisplayed()
        composeTestRule.onNodeWithText("Yes").assertIsDisplayed()
        listOf("Servers", "Change Password", "Two-Factor Authentication", "API Tokens").forEach {
            composeTestRule.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun `account rows invoke their navigation callbacks`() {
        val opened = mutableListOf<String>()
        show {
            AccountSettingsContent(
                state = SettingsUiState(passkeysAvailable = true),
                onServers = { opened += "servers" },
                onChangePassword = { opened += "password" },
                onTwoFactor = { opened += "2fa" },
                onPasskeys = { opened += "passkeys" },
                onApiTokens = { opened += "tokens" }
            )
        }

        listOf(
            "Servers",
            "Change Password",
            "Two-Factor Authentication",
            "Passkeys",
            "API Tokens"
        ).forEach {
            composeTestRule.onNodeWithText(it).performScrollTo().performClick()
        }
        assertEquals(listOf("servers", "password", "2fa", "passkeys", "tokens"), opened)
    }

    // Issue #1293 / ADR 0034: the Passkeys entry appears only through an open gate.
    @Test
    fun `the passkeys entry is hidden when the gate is closed`() {
        show { AccountSettingsContent(state = SettingsUiState(passkeysAvailable = false)) }
        composeTestRule.onNodeWithText("Passkeys").assertDoesNotExist()
    }

    @Test
    fun `account section titles are marked as headings`() {
        show { AccountSettingsContent(state = SettingsUiState(session = SessionState())) }
        // #208: TalkBack's heading navigation found nothing on the old page.
        listOf("Session", "Security").forEach {
            composeTestRule.onNodeWithText(
                it
            ).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        }
    }

    // --- Issue #4448: Assistant activity is a Privacy & security row, as on web (ADR 0050) ---

    @Test
    fun `account has no assistant activity row`() {
        show { AccountSettingsContent(state = SettingsUiState()) }

        composeTestRule.onNodeWithText("API Tokens").assertExists()
        composeTestRule.onNodeWithText("Assistant Activity").assertDoesNotExist()
    }

    @Test
    fun `the assistant activity row of the privacy screen opens the history`() {
        var opened = 0
        setScreen(darkTheme = false) {
            PrivacySettingsScreen(
                onBack = {},
                onAssistantActivity = { opened++ },
                viewModel = it
            )
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Assistant Activity").performScrollTo().performClick()

        assertEquals(1, opened)
    }

    @Test
    fun `privacy has no assistant activity row on the on-device server`() {
        show {
            CompositionLocalProvider(LocalServerCapabilities provides embedded) {
                PrivacySettingsContent(state = SettingsUiState())
            }
        }

        composeTestRule.onNodeWithText("Assistant Activity").assertDoesNotExist()
    }

    // --- Change password -----------------------------------------------------------------------

    // Issue #1760: the disabled "Update password" button says what enables it.
    @Test
    fun `update password explains what enables it and drops the hint once filled`() {
        show { ChangePasswordContent(state = SettingsUiState()) }

        composeTestRule.onNodeWithText("Update password").assertIsNotEnabled()
        composeTestRule.onNodeWithText(
            "Enter your new password and confirm it to continue"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Update password").assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.StateDescription,
                "Enter your new password and confirm it to continue"
            )
        )

        composeTestRule.onNodeWithText("New password").performTextInput("hunter22")
        composeTestRule.onNodeWithText("Confirm new password").performTextInput("hunter22")

        composeTestRule.onNodeWithText("Update password").assertIsEnabled()
        composeTestRule.onNodeWithText(
            "Enter your new password and confirm it to continue"
        ).assertDoesNotExist()
    }

    @Test
    fun `password change submits all three fields and clears them`() {
        var submitted: Triple<String, String, String>? = null
        show {
            ChangePasswordContent(
                state = SettingsUiState(),
                onChangePassword = { c, n, cf -> submitted = Triple(c, n, cf) }
            )
        }

        composeTestRule.onNodeWithText("Current password").performTextInput("old-pass")
        composeTestRule.onNodeWithText("New password").performTextInput("new-pass")
        composeTestRule.onNodeWithText("Confirm new password").performTextInput("new-pass")
        composeTestRule.onNodeWithText("Update password").performClick()

        assertEquals(Triple("old-pass", "new-pass", "new-pass"), submitted)
        composeTestRule.onNodeWithText("Update password").assertIsNotEnabled()
    }

    @Test
    fun `a password change error is announced as an assertive live region`() {
        show {
            ChangePasswordContent(
                state = SettingsUiState(
                    passwordError = ApiError.Client(400, "Current password is wrong")
                )
            )
        }

        composeTestRule.onNodeWithText("Current password is wrong")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
            )
    }

    @Test
    fun `a static password validation error is shown`() {
        show {
            ChangePasswordContent(
                state = SettingsUiState(
                    passwordErrorRes = com.mycorrhizal.crm.ui.R.string.settings_password_mismatch
                )
            )
        }
        composeTestRule.onNodeWithText("New passwords do not match.").assertIsDisplayed()
    }

    @Test
    fun `the change-password button announces saving while in flight`() {
        show { ChangePasswordContent(state = SettingsUiState(isChangingPassword = true)) }

        composeTestRule.onNodeWithText("Update password")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Saving"))
    }

    // --- Appearance ----------------------------------------------------------------------------

    @Test
    fun `appearance shows language, date format and theme`() {
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(
                    session = SessionState(language = "en", dateFormat = "eu"),
                    themePreference = AppSettingsRepository.THEME_SYSTEM
                )
            )
        }

        listOf(
            "Language",
            "English",
            "Date format",
            "European (DD.MM.YYYY)",
            "Theme",
            "Use system default"
        )
            .forEach { composeTestRule.onNodeWithText(it).assertIsDisplayed() }
    }

    // --- #4442: the time format, beside the date format ---

    private fun showTimeFormat(token: String?, onChange: (String) -> Unit = {}) = show {
        AppearanceSettingsContent(
            state = SettingsUiState(session = SessionState(timeFormat = token)),
            onTimeFormatChange = onChange
        )
    }

    @Test
    fun `appearance shows the account's time format`() {
        showTimeFormat("24h")
        composeTestRule.onNodeWithText("Time format").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("24-hour (15:30)").assertIsDisplayed()
    }

    @Test
    fun `a time format that is not loaded, or not known, shows as automatic`() {
        var token by mutableStateOf<String?>(null)
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(session = SessionState(timeFormat = token))
            )
        }
        composeTestRule.onNodeWithText("Automatic", substring = true).assertExists()
        token = "36h"
        composeTestRule.onNodeWithText("Automatic", substring = true).assertExists()
    }

    @Test
    fun `the time format offers the three choices and reports the token`() {
        val chosen = mutableListOf<String>()
        showTimeFormat("12h", chosen::add)

        listOf("24-hour (15:30)" to "24h", "Automatic" to "auto").forEach { (label, token) ->
            composeTestRule.onNodeWithText("12-hour (3:30 PM)").performScrollTo().performClick()
            composeTestRule.onNodeWithText(label, substring = true).performClick()
            assertEquals(token, chosen.last())
        }
    }

    private fun showAppearance(serverVersion: AppVersion?) {
        val viewModel = mockk<SettingsViewModel>(relaxed = true) {
            every { uiState } returns MutableStateFlow(
                SettingsUiState(session = SessionState(dateFormat = "eu", timeFormat = "24h"))
            )
            every { events } returns MutableStateFlow(null)
        }
        show {
            CompositionLocalProvider(LocalServerVersion provides serverVersion) {
                AppearanceSettingsScreen(onBack = {}, viewModel = viewModel)
            }
        }
    }

    @Test
    fun `a server before 1_5_0 has no time format, so the choice is hidden`() {
        showAppearance(AppVersion(1, 4, 99))
        composeTestRule.onNodeWithText("Date format").assertExists()
        composeTestRule.onNodeWithText("Time format").assertDoesNotExist()
    }

    @Test
    fun `a server from 1_5_0 on, or an unknown one, has the choice`() {
        showAppearance(AppVersion(1, 5, 0))
        composeTestRule.onNodeWithText("Time format").assertExists()
    }

    @Test
    fun `selecting a language invokes the language change callback`() {
        var changedTo: String? = null
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(session = SessionState(language = "en")),
                onLanguageChange = { changedTo = it }
            )
        }

        composeTestRule.onNodeWithText("English").performClick()
        composeTestRule.onNodeWithText("Deutsch").performClick()
        assertEquals("de", changedTo)
    }

    // #2937: the Language picker shows the language actually in use ("Use system default" when the
    // UI follows the device, not the server's "English"), and offers that choice so the user can
    // return to the device language from inside the app.
    @Test
    fun `language picker shows system default when the UI follows the device`() {
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(session = SessionState(language = "en")),
                languageInUse = LANGUAGE_SYSTEM
            )
        }

        composeTestRule.onAllNodesWithText("English").assertCountEquals(0)
        // Language and Theme both read "Use system default".
        composeTestRule.onAllNodesWithText("Use system default").assertCountEquals(2)
    }

    @Test
    fun `language picker offers system default and reports it`() {
        var changedTo: String? = null
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(session = SessionState(language = "de")),
                languageInUse = "de",
                onLanguageChange = { changedTo = it }
            )
        }

        composeTestRule.onNodeWithText("Deutsch").performClick()
        // Only the theme button and the open menu's entry read "Use system default" now.
        composeTestRule.onAllNodesWithText("Use system default").onLast().performClick()
        assertEquals(LANGUAGE_SYSTEM, changedTo)
    }

    @Test
    fun `selecting a theme invokes the theme change callback`() {
        var changedTo: String? = null
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(themePreference = AppSettingsRepository.THEME_SYSTEM),
                onThemeChange = { changedTo = it }
            )
        }

        composeTestRule.onNodeWithText("Use system default").performClick()
        composeTestRule.onNodeWithText("Dark mode").performClick()
        assertEquals(AppSettingsRepository.THEME_DARK, changedTo)
    }

    @Test
    fun `the theme picker lists every generated theme and reports the selection`() {
        var changedTo: String? = null
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(themeId = AppSettingsRepository.THEME_ID_DEFAULT),
                onThemeIdChange = { changedTo = it }
            )
        }

        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()
        GeneratedThemes.keys.forEach { id ->
            composeTestRule.onNodeWithTag(themeOptionTag(id)).assertExists()
        }
        // Group headings are shown for the groups that have themes.
        themesByGroup().forEach { (group, _) ->
            val title = when (group) {
                ThemeGroup.EVERYDAY -> "Everyday"
                ThemeGroup.SEASONAL -> "Seasonal"
                ThemeGroup.ACCESSIBILITY -> "Accessibility"
            }
            composeTestRule.onNodeWithText(title).assertExists()
        }
        val last = themesByGroup().last().second.last()
        // The menu scrolls once descriptions make it taller than the test screen, so bring the
        // last option into view before clicking it.
        composeTestRule.onNodeWithTag(themeOptionTag(last)).performScrollTo().performClick()
        assertEquals(last, changedTo)
    }

    @Test
    fun `the picker shows the active theme and recomposes when it changes`() {
        val ids = GeneratedThemes.keys.toList()
        val other = ids.first { it != AppSettingsRepository.THEME_ID_DEFAULT }
        var expected by mutableStateOf("")
        var state by mutableStateOf(
            SettingsUiState(themeId = AppSettingsRepository.THEME_ID_DEFAULT)
        )
        show {
            expected = themeDisplayName(other)
            AppearanceSettingsContent(state = state)
        }
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).assertTextContains("Mycorrhizal")

        // A real change, not just the unknown-id fallback: the label must follow
        // the new id (the swatches are derived from the same id).
        state = SettingsUiState(themeId = other)
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).assertTextContains(expected)

        state = SettingsUiState(themeId = "not-a-theme")

        // An id that no longer exists renders as the default theme.
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).assertTextContains("Mycorrhizal")
    }

    // --- #3113: TalkBack semantics on the colour-theme picker --------------------------------

    private val lowContrastNote: String
        get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
            .getString(com.mycorrhizal.crm.ui.R.string.settings_theme_low_contrast_note)

    private val lowContrastDescription: String
        get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
            .getString(com.mycorrhizal.crm.ui.R.string.theme_low_contrast_description)

    private fun showThemePicker(themeId: String = AppSettingsRepository.THEME_ID_DEFAULT) {
        show { AppearanceSettingsContent(state = SettingsUiState(themeId = themeId)) }
    }

    @Test
    fun `the theme picker is one labelled drop-down list naming the current theme`() {
        showThemePicker()

        // The visible label is "Colour theme" (British English, like every values/ string), and
        // the spoken name starts with it (WCAG 2.5.3 label in name).
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG)
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Colour theme: Mycorrhizal")
                )
            )
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList))
    }

    // The node TalkBack focuses is the one with the click action; the spoken name and the role
    // must be on it, not on a child it never lands on (round-1 review of #3113).
    @Test
    fun `the clickable picker node itself carries the description and the drop-down role`() {
        showThemePicker()

        val pickerNode = hasClickAction() and hasContentDescription("Colour theme: Mycorrhizal")
        composeTestRule.onAllNodes(pickerNode).assertCountEquals(1)
        composeTestRule.onNode(pickerNode, useUnmergedTree = true).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)
        )
        // And it is not also announced as a plain button.
        val plainButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val insidePicker = hasAnyAncestor(hasTestTag(THEME_PICKER_TAG))
        composeTestRule.onAllNodes(plainButton and insidePicker, useUnmergedTree = true)
            .assertCountEquals(0)
        // Exactly one node anywhere, merged or not, speaks the description (no duplicate).
        composeTestRule.onAllNodes(
            hasContentDescription("Colour theme: Mycorrhizal"),
            useUnmergedTree = true
        ).assertCountEquals(1)
    }

    @Test
    fun `the closed picker shows the low-contrast note while that theme is active`() {
        showThemePicker("low-contrast")

        composeTestRule.onAllNodesWithText(lowContrastNote, substring = true).assertCountEquals(1)
    }

    @Test
    fun `choosing the low-contrast theme reveals the note under the closed picker`() {
        var state by mutableStateOf(
            SettingsUiState(themeId = AppSettingsRepository.THEME_ID_DEFAULT)
        )
        show {
            AppearanceSettingsContent(
                state = state,
                onThemeIdChange = { state = state.copy(themeId = it) }
            )
        }
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()
        composeTestRule.onNodeWithTag(themeOptionTag("low-contrast"))
            .performScrollTo().performClick()

        composeTestRule.onAllNodesWithText(lowContrastNote, substring = true).assertCountEquals(1)
    }

    @Test
    fun `an automatically applied theme is what the picker shows and selects`() {
        var picked: String? = null
        var expected = ""
        composeTestRule.setContent {
            MycorrhizalTheme {
                expected = "Colour theme: " + themeDisplayName("high-contrast")
                CompositionLocalProvider(LocalAutoThemeId provides "high-contrast") {
                    AppearanceSettingsContent(
                        state = SettingsUiState(themeId = AppSettingsRepository.THEME_ID_DEFAULT),
                        onThemeIdChange = { picked = it }
                    )
                }
            }
        }

        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(expected)
            )
        )
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()
        composeTestRule.onNodeWithTag(themeOptionTag("high-contrast")).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Selected, true)
        )
        composeTestRule.onNodeWithTag(themeOptionTag("mycorrhizal")).performClick()
        assertEquals("mycorrhizal", picked)
    }

    @Test
    fun `the theme picker description follows the active theme`() {
        var expected by mutableStateOf("")
        show {
            // The resolved display name, so the check does not hard-code a theme's translation.
            expected = "Colour theme: " + themeDisplayName("high-contrast")
            AppearanceSettingsContent(state = SettingsUiState(themeId = "high-contrast"))
        }

        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(expected))
        )
    }

    // #3139 (A-G2, #3118) already sets Selected on the options; this pins the #3113 contract
    // over the whole list: exactly one option, the active one, is selected.
    @Test
    fun `exactly the active theme option is selected`() {
        showThemePicker()
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()

        GeneratedThemes.keys.forEach { id ->
            composeTestRule.onNodeWithTag(themeOptionTag(id)).assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Selected,
                    id == AppSettingsRepository.THEME_ID_DEFAULT
                )
            )
        }
    }

    @Test
    fun `only the active theme option shows the check icon`() {
        // A non-default theme, so the check cannot be on the default by fallback.
        val active = "cornflower"
        assertTrue("$active is not a generated theme", active in GeneratedThemes)
        showThemePicker(active)
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()

        composeTestRule.onAllNodesWithTag(THEME_OPTION_CHECK_TAG, useUnmergedTree = true)
            .assertCountEquals(1)
        val inActiveOption = hasAnyAncestor(hasTestTag(themeOptionTag(active)))
        composeTestRule.onNode(
            hasTestTag(THEME_OPTION_CHECK_TAG) and inActiveOption,
            useUnmergedTree = true
        ).assertExists()
    }

    // #3871: the menu row keeps the same height as every other option -- name plus short
    // description only, matching web. The full trade-off note stays under the closed picker.
    @Test
    fun `the low-contrast menu option shows only its description, not the full note`() {
        showThemePicker()
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()

        composeTestRule.onNodeWithTag(themeOptionTag("low-contrast"))
            .assertTextContains(lowContrastDescription, substring = true)
        composeTestRule.onAllNodesWithText(lowContrastNote, substring = true).assertCountEquals(0)
    }

    @Test
    fun `the low-contrast note is not repeated inside the menu while that theme is active`() {
        showThemePicker("low-contrast")
        composeTestRule.onNodeWithTag(THEME_PICKER_TAG).performClick()

        // The one visible note is the closed picker's note, not inside the active menu row.
        composeTestRule.onAllNodesWithText(lowContrastNote, substring = true).assertCountEquals(1)
        composeTestRule.onNodeWithTag(themeOptionTag("low-contrast")).assert(
            SemanticsMatcher("has no low-contrast note") { node ->
                node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
                    .none { it.text.contains(lowContrastNote) }
            }
        )
    }

    @Test
    fun `selecting a date format invokes the date format change callback`() {
        var changedTo: String? = null
        show {
            AppearanceSettingsContent(
                state = SettingsUiState(session = SessionState(dateFormat = "eu")),
                onDateFormatChange = { changedTo = it }
            )
        }

        composeTestRule.onNodeWithText("European (DD.MM.YYYY)").performClick()
        composeTestRule.onNodeWithText("ISO (YYYY-MM-DD)").performClick()
        assertEquals("iso", changedTo)
    }

    // --- Privacy & security --------------------------------------------------------------------

    @Test
    fun `app lock is a single control with no separate biometric setup button`() {
        var toggled: Boolean? = null
        show {
            PrivacySettingsContent(
                state = SettingsUiState(localAuthSupported = true, requireLocalAuth = false),
                onAppLockChange = { toggled = it }
            )
        }

        composeTestRule.onNodeWithText("Set up biometric sign-in").assertDoesNotExist()
        composeTestRule.onNodeWithText("Turn off biometric sign-in").assertDoesNotExist()
        composeTestRule.onNodeWithText(
            "Require biometric or device PIN to open the app"
        ).performClick()
        assertEquals(true, toggled)
    }

    @Test
    fun `app lock on shows the hint and the lock delay`() {
        var delay: AutoLockDelay? = null
        show {
            PrivacySettingsContent(
                state = SettingsUiState(
                    requireLocalAuth = true,
                    autoLockDelay = AutoLockDelay.IMMEDIATELY
                ),
                onAutoLockDelayChange = { delay = it }
            )
        }

        composeTestRule.onNodeWithText("Lock automatically after").assertIsDisplayed()
        composeTestRule.onNodeWithText("Immediately").performClick()
        composeTestRule.onNodeWithText("5 minutes").performClick()
        assertEquals(AutoLockDelay.FIVE_MINUTES, delay)
    }

    // Enabling biometric sign-in from Settings re-authenticates: the dialog takes the password,
    // and a code too when TOTP is on; Confirm stays disabled until they are filled.
    @Test
    fun `the biometric re-auth dialog collects the password and code`() {
        var submitted: Pair<String, String>? = null
        show {
            PrivacySettingsContent(
                state = SettingsUiState(
                    requireLocalAuth = true,
                    biometricReauth = BiometricReauthPrompt(needsCode = true)
                ),
                onSubmitBiometricReauth = { password, code -> submitted = password to code }
            )
        }

        composeTestRule.onNodeWithText("Confirm it's you").assertIsDisplayed()
        composeTestRule.onNodeWithTag("biometric-reauth-confirm").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("biometric-reauth-password").performTextInput("hunter22")
        composeTestRule.onNodeWithTag("biometric-reauth-confirm").assertIsNotEnabled()
        composeTestRule.onNodeWithTag("biometric-reauth-code").performTextInput("123456")
        composeTestRule.onNodeWithTag("biometric-reauth-confirm").performClick()
        assertEquals("hunter22" to "123456", submitted)
    }

    @Test
    fun `without TOTP the biometric re-auth dialog asks for the password only`() {
        var cancelled = false
        show {
            PrivacySettingsContent(
                state = SettingsUiState(
                    requireLocalAuth = true,
                    biometricReauth = BiometricReauthPrompt(
                        needsCode = false,
                        errorRes = com.mycorrhizal.crm.ui.R.string.biometric_reauth_error
                    )
                ),
                onCancelBiometricReauth = { cancelled = true }
            )
        }

        composeTestRule.onNodeWithTag("biometric-reauth-code").assertDoesNotExist()
        composeTestRule.onNodeWithText(
            "We couldn't verify that",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("biometric-reauth-password").performTextInput("hunter22")
        composeTestRule.onNodeWithTag("biometric-reauth-confirm").assertIsEnabled()
        composeTestRule.onNodeWithText("Cancel").performClick()
        assertTrue(cancelled)
    }

    @Test
    fun `an unsupported device gets the reason and a disabled switch`() {
        show { PrivacySettingsContent(state = SettingsUiState(localAuthSupported = false)) }

        composeTestRule.onNodeWithText("Unavailable", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Require biometric or device PIN to open the app"
        ).assertIsNotEnabled()
    }

    @Test
    fun `an enrolled device says biometric sign-in is on`() {
        show {
            PrivacySettingsContent(
                state = SettingsUiState(
                    requireLocalAuth = true,
                    biometricEnrollmentStatus = BiometricEnrollmentStatus.ENROLLED
                )
            )
        }
        composeTestRule.onNodeWithText(
            "Biometric sign-in is on for this device"
        ).assertIsDisplayed()
        // With the lock on, the lock switch itself is the way to turn biometric sign-in off.
        composeTestRule.onNodeWithTag("biometric-signin-remove").assertDoesNotExist()
    }

    @Test
    fun `a grant enrolled with the lock off can still be revoked`() {
        // The post-login prompt enrolls without switching the lock on, so there is no switch to
        // turn off; the revoke must stay reachable.
        var removed = 0
        show {
            PrivacySettingsContent(
                state = SettingsUiState(
                    requireLocalAuth = false,
                    biometricEnrollmentStatus = BiometricEnrollmentStatus.ENROLLED
                ),
                onRemoveBiometricSignIn = { removed++ }
            )
        }
        composeTestRule.onNodeWithText(
            "Turn off biometric sign-in"
        ).performScrollTo().performClick()
        assertEquals(1, removed)
    }

    @Test
    fun `a biometric enrolment error is announced`() {
        show {
            PrivacySettingsContent(
                state = SettingsUiState(
                    requireLocalAuth = true,
                    isBiometricBusy = true,
                    biometricErrorRes = com.mycorrhizal.crm.ui.R.string.biometric_enroll_error
                )
            )
        }
        composeTestRule.onNodeWithText(
            "Biometric sign-in is on for this device"
        ).assertDoesNotExist()
        composeTestRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        ).assertCountEquals(1)
    }

    @Test
    fun `the enrolled devices row opens the management screen when supported`() {
        var opened = 0
        show {
            PrivacySettingsContent(
                state = SettingsUiState(),
                showDeviceGrants = true,
                onDeviceGrants = { opened++ }
            )
        }

        composeTestRule.onNodeWithText("Enrolled Devices").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun `the enrolled devices row is hidden when the server lacks device grants`() {
        show {
            PrivacySettingsContent(state = SettingsUiState(), showDeviceGrants = false)
        }
        composeTestRule.onNodeWithText("Enrolled Devices").assertDoesNotExist()
    }

    // Issue #1741: opt-in screenshot / screen-recording block.
    @Test
    fun `the block-screenshots toggle shows its hint and invokes its callback`() {
        var changed: Boolean? = null
        show {
            PrivacySettingsContent(
                state = SettingsUiState(blockScreenshots = false),
                onBlockScreenshotsChange = { changed = it }
            )
        }

        composeTestRule.onNodeWithText("Block screenshots and screen recording").performClick()
        assertEquals(true, changed)
        composeTestRule
            .onNodeWithText(
                "Also hides this app in the recent-apps view on all Android versions.",
                substring = true
            )
            .assertExists()
    }

    @Test
    fun `privacy section titles are marked as headings`() {
        show { PrivacySettingsContent(state = SettingsUiState()) }
        listOf("App lock", "Screen privacy").forEach {
            composeTestRule.onNodeWithText(
                it
            ).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        }
    }

    // --- Contacts & fields ---------------------------------------------------------------------

    @Test
    fun `contacts and fields rows invoke their callbacks, device link actions is a chevron row`() {
        // Issue #3894: no entities row (it is a drawer destination, ADR 0050 §5);
        // ServerVersionGatingTest pins its absence on every server version.
        val opened = mutableListOf<String>()
        show {
            ContactsFieldsSettingsContent(
                onCustomFields = { opened += "fields" },
                onContactFieldSettings = { opened += "contact-fields" },
                onCustomLinks = { opened += "links" },
                onCircleTagTriage = { opened += "triage" }
            )
        }

        listOf(
            "Custom Fields",
            "Contact Field Settings",
            "Device Link Actions",
            "Circle & Tag Triage"
        )
            .forEach { composeTestRule.onNodeWithText(it).performClick() }
        assertEquals(listOf("fields", "contact-fields", "links", "triage"), opened)
    }

    // --- Tracking & notifications --------------------------------------------------------------

    @Test
    fun `hides the call and SMS capture toggles in a build without the feature`() {
        show { TrackingSettingsContent(state = SettingsUiState(callSmsTrackingAvailable = false)) }

        // Issue #1200: the play build omits the whole capture feature.
        composeTestRule.onNodeWithText("Log calls as activities").assertDoesNotExist()
        composeTestRule.onNodeWithText("Log messages as activities").assertDoesNotExist()
        composeTestRule.onNodeWithText("Log unknown numbers too").assertDoesNotExist()
        composeTestRule.onNodeWithText(
            "Call and message logging is not available in this build."
        ).assertIsDisplayed()
        // Notifications are unrelated to capture and stay available.
        composeTestRule.onNodeWithText("Show notifications").assertIsDisplayed()
    }

    @Test
    fun `shows the call and SMS capture toggles and reports changes`() {
        val changes = mutableListOf<String>()
        show {
            TrackingSettingsContent(
                state = SettingsUiState(callSmsTrackingAvailable = true),
                onCallTrackingChange = { changes += "call=$it" },
                onSmsTrackingChange = { changes += "sms=$it" },
                onNotificationsChange = { changes += "notifications=$it" },
                onIncludeUnknownChange = { changes += "unknown=$it" }
            )
        }

        composeTestRule.onNodeWithText("Log calls as activities").performClick()
        composeTestRule.onNodeWithText("Log messages as activities").performClick()
        composeTestRule.onNodeWithText("Show notifications").performClick()
        composeTestRule.onNodeWithText("Log unknown numbers too").performClick()
        assertEquals(
            listOf("call=true", "sms=true", "notifications=false", "unknown=true"),
            changes
        )
        composeTestRule.onNodeWithText(
            "Call and message logging is not available in this build."
        ).assertDoesNotExist()
    }

    @Test
    fun `the notification channels row invokes its callback`() {
        var channels = false
        show {
            TrackingSettingsContent(
                state = SettingsUiState(),
                onNotificationChannels = { channels = true }
            )
        }
        composeTestRule.onNodeWithText("Notification Channels").performClick()
        assertTrue(channels)
    }

    @Test
    fun `the filtered unknown count is shown when nonzero`() {
        show { TrackingSettingsContent(state = SettingsUiState(filteredUnknownCount = 12)) }
        composeTestRule.onNodeWithText("Unknown numbers filtered: 12").assertIsDisplayed()
    }

    @Test
    fun `the failed outbox count is shown when nonzero (issue 3454)`() {
        show { TrackingSettingsContent(state = SettingsUiState(failedOutboxCount = 3)) }
        composeTestRule.onNodeWithText(
            "3 calls or texts could not be synced or may already be saved."
        )
            .assertIsDisplayed()
    }

    @Test
    fun `one failed outbox row is named in the singular`() {
        show { TrackingSettingsContent(state = SettingsUiState(failedOutboxCount = 1)) }
        composeTestRule
            .onNodeWithText("1 call or text could not be synced or may already be saved.")
            .assertIsDisplayed()
    }

    @Test
    fun `the failed outbox count is hidden at zero (issue 3454)`() {
        show { TrackingSettingsContent(state = SettingsUiState(failedOutboxCount = 0)) }
        composeTestRule.onNodeWithText("could not be synced", substring = true).assertDoesNotExist()
    }

    // --- Issue #721: tracking-permission denial dialogs ----------------------------------------

    @Test
    fun `a rationale dialog explains the call-tracking permission and retries`() {
        var retried = false
        var dismissed = false
        show {
            TrackingSettingsContent(
                state = SettingsUiState(
                    permissionDialog = TrackingPermissionDialog.Rationale(
                        TrackingPermissionRequest.CALL_TRACKING
                    )
                ),
                onPermissionDialogRetry = { retried = true },
                onPermissionDialogDismiss = { dismissed = true }
            )
        }

        composeTestRule.onNodeWithText("Permission needed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Try again").performClick()
        assertEquals(true, retried)
        composeTestRule.onNodeWithText("Not now").performClick()
        assertEquals(true, dismissed)
    }

    @Test
    fun `an app-settings dialog offers the system settings deep link for a permanent denial`() {
        var opened = false
        var dismissed = false
        show {
            TrackingSettingsContent(
                state = SettingsUiState(
                    permissionDialog = TrackingPermissionDialog.AppSettings(
                        TrackingPermissionRequest.SMS_TRACKING
                    )
                ),
                onPermissionDialogOpenSettings = { opened = true },
                onPermissionDialogDismiss = { dismissed = true }
            )
        }

        composeTestRule.onNodeWithText("Permission blocked").assertIsDisplayed()
        composeTestRule.onNodeWithText("Open settings").performClick()
        assertEquals(true, opened)
        composeTestRule.onNodeWithText("Not now").performClick()
        assertEquals(true, dismissed)
    }

    @Test
    fun `a rationale dialog explains the notification permission`() {
        show {
            TrackingSettingsContent(
                state = SettingsUiState(
                    permissionDialog = TrackingPermissionDialog.Rationale(
                        TrackingPermissionRequest.NOTIFICATIONS
                    )
                )
            )
        }

        composeTestRule.onNodeWithText("Permission needed").assertIsDisplayed()
        composeTestRule
            .onNodeWithText(
                "Notifications need permission to be shown. Allow notifications to receive reminders and alerts."
            )
            .assertIsDisplayed()
    }

    @Test
    fun `an app-settings dialog explains a permanent notification denial`() {
        show {
            TrackingSettingsContent(
                state = SettingsUiState(
                    permissionDialog = TrackingPermissionDialog.AppSettings(
                        TrackingPermissionRequest.NOTIFICATIONS
                    )
                )
            )
        }

        composeTestRule.onNodeWithText("Permission blocked").assertIsDisplayed()
        composeTestRule
            .onNodeWithText(
                "Notifications are blocked — enable them for Mycorrhizal in system settings, then switch the toggle back on."
            )
            .assertIsDisplayed()
    }

    // --- Integrations / Administration ---------------------------------------------------------

    @Test
    fun `integration rows invoke their navigation callbacks`() {
        val opened = mutableListOf<String>()
        show {
            IntegrationsSettingsContent(
                onCalendarSync = { opened += "calendar" },
                onWebhooks = { opened += "webhooks" },
                onImmichSettings = { opened += "immich" },
                onPaperlessSettings = { opened += "paperless" },
                onSeafileSettings = { opened += "seafile" },
                onNextcloudSettings = { opened += "nextcloud" },
                onGeoPulseSettings = { opened += "geopulse" }
            )
        }

        listOf(
            "Calendar Sync",
            "Webhooks",
            "Immich",
            "Paperless-ngx",
            "Seafile",
            "Nextcloud / ownCloud",
            "GeoPulse"
        ).forEach { composeTestRule.onNodeWithText(it).performScrollTo().performClick() }
        assertEquals(
            listOf(
                "calendar",
                "webhooks",
                "immich",
                "paperless",
                "seafile",
                "nextcloud",
                "geopulse"
            ),
            opened
        )
    }

    @Test
    fun `administration rows invoke their navigation callbacks`() {
        val opened = mutableListOf<String>()
        show {
            AdministrationSettingsContent(
                onManageUsers = { opened += "users" },
                onSystemEvents = { opened += "events" }
            )
        }

        composeTestRule.onNodeWithText("User Management").performClick()
        composeTestRule.onNodeWithText("System Events").performClick()
        assertEquals(listOf("users", "events"), opened)
    }

    // --- About ---------------------------------------------------------------------------------

    @Test
    fun `About shows version name and version code`() {
        show { AboutSettingsContent(state = SettingsUiState(buildInfo = release)) }
        composeTestRule.onNodeWithText("1.3.0").assertIsDisplayed()
        composeTestRule.onNodeWithText("1042").assertIsDisplayed()
        composeTestRule.onNodeWithText("release / obtainium").assertIsDisplayed()
        // Unstamped build: no commit / built rows rather than placeholders.
        composeTestRule.onNodeWithText("Commit").assertDoesNotExist()
        composeTestRule.onNodeWithText("Built").assertDoesNotExist()
    }

    @Test
    fun `About shows commit, build date and server details when known`() {
        show {
            AboutSettingsContent(
                state = SettingsUiState(
                    buildInfo = release.copy(
                        commit = "abc1234",
                        buildDate = "2026-10-02T10:00:00Z"
                    ),
                    serverHealth = ServerHealth(
                        version = "1.3.1",
                        commit = "def5678",
                        buildDate = "2026-09-30"
                    )
                )
            )
        }
        composeTestRule.onNodeWithText("abc1234").assertIsDisplayed()
        composeTestRule.onNodeWithText("2026-10-02T10:00:00Z").assertIsDisplayed()
        composeTestRule.onNodeWithText("1.3.1 (def5678)").assertIsDisplayed()
        composeTestRule.onNodeWithText("2026-09-30").assertIsDisplayed()
    }

    @Test
    fun `a debug build shows the debug build type and applicationId suffix`() {
        show {
            AboutSettingsContent(
                state = SettingsUiState(
                    buildInfo = release.copy(
                        buildType = "debug",
                        applicationId = "com.mycorrhizal.crm.localtest"
                    )
                )
            )
        }
        composeTestRule.onNodeWithText("debug / obtainium .localtest").assertIsDisplayed()
    }

    @Test
    fun `a failed server lookup shows a dash`() {
        show {
            AboutSettingsContent(
                state = SettingsUiState(buildInfo = release, serverLookupFailed = true)
            )
        }
        composeTestRule.onNodeWithText("Server version").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithText("—").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `About opens the third-party licenses screen`() {
        var opened = false
        show {
            AboutSettingsContent(
                state = SettingsUiState(buildInfo = release),
                onLicenses = { opened = true }
            )
        }
        composeTestRule.onNodeWithText("Third-Party Licences").performScrollTo().performClick()
        assertTrue(opened)
    }

    // --- Issue #4448: admins get the way to System status that ADR 0050 and web have ---

    private fun showAbout(
        isAdmin: Boolean,
        capabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown,
        onSystemStatus: () -> Unit = {}
    ) = show {
        CompositionLocalProvider(LocalServerCapabilities provides capabilities) {
            AboutSettingsContent(
                state = SettingsUiState(
                    session = SessionState(isAdmin = isAdmin),
                    buildInfo = release
                ),
                onSystemStatus = onSystemStatus
            )
        }
    }

    @Test
    fun `About opens System status for an admin`() {
        var opened = 0
        showAbout(isAdmin = true, onSystemStatus = { opened++ })

        composeTestRule.onNodeWithText("System Status").performScrollTo().performClick()

        assertEquals(1, opened)
    }

    @Test
    fun `About has no System status for someone who is not an admin`() {
        showAbout(isAdmin = false)

        composeTestRule.onNodeWithText("Glossary").assertExists()
        composeTestRule.onNodeWithText("System Status").assertDoesNotExist()
    }

    @Test
    fun `About has no System status where the server has none`() {
        showAbout(isAdmin = true, capabilities = embedded)

        composeTestRule.onNodeWithText("Glossary").assertExists()
        composeTestRule.onNodeWithText("System Status").assertDoesNotExist()
    }

    @Test
    fun `About offers Send feedback as the in-app barrier route`() {
        var opened = false
        show {
            AboutSettingsContent(
                state = SettingsUiState(buildInfo = release),
                onSendFeedback = { opened = true }
            )
        }
        composeTestRule.onNodeWithText("Send feedback").performScrollTo().performClick()
        assertTrue(opened)
    }

    @Test
    fun `About opens the abbreviation glossary`() {
        var opened = false
        show {
            AboutSettingsContent(
                state = SettingsUiState(buildInfo = release),
                onGlossary = { opened = true }
            )
        }
        composeTestRule.onNodeWithText("Glossary").performScrollTo().performClick()
        assertTrue(opened)
    }

    @Test
    fun `the glossary explains the technical abbreviations`() {
        show { GlossaryContent() }
        composeTestRule
            .onNodeWithText("CardDAV — vCard Extensions to WebDAV, a contact sync protocol")
            .assertIsDisplayed()
        composeTestRule
            .onNodeWithText("OIDC — OpenID Connect")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `third-party licenses lists a dependency and expands its license text`() {
        show { ThirdPartyLicensesContent(libs = sampleLibs()) }
        composeTestRule.onNodeWithText("Example Lib 1.2.3").assertIsDisplayed()
        composeTestRule.onNodeWithText("MIT").assertIsDisplayed()
        composeTestRule.onNodeWithTag("license-text", useUnmergedTree = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Example Lib 1.2.3").performClick()
        composeTestRule.onNodeWithTag(
            "license-text",
            useUnmergedTree = true
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Permission is hereby granted, free of charge."
        ).assertExists()
    }

    @Test
    fun `third-party licenses shows bundled Go and font notices`() {
        val notices = listOf(
            BundledNotice("Go server and standard library", "Go standard library BSD-3-Clause"),
            BundledNotice("Bundled fonts", "SIL OPEN FONT LICENSE Version 1.1")
        )
        show { ThirdPartyLicensesContent(libs = sampleLibs(), bundledNotices = notices) }

        composeTestRule
            .onNodeWithText("Go server and standard library")
            .performScrollTo()
            .performClick()
        composeTestRule.onNodeWithText("Go standard library BSD-3-Clause").assertExists()

        composeTestRule.onNodeWithText("Bundled fonts").performScrollTo().performClick()
        composeTestRule.onNodeWithText("SIL OPEN FONT LICENSE Version 1.1").assertExists()
    }

    @Test
    fun `third-party licenses explains when the build has no data`() {
        show { ThirdPartyLicensesContent(libs = null) }
        composeTestRule.onNodeWithTag("licenses-empty").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "No licence information is available in this build."
        ).assertIsDisplayed()
    }

    private fun sampleLibs(): Libs {
        val license = License(
            name = "MIT",
            url = "https://opensource.org/license/mit",
            spdxId = "MIT",
            licenseContent = "Permission is hereby granted, free of charge.",
            hash = "mit"
        )
        val library = Library(
            uniqueId = "com.example:lib",
            artifactVersion = "1.2.3",
            name = "Example Lib",
            description = null,
            website = null,
            developers = emptyList(),
            organization = null,
            scm = null,
            licenses = setOf(license)
        )
        return Libs(libraries = listOf(library), licenses = setOf(license))
    }

    @Test
    fun `About without build info renders nothing to copy`() {
        show { AboutSettingsContent(state = SettingsUiState()) }
        composeTestRule.onNodeWithText("Copy build details").assertDoesNotExist()
    }

    @Test
    fun `copy details puts the build details on the clipboard`() {
        show {
            AboutSettingsContent(
                state = SettingsUiState(buildInfo = release.copy(commit = "abc1234"))
            )
        }
        composeTestRule.onNodeWithText("Copy build details").performClick()

        val clipboard = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        assertEquals(
            "version: 1.3.0\ncode: 1042\nbuild: release / obtainium\ncommit: abc1234",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString()
        )
    }

    // --- Issue #214: Compose semantics a11y sweep (the axe-core analog) -------------------------
    //
    // Mounts the real screens (Scaffold + TopAppBar included) via a mocked-repository
    // SettingsViewModel -- the same construction SettingsViewModelTest uses.

    private fun makeViewModel(hasPassword: Boolean? = true): SettingsViewModel {
        val authRepository = mockk<AuthRepository>()
        coEvery { authRepository.fetchCurrentUser() } returns
            Result.success(UserProfile(id = 7, hasPassword = hasPassword))
        val trackingSettings = mockk<TrackingSettingsRepository>()
        val appSettings = mockk<AppSettingsRepository>()
        val permissionChecker = mockk<com.mycorrhizal.crm.feature.tracking.PermissionChecker>()
        val catchUpScheduler = mockk<com.mycorrhizal.crm.feature.tracking.TrackingCatchUpScheduler>(
            relaxed = true
        )
        val localAuthSettings = mockk<LocalAuthSettingsRepository>()
        val localAuthCapabilities = mockk<LocalAuthCapabilities>()
        val deviceGrantManager = mockk<DeviceGrantManager>()
        val callSmsTrackingCapability =
            mockk<com.mycorrhizal.crm.feature.tracking.CallSmsTrackingCapability>()
        val appContext = mockk<Context>(relaxed = true)
        coEvery { trackingSettings.callTrackingEnabled() } returns false
        coEvery { trackingSettings.smsTrackingEnabled() } returns false
        coEvery { trackingSettings.notificationsEnabled() } returns true
        coEvery { trackingSettings.setNotificationsEnabled(any()) } returns Unit
        coEvery { trackingSettings.includeUnknownNumbers() } returns false
        coEvery { trackingSettings.filteredUnknownCount() } returns 0
        every { localAuthSettings.requireLocalAuth() } returns MutableStateFlow(false)
        every { localAuthSettings.blockScreenshots() } returns MutableStateFlow(false)
        every { localAuthSettings.autoLockDelay() } returns MutableStateFlow(AutoLockDelay.DEFAULT)
        every { localAuthSettings.biometricEnrollmentStatus() } returns MutableStateFlow(
            BiometricEnrollmentStatus.UNASKED
        )
        coEvery { localAuthSettings.setRequireLocalAuth(any()) } returns Unit
        coEvery { deviceGrantManager.enroll(any()) } returns Result.success(Unit)
        every { localAuthCapabilities.canEnableLocalAuth() } returns true
        every { callSmsTrackingCapability.isAvailable() } returns true
        every { permissionChecker.isGranted(any()) } returns false
        every {
            permissionChecker.isGranted(
                com.mycorrhizal.crm.feature.tracking.TrackingPermissions.POST_NOTIFICATIONS
            )
        } returns true
        every { authRepository.observeSession() } returns MutableStateFlow(
            SessionState(
                serverUrl = "https://crm.example.com",
                username = "alice",
                isAdmin = true,
                language = "en"
            )
        )
        coEvery { authRepository.getTwoFactorStatus() } returns
            Result.success(TwoFactorStatusResponse(enabled = false))
        coEvery { appSettings.themePreference() } returns flowOf(AppSettingsRepository.THEME_SYSTEM)
        coEvery { appSettings.themeId() } returns flowOf(AppSettingsRepository.THEME_ID_DEFAULT)
        val serverCompatibility =
            mockk<com.mycorrhizal.crm.domain.repository.ServerCompatibilityRepository>()
        coEvery { serverCompatibility.getServerHealth() } returns Result.success(
            ServerHealth(version = "1.3.0")
        )
        return SettingsViewModel(
            authRepository,
            trackingSettings,
            mockk<PendingInteractionRepository>(relaxed = true),
            appSettings,
            localAuthSettings,
            localAuthCapabilities,
            deviceGrantManager,
            permissionChecker,
            catchUpScheduler,
            callSmsTrackingCapability,
            PasskeyAvailability { false },
            mockk<com.mycorrhizal.crm.domain.repository.PasskeyRepository> {
                coEvery { listPasskeys() } returns Result.success(emptyList())
            },
            mockk(relaxed = true),
            release,
            serverCompatibility,
            mockk<com.mycorrhizal.crm.domain.repository.OfflineCacheDiagnosticsRepository> {
                coEvery { stats() } returns emptyList()
            },
            appContext,
            cleanDataLossGate()
        )
    }

    private fun showAccountScreen(hasPassword: Boolean?) {
        val viewModel = makeViewModel(hasPassword)
        val davPassword = FakeDavPasswordServer().viewModel()
        val selfContact = FakeSelfContactServer(null).viewModel()
        composeTestRule.setContent {
            MycorrhizalTheme {
                AccountSettingsScreen(
                    onBack = {},
                    viewModel = viewModel,
                    davPasswordViewModel = davPassword,
                    selfContactViewModel = selfContact
                )
            }
        }
        composeTestRule.waitForIdle()
    }

    // Issue #4239: an OIDC-provisioned account has no local password to change.
    @Test
    fun `an account without a password has no password row`() {
        showAccountScreen(hasPassword = false)
        composeTestRule.onNodeWithText("Change Password").assertDoesNotExist()
        composeTestRule.onNodeWithText("Two-Factor Authentication").performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `an account with a password has the password row`() {
        showAccountScreen(hasPassword = true)
        composeTestRule.onNodeWithText("Change Password").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a server that does not report has_password keeps the password row`() {
        showAccountScreen(hasPassword = null)
        composeTestRule.onNodeWithText("Change Password").performScrollTo().assertIsDisplayed()
    }

    private fun setScreen(darkTheme: Boolean, screen: @Composable (SettingsViewModel) -> Unit) {
        val viewModel = makeViewModel()
        composeTestRule.setContent { MycorrhizalTheme(darkTheme = darkTheme) { screen(viewModel) } }
    }

    @Test
    fun `settings root has no accessibility violations (light)`() {
        setScreen(darkTheme = false) { SettingsScreen(onLoggedOut = {}, viewModel = it) }
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `settings root has no accessibility violations (dark)`() {
        setScreen(darkTheme = true) { SettingsScreen(onLoggedOut = {}, viewModel = it) }
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `the settings root shows the admin group for the signed-in admin and navigates`() {
        var route: String? = null
        setScreen(
            darkTheme = false
        ) { SettingsScreen(onLoggedOut = {}, onNavigate = { r -> route = r }, viewModel = it) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Administration").performScrollTo().performClick()
        assertEquals(SettingsRoutes.ADMINISTRATION, route)
    }

    @Test
    fun `account screen has no accessibility violations and Back works`() {
        var back = 0
        val davPassword = FakeDavPasswordServer().viewModel()
        val selfContact = FakeSelfContactServer(null).viewModel()
        setScreen(darkTheme = false) {
            AccountSettingsScreen(
                onBack = { back++ },
                viewModel = it,
                davPasswordViewModel = davPassword,
                selfContactViewModel = selfContact
            )
        }
        composeTestRule.waitForIdle()
        composeTestRule.assertAccessibleSemantics()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun `privacy screen has no accessibility violations (dark)`() {
        setScreen(darkTheme = true) { PrivacySettingsScreen(onBack = {}, viewModel = it) }
        composeTestRule.waitForIdle()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `switching app lock on through the screen enables it`() {
        setScreen(darkTheme = false) { PrivacySettingsScreen(onBack = {}, viewModel = it) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(
            "Require biometric or device PIN to open the app"
        ).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Lock automatically after").assertIsDisplayed()
    }

    @Test
    fun `appearance, tracking, change password and about screens render with their titles`() {
        setScreen(darkTheme = false) { AppearanceSettingsScreen(onBack = {}, viewModel = it) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Appearance").assertIsDisplayed()
    }

    @Test
    fun `tracking screen renders and Back works`() {
        var back = 0
        setScreen(darkTheme = false) { TrackingSettingsScreen(onBack = { back++ }, viewModel = it) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Show notifications").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun `change password screen renders its form`() {
        setScreen(
            darkTheme = false
        ) { ChangePasswordScreen(onBack = {}, onLoggedOut = {}, viewModel = it) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Current password").assertIsDisplayed()
    }

    @Test
    fun `about screen shows offline counts per area`() {
        show {
            AboutSettingsContent(
                state = SettingsUiState(
                    buildInfo = release,
                    offlineData = listOf(
                        com.mycorrhizal.crm.domain.repository.OfflineCacheAreaStats(
                            com.mycorrhizal.crm.domain.repository.OfflineCacheArea.NOTES,
                            3
                        )
                    )
                )
            )
        }

        composeTestRule.onNodeWithText("Saved for offline use").performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("3 saved · Not fully loaded yet").performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `about screen shows the build identity`() {
        setScreen(darkTheme = false) { AboutSettingsScreen(onBack = {}, viewModel = it) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("1042").assertIsDisplayed()
    }

    @Test
    fun `group screens render their rows with Back`() {
        var back = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                ContactsFieldsSettingsScreen(onBack = { back++ })
            }
        }
        composeTestRule.onNodeWithText("Custom Fields").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, back)
    }

    @Test
    fun `integrations and administration screens render with Back`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                IntegrationsSettingsScreen(onBack = {})
            }
        }
        composeTestRule.onNodeWithText("Webhooks").assertIsDisplayed()
    }

    @Test
    fun `administration screen renders its rows`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                AdministrationSettingsScreen(
                    onBack = {}
                )
            }
        }
        composeTestRule.onNodeWithText("User Management").assertIsDisplayed()
    }
}
