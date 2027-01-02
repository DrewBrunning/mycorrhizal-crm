package com.mycorrhizal.crm.feature.settings.screenshot

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.mycorrhizal.crm.feature.settings.AccountSettingsContent
import com.mycorrhizal.crm.feature.settings.BirthdayFilterContent
import com.mycorrhizal.crm.feature.settings.CalendarSyncContent
import com.mycorrhizal.crm.feature.settings.CardDavSyncScopeContent
import com.mycorrhizal.crm.feature.settings.DataContent
import com.mycorrhizal.crm.feature.settings.DeleteAccountContent
import com.mycorrhizal.crm.feature.settings.DeviceGrantsContent
import com.mycorrhizal.crm.feature.settings.FeedsContent
import com.mycorrhizal.crm.feature.settings.SessionsContent
import com.mycorrhizal.crm.feature.settings.SettingsScaffold
import com.mycorrhizal.crm.feature.settings.SystemStatusScreenContent
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.io.File
import java.util.Locale
import java.util.TimeZone
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #4462: visual-regression goldens for the v1.10 Android settings screens
 * and Data's unsent row.
 *
 * Each screen renders its stateless `*Content` composable from hand-built
 * fixtures in [V110SettingsScreenshotFixtures] across light/dark x font scale
 * 1.0/2.0 on a Pixel 7, plus light/1.0 goldens for error and empty states where
 * the screen has them (and Data with vs without the unsent row).
 *
 * Time zone and locale are pinned to UTC / `en-US` so formatted instants are
 * identical across developer machines and CI.
 *
 * Goldens live in `src/test/screenshots/`; regenerate them with
 * `./gradlew :feature:settings:recordRoborazziDebug`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class V110SettingsScreenshotTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var originalZone: TimeZone
    private lateinit var originalLocale: Locale

    @Before
    fun pinEnvironment() {
        originalZone = TimeZone.getDefault()
        originalLocale = Locale.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        Locale.setDefault(Locale.US)
    }

    @After
    fun restoreEnvironment() {
        TimeZone.setDefault(originalZone)
        Locale.setDefault(originalLocale)
    }

    // --- CardDavSyncScope ----------------------------------------------------

    @Test
    fun cardDavSyncScopeLight1() = capture("CardDavSyncScope_light_1.0.png", darkTheme = false) {
        CardDavSyncScopeContent(state = V110SettingsScreenshotFixtures.CARDDAV_SCOPE_LOADED)
    }

    @Test
    fun cardDavSyncScopeDark1() = capture("CardDavSyncScope_dark_1.0.png", darkTheme = true) {
        CardDavSyncScopeContent(state = V110SettingsScreenshotFixtures.CARDDAV_SCOPE_LOADED)
    }

    @Test
    fun cardDavSyncScopeLight2() =
        capture("CardDavSyncScope_light_2.0.png", darkTheme = false, fontScale = 2f) {
            CardDavSyncScopeContent(state = V110SettingsScreenshotFixtures.CARDDAV_SCOPE_LOADED)
        }

    @Test
    fun cardDavSyncScopeDark2() =
        capture("CardDavSyncScope_dark_2.0.png", darkTheme = true, fontScale = 2f) {
            CardDavSyncScopeContent(state = V110SettingsScreenshotFixtures.CARDDAV_SCOPE_LOADED)
        }

    @Test
    fun cardDavSyncScopeError() =
        capture("CardDavSyncScope_error_light_1.0.png", darkTheme = false) {
            CardDavSyncScopeContent(state = V110SettingsScreenshotFixtures.CARDDAV_SCOPE_ERROR)
        }

    @Test
    fun cardDavSyncScopeEmpty() =
        capture("CardDavSyncScope_empty_light_1.0.png", darkTheme = false) {
            CardDavSyncScopeContent(state = V110SettingsScreenshotFixtures.CARDDAV_SCOPE_EMPTY)
        }

    // --- ContactSync (Calendar & contact sync) -------------------------------

    @Test
    fun contactSyncLight1() = capture("ContactSync_light_1.0.png", darkTheme = false) {
        CalendarSyncContent(state = V110SettingsScreenshotFixtures.CONTACT_SYNC_LOADED)
    }

    @Test
    fun contactSyncDark1() = capture("ContactSync_dark_1.0.png", darkTheme = true) {
        CalendarSyncContent(state = V110SettingsScreenshotFixtures.CONTACT_SYNC_LOADED)
    }

    @Test
    fun contactSyncLight2() =
        capture("ContactSync_light_2.0.png", darkTheme = false, fontScale = 2f) {
            CalendarSyncContent(state = V110SettingsScreenshotFixtures.CONTACT_SYNC_LOADED)
        }

    @Test
    fun contactSyncDark2() = capture("ContactSync_dark_2.0.png", darkTheme = true, fontScale = 2f) {
        CalendarSyncContent(state = V110SettingsScreenshotFixtures.CONTACT_SYNC_LOADED)
    }

    @Test
    fun contactSyncError() = capture("ContactSync_error_light_1.0.png", darkTheme = false) {
        CalendarSyncContent(state = V110SettingsScreenshotFixtures.CONTACT_SYNC_ERROR)
    }

    @Test
    fun contactSyncEmpty() = capture("ContactSync_empty_light_1.0.png", darkTheme = false) {
        CalendarSyncContent(state = V110SettingsScreenshotFixtures.CONTACT_SYNC_EMPTY)
    }

    // --- Feeds ---------------------------------------------------------------

    @Test
    fun feedsLight1() = capture("Feeds_light_1.0.png", darkTheme = false) {
        FeedsContent(state = V110SettingsScreenshotFixtures.FEEDS_LOADED)
    }

    @Test
    fun feedsDark1() = capture("Feeds_dark_1.0.png", darkTheme = true) {
        FeedsContent(state = V110SettingsScreenshotFixtures.FEEDS_LOADED)
    }

    @Test
    fun feedsLight2() = capture("Feeds_light_2.0.png", darkTheme = false, fontScale = 2f) {
        FeedsContent(state = V110SettingsScreenshotFixtures.FEEDS_LOADED)
    }

    @Test
    fun feedsDark2() = capture("Feeds_dark_2.0.png", darkTheme = true, fontScale = 2f) {
        FeedsContent(state = V110SettingsScreenshotFixtures.FEEDS_LOADED)
    }

    @Test
    fun feedsError() = capture("Feeds_error_light_1.0.png", darkTheme = false) {
        FeedsContent(state = V110SettingsScreenshotFixtures.FEEDS_ERROR)
    }

    @Test
    fun feedsEmpty() = capture("Feeds_empty_light_1.0.png", darkTheme = false) {
        FeedsContent(state = V110SettingsScreenshotFixtures.FEEDS_EMPTY)
    }

    // --- SystemStatus --------------------------------------------------------

    @Test
    fun systemStatusLight1() = capture("SystemStatus_light_1.0.png", darkTheme = false) {
        SystemStatusScreenContent(state = V110SettingsScreenshotFixtures.SYSTEM_STATUS_LOADED)
    }

    @Test
    fun systemStatusDark1() = capture("SystemStatus_dark_1.0.png", darkTheme = true) {
        SystemStatusScreenContent(state = V110SettingsScreenshotFixtures.SYSTEM_STATUS_LOADED)
    }

    @Test
    fun systemStatusLight2() =
        capture("SystemStatus_light_2.0.png", darkTheme = false, fontScale = 2f) {
            SystemStatusScreenContent(state = V110SettingsScreenshotFixtures.SYSTEM_STATUS_LOADED)
        }

    @Test
    fun systemStatusDark2() =
        capture("SystemStatus_dark_2.0.png", darkTheme = true, fontScale = 2f) {
            SystemStatusScreenContent(state = V110SettingsScreenshotFixtures.SYSTEM_STATUS_LOADED)
        }

    @Test
    fun systemStatusError() = capture("SystemStatus_error_light_1.0.png", darkTheme = false) {
        SystemStatusScreenContent(state = V110SettingsScreenshotFixtures.SYSTEM_STATUS_ERROR)
    }

    // --- BirthdayFilter ------------------------------------------------------

    @Test
    fun birthdayFilterLight1() = capture("BirthdayFilter_light_1.0.png", darkTheme = false) {
        BirthdayFilterContent(state = V110SettingsScreenshotFixtures.BIRTHDAY_FILTER_LOADED)
    }

    @Test
    fun birthdayFilterDark1() = capture("BirthdayFilter_dark_1.0.png", darkTheme = true) {
        BirthdayFilterContent(state = V110SettingsScreenshotFixtures.BIRTHDAY_FILTER_LOADED)
    }

    @Test
    fun birthdayFilterLight2() =
        capture("BirthdayFilter_light_2.0.png", darkTheme = false, fontScale = 2f) {
            BirthdayFilterContent(state = V110SettingsScreenshotFixtures.BIRTHDAY_FILTER_LOADED)
        }

    @Test
    fun birthdayFilterDark2() =
        capture("BirthdayFilter_dark_2.0.png", darkTheme = true, fontScale = 2f) {
            BirthdayFilterContent(state = V110SettingsScreenshotFixtures.BIRTHDAY_FILTER_LOADED)
        }

    @Test
    fun birthdayFilterError() = capture("BirthdayFilter_error_light_1.0.png", darkTheme = false) {
        BirthdayFilterContent(state = V110SettingsScreenshotFixtures.BIRTHDAY_FILTER_ERROR)
    }

    @Test
    fun birthdayFilterEmpty() = capture("BirthdayFilter_empty_light_1.0.png", darkTheme = false) {
        BirthdayFilterContent(state = V110SettingsScreenshotFixtures.BIRTHDAY_FILTER_EMPTY)
    }

    // --- DeleteAccount -------------------------------------------------------

    @Test
    fun deleteAccountLight1() = capture("DeleteAccount_light_1.0.png", darkTheme = false) {
        DeleteAccountContent(state = V110SettingsScreenshotFixtures.DELETE_ACCOUNT_LOADED)
    }

    @Test
    fun deleteAccountDark1() = capture("DeleteAccount_dark_1.0.png", darkTheme = true) {
        DeleteAccountContent(state = V110SettingsScreenshotFixtures.DELETE_ACCOUNT_LOADED)
    }

    @Test
    fun deleteAccountLight2() =
        capture("DeleteAccount_light_2.0.png", darkTheme = false, fontScale = 2f) {
            DeleteAccountContent(state = V110SettingsScreenshotFixtures.DELETE_ACCOUNT_LOADED)
        }

    @Test
    fun deleteAccountDark2() =
        capture("DeleteAccount_dark_2.0.png", darkTheme = true, fontScale = 2f) {
            DeleteAccountContent(state = V110SettingsScreenshotFixtures.DELETE_ACCOUNT_LOADED)
        }

    @Test
    fun deleteAccountError() = capture("DeleteAccount_error_light_1.0.png", darkTheme = false) {
        DeleteAccountContent(state = V110SettingsScreenshotFixtures.DELETE_ACCOUNT_ERROR)
    }

    // --- Sessions ------------------------------------------------------------

    @Test
    fun sessionsLight1() = capture("Sessions_light_1.0.png", darkTheme = false) {
        SessionsContent(state = V110SettingsScreenshotFixtures.SESSIONS_LOADED)
    }

    @Test
    fun sessionsDark1() = capture("Sessions_dark_1.0.png", darkTheme = true) {
        SessionsContent(state = V110SettingsScreenshotFixtures.SESSIONS_LOADED)
    }

    @Test
    fun sessionsLight2() = capture("Sessions_light_2.0.png", darkTheme = false, fontScale = 2f) {
        SessionsContent(state = V110SettingsScreenshotFixtures.SESSIONS_LOADED)
    }

    @Test
    fun sessionsDark2() = capture("Sessions_dark_2.0.png", darkTheme = true, fontScale = 2f) {
        SessionsContent(state = V110SettingsScreenshotFixtures.SESSIONS_LOADED)
    }

    @Test
    fun sessionsError() = capture("Sessions_error_light_1.0.png", darkTheme = false) {
        SessionsContent(state = V110SettingsScreenshotFixtures.SESSIONS_ERROR)
    }

    @Test
    fun sessionsEmpty() = capture("Sessions_empty_light_1.0.png", darkTheme = false) {
        SessionsContent(state = V110SettingsScreenshotFixtures.SESSIONS_EMPTY)
    }

    // --- DeviceGrants --------------------------------------------------------

    @Test
    fun deviceGrantsLight1() = capture("DeviceGrants_light_1.0.png", darkTheme = false) {
        DeviceGrantsContent(state = V110SettingsScreenshotFixtures.DEVICE_GRANTS_LOADED)
    }

    @Test
    fun deviceGrantsDark1() = capture("DeviceGrants_dark_1.0.png", darkTheme = true) {
        DeviceGrantsContent(state = V110SettingsScreenshotFixtures.DEVICE_GRANTS_LOADED)
    }

    @Test
    fun deviceGrantsLight2() =
        capture("DeviceGrants_light_2.0.png", darkTheme = false, fontScale = 2f) {
            DeviceGrantsContent(state = V110SettingsScreenshotFixtures.DEVICE_GRANTS_LOADED)
        }

    @Test
    fun deviceGrantsDark2() =
        capture("DeviceGrants_dark_2.0.png", darkTheme = true, fontScale = 2f) {
            DeviceGrantsContent(state = V110SettingsScreenshotFixtures.DEVICE_GRANTS_LOADED)
        }

    @Test
    fun deviceGrantsError() = capture("DeviceGrants_error_light_1.0.png", darkTheme = false) {
        DeviceGrantsContent(state = V110SettingsScreenshotFixtures.DEVICE_GRANTS_ERROR)
    }

    @Test
    fun deviceGrantsEmpty() = capture("DeviceGrants_empty_light_1.0.png", darkTheme = false) {
        DeviceGrantsContent(state = V110SettingsScreenshotFixtures.DEVICE_GRANTS_EMPTY)
    }

    // --- SelfContact (Account settings with Your contact section) ------------

    @Test
    fun selfContactLight1() = capture("SelfContact_light_1.0.png", darkTheme = false) {
        SettingsScaffold(title = stringResource(R.string.settings_group_account), onBack = {}) {
            AccountSettingsContent(
                state = V110SettingsScreenshotFixtures.ACCOUNT_SETTINGS_STATE,
                selfContactState = V110SettingsScreenshotFixtures.SELF_CONTACT_LOADED,
                modifier = it
            )
        }
    }

    @Test
    fun selfContactDark1() = capture("SelfContact_dark_1.0.png", darkTheme = true) {
        SettingsScaffold(title = stringResource(R.string.settings_group_account), onBack = {}) {
            AccountSettingsContent(
                state = V110SettingsScreenshotFixtures.ACCOUNT_SETTINGS_STATE,
                selfContactState = V110SettingsScreenshotFixtures.SELF_CONTACT_LOADED,
                modifier = it
            )
        }
    }

    @Test
    fun selfContactLight2() =
        capture("SelfContact_light_2.0.png", darkTheme = false, fontScale = 2f) {
            SettingsScaffold(title = stringResource(R.string.settings_group_account), onBack = {}) {
                AccountSettingsContent(
                    state = V110SettingsScreenshotFixtures.ACCOUNT_SETTINGS_STATE,
                    selfContactState = V110SettingsScreenshotFixtures.SELF_CONTACT_LOADED,
                    modifier = it
                )
            }
        }

    @Test
    fun selfContactDark2() = capture("SelfContact_dark_2.0.png", darkTheme = true, fontScale = 2f) {
        SettingsScaffold(title = stringResource(R.string.settings_group_account), onBack = {}) {
            AccountSettingsContent(
                state = V110SettingsScreenshotFixtures.ACCOUNT_SETTINGS_STATE,
                selfContactState = V110SettingsScreenshotFixtures.SELF_CONTACT_LOADED,
                modifier = it
            )
        }
    }

    @Test
    fun selfContactError() = capture("SelfContact_error_light_1.0.png", darkTheme = false) {
        SettingsScaffold(title = stringResource(R.string.settings_group_account), onBack = {}) {
            AccountSettingsContent(
                state = V110SettingsScreenshotFixtures.ACCOUNT_SETTINGS_STATE,
                selfContactState = V110SettingsScreenshotFixtures.SELF_CONTACT_ERROR,
                modifier = it
            )
        }
    }

    @Test
    fun selfContactEmpty() = capture("SelfContact_empty_light_1.0.png", darkTheme = false) {
        SettingsScaffold(title = stringResource(R.string.settings_group_account), onBack = {}) {
            AccountSettingsContent(
                state = V110SettingsScreenshotFixtures.ACCOUNT_SETTINGS_STATE,
                selfContactState = V110SettingsScreenshotFixtures.SELF_CONTACT_EMPTY,
                modifier = it
            )
        }
    }

    // --- Data (with and without unsent row) ----------------------------------

    @Test
    fun dataLight1() = capture("Data_light_1.0.png", darkTheme = false) {
        DataContent(state = V110SettingsScreenshotFixtures.DATA_WITH_UNSENT)
    }

    @Test
    fun dataDark1() = capture("Data_dark_1.0.png", darkTheme = true) {
        DataContent(state = V110SettingsScreenshotFixtures.DATA_WITH_UNSENT)
    }

    @Test
    fun dataLight2() = capture("Data_light_2.0.png", darkTheme = false, fontScale = 2f) {
        DataContent(state = V110SettingsScreenshotFixtures.DATA_WITH_UNSENT)
    }

    @Test
    fun dataDark2() = capture("Data_dark_2.0.png", darkTheme = true, fontScale = 2f) {
        DataContent(state = V110SettingsScreenshotFixtures.DATA_WITH_UNSENT)
    }

    @Test
    fun dataWithoutUnsent() = capture("Data_without_unsent_light_1.0.png", darkTheme = false) {
        DataContent(state = V110SettingsScreenshotFixtures.DATA_WITHOUT_UNSENT)
    }

    private fun capture(
        goldenName: String,
        darkTheme: Boolean,
        fontScale: Float = 1f,
        content: @Composable () -> Unit
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        composeTestRule.setContent {
            MycorrhizalTheme(darkTheme = darkTheme) {
                content()
            }
        }
        composeTestRule.onRoot().captureRoboImage(File(OUTPUT_DIR, goldenName))
    }

    private companion object {
        val OUTPUT_DIR = File("src/test/screenshots")
    }
}
