package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.NotificationSettingsRepository
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.NotificationChannelHealth
import com.mycorrhizal.crm.model.network.NotificationConfig
import com.mycorrhizal.crm.model.network.NotificationConfigInput
import com.mycorrhizal.crm.model.network.NotificationDeviceHealth
import com.mycorrhizal.crm.model.network.NotificationHealth
import com.mycorrhizal.crm.model.network.NotificationReasonParams
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationChannelsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `shows both channel sections with their url fields`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(isLoading = false, configLoaded = true),
                    onNtfyUrlChange = {},
                    onNtfyTopicChange = {},
                    onNotifyNtfyChange = {},
                    onGotifyUrlChange = {},
                    onGotifyTokenChange = {},
                    onNotifyGotifyChange = {},
                    onTest = {},
                    onSave = {}
                )
            }
        }

        composeTestRule.onNodeWithText("ntfy").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Gotify").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("ntfy server URL").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Gotify server URL").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("App token").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `shows the stored-token hint when a token is already configured`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        gotifyHasToken = true
                    ),
                    onNtfyUrlChange = {},
                    onNtfyTopicChange = {},
                    onNotifyNtfyChange = {},
                    onGotifyUrlChange = {},
                    onGotifyTokenChange = {},
                    onNotifyGotifyChange = {},
                    onTest = {},
                    onSave = {}
                )
            }
        }

        composeTestRule.onNodeWithText(
            "A token is already stored. Leave the field empty to keep it."
        )
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `token hint asks for the token again when the url differs from the saved one`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        ntfyUrl = "https://new.example",
                        ntfySavedUrl = "https://old.example",
                        ntfyHasToken = true,
                        gotifyUrl = "http://new-gotify:8080",
                        gotifySavedUrl = "http://gotify:8080",
                        gotifyHasToken = true
                    )
                )
            }
        }

        composeTestRule.onAllNodesWithText(
            "The server URL changed. Re-enter the token when saving."
        ).assertCountEquals(2)
        composeTestRule.onAllNodesWithText(
            "A token is already stored. Leave the field empty to keep it."
        ).assertCountEquals(0)
    }

    @Test
    fun `shows a test failure distinctly`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        testResult = mapOf(
                            "ntfy" to NotificationTestOutcome(
                                ok = false,
                                reason = "not_configured"
                            )
                        )
                    ),
                    onNtfyUrlChange = {},
                    onNtfyTopicChange = {},
                    onNotifyNtfyChange = {},
                    onGotifyUrlChange = {},
                    onGotifyTokenChange = {},
                    onNotifyGotifyChange = {},
                    onTest = {},
                    onSave = {}
                )
            }
        }

        composeTestRule.onNodeWithText(
            "Test failed: the channel is not fully configured"
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a test failure with no detail shows a translated fallback, not unknown (#2920)`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        testResult = mapOf(
                            "ntfy" to NotificationTestOutcome(
                                ok = false,
                                reason = null
                            )
                        )
                    ),
                    onNtfyUrlChange = {},
                    onNtfyTopicChange = {},
                    onNotifyNtfyChange = {},
                    onGotifyUrlChange = {},
                    onGotifyTokenChange = {},
                    onNotifyGotifyChange = {},
                    onTest = {},
                    onSave = {}
                )
            }
        }

        composeTestRule.onNodeWithText(
            "Test failed: an unexpected error"
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `ntfy enable switch is named by its label and toggles on tap`() {
        var value: Boolean? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        notifyNtfy = false
                    ),
                    onNtfyUrlChange = {},
                    onNtfyTopicChange = {},
                    onNotifyNtfyChange = { value = it },
                    onGotifyUrlChange = {},
                    onGotifyTokenChange = {},
                    onNotifyGotifyChange = {},
                    onTest = {},
                    onSave = {}
                )
            }
        }

        // #199: Modifier.toggleable on the row merges the label into the
        // switch's own accessible name, so the label text is directly
        // toggleable -- TalkBack no longer announces an unnamed switch.
        composeTestRule.onNodeWithText("Send reminders via ntfy")
            .performScrollTo()
            .assertIsToggleable()
            .assertIsOff()
            .performClick()
        assertEquals(true, value)
    }

    @Test
    fun `save error is announced as an assertive live region`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        saveError = ApiError.Client(400, "Could not save")
                    ),
                    onNtfyUrlChange = {},
                    onNtfyTopicChange = {},
                    onNotifyNtfyChange = {},
                    onGotifyUrlChange = {},
                    onGotifyTokenChange = {},
                    onNotifyGotifyChange = {},
                    onTest = {},
                    onSave = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Could not save")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
            )
    }

    private fun tokenReentryError(field: String) = ApiError.Client(
        400,
        "Invalid value for field '$field'",
        reason = ErrorReason(
            ErrorReasonCode.INTEGRATION_PASSWORD_REENTRY_REQUIRED,
            emptyMap()
        ),
        details = mapOf("field" to field)
    )

    @Test
    fun `gotify token reentry error is attached to the token field, visible, focused and announced`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        gotifyHasToken = true,
                        gotifyUrl = "https://other.example",
                        gotifySavedUrl = "https://gotify.example",
                        saveError = tokenReentryError("gotify_token")
                    )
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("re-enter the token when changing the server")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
            )
        composeTestRule.onNodeWithText("App token")
            .assertIsDisplayed()
            .assertIsFocused()
        composeTestRule.onAllNodesWithText("re-enter the password when changing the server")
            .assertCountEquals(0)
    }

    @Test
    fun `ntfy token reentry error is attached to the ntfy token field and focuses it`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        ntfyHasToken = true,
                        ntfyUrl = "https://other.example",
                        ntfySavedUrl = "https://ntfy.example",
                        saveError = tokenReentryError("ntfy_token")
                    )
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("re-enter the token when changing the server")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("ntfy access token")
            .assertIsDisplayed()
            .assertIsFocused()
    }

    private fun healthState(
        vararg channels: NotificationChannelHealth,
        reenabling: String? = null
    ) = NotificationChannelsUiState(
        isLoading = false,
        configLoaded = true,
        health = NotificationHealth(autoDisableEnabled = true, channels = channels.toList()),
        reenablingKey = reenabling
    )

    private fun setHealth(
        state: NotificationChannelsUiState,
        onReenable: (String, String?, Int?) -> Unit = { _, _, _ -> }
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(state = state, onReenable = onReenable)
            }
        }
    }

    @Test
    fun `no health section against a server without the endpoint`() {
        setHealth(NotificationChannelsUiState(isLoading = false, configLoaded = true))
        composeTestRule.onAllNodesWithText("Delivery health").assertCountEquals(0)
    }

    @Test
    fun `a failing channel shows its count and translated reason without a re-enable`() {
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "ntfy",
                    state = "failing",
                    consecutiveFailures = 4,
                    lastFailureAt = "2026-12-02T06:00:00Z",
                    reason = "auth_rejected",
                    reasonParams = NotificationReasonParams(status = 401)
                )
            )
        )
        composeTestRule.onNodeWithText("Delivery health").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Failed deliveries in a row: 4",
            substring = true
        ).assertExists()
        composeTestRule.onNodeWithText(
            "rejected the credentials (HTTP 401)",
            substring = true
        ).assertExists()
        composeTestRule.onAllNodesWithText("Re-enable").assertCountEquals(0)
    }

    @Test
    fun `a disabled channel explains why and re-enable calls back`() {
        var called: Triple<String, String?, Int?>? = null
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "gotify",
                    state = "disabled",
                    consecutiveFailures = 10,
                    reason = "unreachable"
                )
            )
        ) { c, k, i -> called = Triple(c, k, i) }

        composeTestRule.onNodeWithText(
            "Turned off after repeated delivery failures",
            substring = true
        )
            .assertExists()
        composeTestRule.onNodeWithContentDescription(
            "Re-enable Gotify"
        ).performScrollTo().performClick()
        assertEquals(Triple("gotify", null, null), called)
    }

    @Test
    fun `the re-enable button is at least 48dp high`() {
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "ntfy",
                    state = "disabled",
                    reason = "rate_limited"
                )
            )
        )
        composeTestRule.onNodeWithContentDescription("Re-enable ntfy").performScrollTo()
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `a push device row re-enables that device and the row reads name and state together`() {
        var called: Triple<String, String?, Int?>? = null
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "push",
                    state = "failing",
                    consecutiveFailures = 10,
                    reason = "endpoint_not_found",
                    devices = listOf(
                        NotificationDeviceHealth(
                            kind = "web",
                            id = 7,
                            label = "Laptop",
                            state = "ok"
                        ),
                        NotificationDeviceHealth(
                            kind = "fcm",
                            id = 9,
                            state = "disabled",
                            consecutiveFailures = 10,
                            reason = "endpoint_not_found"
                        )
                    )
                )
            )
        ) { c, k, i -> called = Triple(c, k, i) }

        // The row text carries the name and state in one node (TalkBack reads them together).
        composeTestRule.onNodeWithText("Laptop: Working", useUnmergedTree = false).assertExists()
        composeTestRule.onNodeWithText(
            "Mobile device: Disabled",
            substring = true,
            useUnmergedTree = false
        )
            .assertExists()
        composeTestRule.onNodeWithContentDescription(
            "Re-enable Mobile device"
        ).performScrollTo().performClick()
        assertEquals(Triple("push", "fcm", 9), called)
    }

    @Test
    fun `an unlabelled web device row is labelled browser and re-enables with web kind`() {
        var called: Triple<String, String?, Int?>? = null
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "push",
                    state = "failing",
                    consecutiveFailures = 10,
                    reason = "endpoint_not_found",
                    devices = listOf(
                        NotificationDeviceHealth(
                            kind = "web",
                            id = 8,
                            state = "disabled",
                            consecutiveFailures = 10,
                            reason = "endpoint_not_found"
                        )
                    )
                )
            )
        ) { c, k, i -> called = Triple(c, k, i) }

        composeTestRule.onNodeWithText(
            "Browser: Disabled",
            substring = true,
            useUnmergedTree = false
        )
            .assertExists()
        composeTestRule.onNodeWithContentDescription(
            "Re-enable Browser"
        ).performScrollTo().performClick()
        assertEquals(Triple("push", "web", 8), called)
    }

    @Test
    fun `an apns push device row is labelled mobile and re-enables with apns kind`() {
        var called: Triple<String, String?, Int?>? = null
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "push",
                    state = "failing",
                    consecutiveFailures = 10,
                    reason = "endpoint_not_found",
                    devices = listOf(
                        NotificationDeviceHealth(
                            kind = "apns",
                            id = 11,
                            state = "disabled",
                            consecutiveFailures = 10,
                            reason = "endpoint_not_found"
                        )
                    )
                )
            )
        ) { c, k, i -> called = Triple(c, k, i) }

        composeTestRule.onNodeWithText(
            "Mobile device: Disabled",
            substring = true,
            useUnmergedTree = false
        )
            .assertExists()
        composeTestRule.onNodeWithContentDescription(
            "Re-enable Mobile device"
        ).performScrollTo().performClick()
        assertEquals(Triple("push", "apns", 11), called)
    }

    @Test
    fun `an unknown reason class and state from a newer server degrade gracefully`() {
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "ntfy",
                    state = "failing",
                    consecutiveFailures = 5,
                    reason = "brand_new"
                ),
                NotificationChannelHealth(channel = "gotify", state = "who_knows")
            )
        )
        composeTestRule.onNodeWithText("an unexpected error", substring = true).assertExists()
        composeTestRule.onNodeWithText("Gotify: Working", substring = true).assertExists()
    }

    @Test
    fun `email as the only channel shows the warning and the bounce note`() {
        setHealth(
            healthState(
                NotificationChannelHealth(
                    channel = "email",
                    state = "failing",
                    consecutiveFailures = 12,
                    reason = "provider_unavailable",
                    reasonParams = NotificationReasonParams(status = 503),
                    onlyEnabledChannel = true
                )
            )
        )
        composeTestRule.onNodeWithText(
            "Email is your only channel",
            substring = true
        ).assertExists()
        composeTestRule.onNodeWithText(
            "Bounce and complaint reports",
            substring = true
        ).assertExists()
    }

    @Test
    fun `a re-enable result is announced`() {
        setHealth(
            healthState(NotificationChannelHealth(channel = "ntfy", state = "ok")).copy(
                reenableOutcome = ReenableOutcome(key = "ntfy", ok = true)
            )
        )
        composeTestRule.onNodeWithText(
            "ntfy re-enabled and a test notification was sent."
        ).assertExists()
    }

    @Test
    fun `a failed re-enable test shows the translated reason and never raw error text`() {
        setHealth(
            healthState(NotificationChannelHealth(channel = "ntfy", state = "ok")).copy(
                reenableOutcome = ReenableOutcome(
                    key = "ntfy",
                    ok = false,
                    reason = "unreachable"
                )
            )
        )
        composeTestRule.onNodeWithText(
            "ntfy re-enabled, but the test failed: the service could not be reached"
        ).assertExists()
        composeTestRule.onAllNodesWithText("127.0.0.53", substring = true)
            .assertCountEquals(0)
    }

    @Test
    fun `a test failure with an HTTP status translates the reason with the status`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        testResult = mapOf(
                            "gotify" to NotificationTestOutcome(
                                ok = false,
                                reason = "auth_rejected",
                                reasonParams = NotificationReasonParams(status = 401)
                            )
                        )
                    ),
                    onNtfyUrlChange = {},
                    onNtfyTopicChange = {},
                    onNotifyNtfyChange = {},
                    onGotifyUrlChange = {},
                    onGotifyTokenChange = {},
                    onNotifyGotifyChange = {},
                    onTest = {},
                    onSave = {}
                )
            }
        }
        composeTestRule.onNodeWithText(
            "Test failed: the service rejected the credentials (HTTP 401)"
        ).performScrollTo().assertIsDisplayed()
    }

    // #4178
    @Test
    fun `a failed load shows Retry and no form, Save or Test`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        loadError = ApiError.Server(500, "boom")
                    )
                )
            }
        }

        composeTestRule.onNodeWithText("Retry").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Save notification settings").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Send test notification").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("ntfy server URL").assertCountEquals(0)
    }

    @Test
    fun `Retry reloads and delivery health stays visible while the config is unloaded`() {
        var retries = 0
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        loadError = ApiError.Server(500, "boom"),
                        health = NotificationHealth(autoDisableEnabled = true)
                    ),
                    onRetry = { retries++ }
                )
            }
        }

        composeTestRule.onNodeWithText("Delivery health").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").performScrollTo().performClick()
        assertEquals(1, retries)
    }

    @Test
    fun `a failed reload keeps the form and shows the error above it`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(
                    state = NotificationChannelsUiState(
                        isLoading = false,
                        configLoaded = true,
                        loadError = ApiError.Client(400, "Could not load")
                    )
                )
            }
        }

        composeTestRule.onNodeWithText("Could not load").assertIsDisplayed()
        composeTestRule.onNodeWithText("Save notification settings").performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun `Save and Test are disabled while saving`() {
        assertWritesDisabled(configured().copy(isSaving = true))
    }

    @Test
    fun `Save and Test are disabled while a test runs`() {
        assertWritesDisabled(configured().copy(testingChannel = "ntfy"))
    }

    private fun configured() = NotificationChannelsUiState(
        isLoading = false,
        configLoaded = true,
        notifyGotify = true,
        gotifyUrl = "http://gotify:8080",
        gotifyHasToken = true
    )

    private fun assertWritesDisabled(state: NotificationChannelsUiState) {
        composeTestRule.setContent {
            MycorrhizalTheme { NotificationChannelsContent(state = state) }
        }

        composeTestRule.onNodeWithText("Save notification settings").performScrollTo()
            .assertIsNotEnabled()
        // The idle channel's Test button (the running one reads "Testing…").
        composeTestRule.onAllNodesWithText("Send test notification").onLast()
            .performScrollTo().assertIsNotEnabled()
    }

    // --- Issue #4412: push reminders are switched on here ---

    private fun show(state: NotificationChannelsUiState, onPush: (Boolean) -> Unit = {}) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                NotificationChannelsContent(state = state, onNotifyPushChange = onPush)
            }
        }
    }

    @Test
    fun `4412 the push section says what it covers and its switch asks to turn push on`() {
        var asked: Boolean? = null
        show(configured().copy(notifyPush = false), onPush = { asked = it })

        composeTestRule.onNodeWithText("Push").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Applies to every browser and phone registered for push."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Send reminders by push")
            .performScrollTo().assertIsToggleable().assertIsOff().performClick()

        assertEquals(true, asked)
    }

    @Test
    fun `4412 the push switch shows that push is on`() {
        show(configured().copy(notifyPush = true))

        composeTestRule.onNodeWithText("Send reminders by push").performScrollTo().assertIsOn()
    }

    // The switch reaches the view model from the real screen, and Save sends it.
    @Test
    fun `4412 switching push on and saving sends it to the server`() {
        val repository = mockk<NotificationSettingsRepository>()
        val sent = slot<NotificationConfigInput>()
        coEvery { repository.health() } returns Result.failure(IllegalStateException("none"))
        coEvery { repository.config() } returns Result.success(NotificationConfig())
        coEvery { repository.save(capture(sent)) } returns
            Result.success(NotificationConfig(notifyPush = true))
        val viewModel = NotificationChannelsViewModel(repository)
        composeTestRule.setContent {
            MycorrhizalTheme { NotificationChannelsScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Send reminders by push")
            .performScrollTo().assertIsOff().performClick()
        composeTestRule.onNodeWithText("Save notification settings")
            .performScrollTo().performClick()
        composeTestRule.waitForIdle()

        assertEquals(true, sent.captured.notifyPush)
        composeTestRule.onNodeWithText("Send reminders by push").performScrollTo().assertIsOn()
    }

    // --- Issue #4450: private-address warning and the Gotify token ---

    private val warnings
        get() = composeTestRule.onAllNodesWithText("looks like a private address", substring = true)

    /** The Test buttons in screen order: ntfy, Gotify. */
    private fun testButton(index: Int) =
        composeTestRule.onAllNodesWithText("Send test notification")[index].performScrollTo()

    private val tokenNeeded
        get() = composeTestRule.onAllNodesWithText("Add an app token to send a test notification.")

    @Test
    fun `4450 a private ntfy address is warned about and still saves and tests`() {
        show(
            configured().copy(
                notifyNtfy = true,
                ntfyUrl = "http://192.168.1.5",
                ntfyTopic = "reminders"
            )
        )

        warnings.assertCountEquals(1)
        testButton(0).assertIsEnabled()
        composeTestRule.onNodeWithText("Save notification settings").performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun `4450 a private Gotify address is warned about and still saves and tests`() {
        show(configured().copy(gotifyUrl = "http://localhost:8080"))

        warnings.assertCountEquals(1)
        testButton(1).assertIsEnabled()
        composeTestRule.onNodeWithText("Save notification settings").performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun `4450 each private address has its own warning`() {
        show(configured().copy(ntfyUrl = "http://10.0.0.2", gotifyUrl = "http://10.0.0.3"))

        warnings.assertCountEquals(2)
    }

    @Test
    fun `4450 public addresses are not warned about`() {
        show(configured().copy(ntfyUrl = "https://ntfy.sh", gotifyUrl = "https://g.example.com"))

        warnings.assertCountEquals(0)
    }

    @Test
    fun `4450 Gotify cannot be tested without a token and says what is missing`() {
        show(configured().copy(gotifyHasToken = false, gotifyToken = ""))

        testButton(1).assertIsNotEnabled()
        tokenNeeded.assertCountEquals(1)
    }

    @Test
    fun `4450 Gotify can be tested with a typed token`() {
        show(configured().copy(gotifyHasToken = false, gotifyToken = "tok-123"))

        testButton(1).assertIsEnabled()
        tokenNeeded.assertCountEquals(0)
    }

    @Test
    fun `4450 a blank typed token does not count`() {
        show(configured().copy(gotifyHasToken = false, gotifyToken = "  "))

        testButton(1).assertIsNotEnabled()
    }

    @Test
    fun `4450 Gotify can be tested with a stored token`() {
        show(configured().copy(gotifyHasToken = true, gotifyToken = ""))

        testButton(1).assertIsEnabled()
        tokenNeeded.assertCountEquals(0)
    }

    @Test
    fun `4450 ntfy needs no token to be tested`() {
        show(
            configured().copy(
                notifyNtfy = true,
                ntfyUrl = "https://ntfy.sh",
                ntfyTopic = "reminders",
                ntfyHasToken = false
            )
        )

        testButton(0).assertIsEnabled()
    }

    // Issue #4605: the topic placeholder is translated.
    @Test
    @Config(qualifiers = "de")
    fun `the ntfy topic placeholder follows the language`() {
        show(configured().copy(ntfyTopic = ""))
        // The placeholder shows once the empty field has focus.
        composeTestRule.onNodeWithText("Thema").performScrollTo().performClick()
        composeTestRule.onNode(
            hasText("meine-erinnerungen", substring = true),
            useUnmergedTree = true
        ).assertExists()
    }
}
