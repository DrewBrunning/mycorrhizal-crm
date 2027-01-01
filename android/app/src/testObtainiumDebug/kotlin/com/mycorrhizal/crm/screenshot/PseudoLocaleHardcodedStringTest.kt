package com.mycorrhizal.crm.screenshot

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Issue #2535: the hardcoded-string half of the pseudo-locale pass.
 *
 * Android's en-XA pseudo-locale wraps every resource string in `[`…`]` (and
 * lengthens/accentuates it). So under `en-XA`, any visible text that is *not*
 * bracketed bypassed `stringResource()` — unless it is user-entered fixture
 * data, which is listed narrowly in [PseudoLocaleFixtures]. The assertion names
 * the offending string so a failure is actionable.
 *
 * This lives in `:app`'s `testObtainiumDebug` variant source set for the same
 * reason as [PseudoLocaleScreenshotTest]: only the app's link step generates
 * `en-rXA`; in a library module the qualifier would resolve to plain English
 * and the check would pass without exercising anything. Obtainium is the
 * superset flavor and the resources are debug-only, so it runs there alone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = PSEUDO_LOCALE_QUALIFIERS)
class PseudoLocaleHardcodedStringTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var originalZone: TimeZone

    @Before
    fun pinTimeZone() {
        originalZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(originalZone)
    }

    @Test
    fun loginHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "Login",
        userContent = PseudoLocaleFixtures.LOGIN_USER_CONTENT
    ) { PseudoLoginScreen() }

    @Test
    fun contactListHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "ContactList",
        userContent = PseudoLocaleFixtures.CONTACT_LIST_USER_CONTENT
    ) { PseudoContactListScreen() }

    @Test
    fun contactDetailHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "ContactDetail",
        userContent = PseudoLocaleFixtures.CONTACT_DETAIL_USER_CONTENT
    ) { PseudoContactDetailScreen() }

    @Test
    fun settingsHaveNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "Settings",
        userContent = PseudoLocaleFixtures.SETTINGS_USER_CONTENT
    ) { PseudoSettingsScreen() }

    @Test
    fun cardDavSyncScopeHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "CardDavSyncScope",
        userContent = PseudoLocaleV110Fixtures.CARDDAV_SCOPE_USER_CONTENT
    ) { PseudoCardDavSyncScopeScreen() }

    @Test
    fun contactSyncHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "ContactSync",
        userContent = PseudoLocaleV110Fixtures.CONTACT_SYNC_USER_CONTENT
    ) { PseudoContactSyncScreen() }

    @Test
    fun feedsHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "Feeds",
        userContent = PseudoLocaleV110Fixtures.FEEDS_USER_CONTENT
    ) { PseudoFeedsScreen() }

    @Test
    fun systemStatusHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "SystemStatus",
        userContent = PseudoLocaleV110Fixtures.SYSTEM_STATUS_USER_CONTENT
    ) { PseudoSystemStatusScreen() }

    @Test
    fun birthdayFilterHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "BirthdayFilter",
        userContent = PseudoLocaleV110Fixtures.BIRTHDAY_FILTER_USER_CONTENT
    ) { PseudoBirthdayFilterScreen() }

    @Test
    fun deleteAccountHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "DeleteAccount",
        userContent = PseudoLocaleV110Fixtures.DELETE_ACCOUNT_USER_CONTENT
    ) { PseudoDeleteAccountScreen() }

    @Test
    fun sessionsHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "Sessions",
        userContent = PseudoLocaleV110Fixtures.SESSIONS_USER_CONTENT
    ) { PseudoSessionsScreen() }

    @Test
    fun deviceGrantsHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "DeviceGrants",
        userContent = PseudoLocaleV110Fixtures.DEVICE_GRANTS_USER_CONTENT
    ) { PseudoDeviceGrantsScreen() }

    @Test
    fun selfContactHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "SelfContact",
        userContent = PseudoLocaleV110Fixtures.SELF_CONTACT_USER_CONTENT
    ) { PseudoSelfContactScreen() }

    @Test
    fun dataHasNoHardcodedStrings() = assertOnlyLocalizedText(
        screen = "Data",
        userContent = PseudoLocaleV110Fixtures.DATA_USER_CONTENT
    ) { PseudoDataScreen() }

    /**
     * Walks the unmerged semantics tree and asserts every [SemanticsProperties.Text]
     * value is either en-XA-bracketed or one of [userContent]'s user-data entries.
     */
    private fun assertOnlyLocalizedText(
        screen: String,
        userContent: Set<String>,
        content: @Composable () -> Unit
    ) {
        composeTestRule.setContent { content() }
        val visibleTexts = composeTestRule.onAllNodes(
            SemanticsMatcher("has visible Text semantics") { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.isNotEmpty() == true
            },
            useUnmergedTree = true
        ).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        val offenders = visibleTexts.filterNot { text ->
            text.hasOnlyLocalizedTextAndUserContent(userContent)
        }

        // Guard against a silent no-op: an empty/unreadable tree, or an en-XA
        // resource table that fell back to English, would otherwise pass.
        assertTrue(
            "No Text semantics were found on $screen; the sweep did not render " +
                "anything (or read the wrong tree).",
            visibleTexts.isNotEmpty()
        )
        assertTrue(
            "No en-XA bracketed text was found on $screen; the pseudo locale did " +
                "not resolve (is isPseudoLocalesEnabled still true on :app debug?).",
            visibleTexts.any { it.isPseudoLocalized() }
        )

        assertTrue(
            "Hardcoded string(s) rendered under en-XA on $screen: " +
                offenders.joinToString { "'$it'" } +
                ". Move UI copy to a string resource in " +
                "android/core/ui/src/main/res/values*/strings.xml; only fixture " +
                "user content may be allowlisted in PseudoLocaleFixtures.",
            offenders.isEmpty()
        )
    }

    private fun String.isPseudoLocalized(): Boolean = startsWith("[") && endsWith("]")

    /**
     * Accepts a node whose text is fully pseudo-localized, purely allowlisted
     * fixture user content, or a concatenation of pseudo-localized resource
     * segments with allowlisted fixture data (e.g. `"[Last active] 22.12.2026"`).
     * Any hardcoded English word outside `[`…`]` still fails because the
     * stripped remainder will not match [userContent].
     */
    private fun String.hasOnlyLocalizedTextAndUserContent(userContent: Set<String>): Boolean {
        if (isPseudoLocalized() || this in userContent) return true
        val stripped = PSEUDO_SEGMENT.replace(this, "").trim()
        return stripped.isNotEmpty() && stripped in userContent
    }

    private companion object {
        val PSEUDO_SEGMENT = Regex("""\[[^\[\]]+]""")
    }
}
