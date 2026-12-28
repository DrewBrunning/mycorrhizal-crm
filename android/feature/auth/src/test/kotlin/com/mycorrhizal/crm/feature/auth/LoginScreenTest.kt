package com.mycorrhizal.crm.feature.auth

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mycorrhizal.crm.data.passkey.PasskeyIssue
import com.mycorrhizal.crm.data.passkey.SecondFactorPrompt
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.a11y.assertAccessibleSemantics
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LoginScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        uiState: LoginUiState = LoginUiState(),
        onServerUrlChange: (String) -> Unit = {},
        onModeChange: (LoginMode) -> Unit = {},
        onSubmit: (String, String, String, String) -> Unit = { _, _, _, _ -> },
        onTwoFactorSubmit: (String) -> Unit = {},
        onUsePasskey: () -> Unit = {},
        onUsePasswordlessPasskey: () -> Unit = {},
        onUseBiometric: () -> Unit = {},
        autoPromptBiometrics: Boolean = false,
        onBackToCredentials: () -> Unit = {},
        onSignInWithSso: (String) -> Unit = {},
        onRegisterClick: () -> Unit = {},
        onForgotPasswordClick: () -> Unit = {},
        localModeEnabled: Boolean = false,
        onUseLocalOnly: () -> Unit = {},
        onSelectServer: (String) -> Unit = {},
        onAddServer: () -> Unit = {},
        onForgetServer: (String) -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = uiState,
                    onServerUrlChange = onServerUrlChange,
                    onModeChange = onModeChange,
                    onSubmit = onSubmit,
                    onTwoFactorSubmit = onTwoFactorSubmit,
                    onUsePasskey = onUsePasskey,
                    onUsePasswordlessPasskey = onUsePasswordlessPasskey,
                    onUseBiometric = onUseBiometric,
                    autoPromptBiometrics = autoPromptBiometrics,
                    onBackToCredentials = onBackToCredentials,
                    onSignInWithSso = onSignInWithSso,
                    onRegisterClick = onRegisterClick,
                    onForgotPasswordClick = onForgotPasswordClick,
                    localModeEnabled = localModeEnabled,
                    onUseLocalOnly = onUseLocalOnly,
                    onSelectServer = onSelectServer,
                    onAddServer = onAddServer,
                    onForgetServer = onForgetServer
                )
            }
        }
    }

    // Issue #2106: the screen resolves the typed error at composition time.
    @Test
    @Config(qualifiers = "de")
    fun `a network failure is shown in German`() {
        setContent(uiState = LoginUiState(error = ApiError.Network(UnknownHostException())))
        composeTestRule.onNodeWithText("nicht erreichbar", substring = true)
            .assertIsDisplayed()
    }

    // --- Discussion #2355: login-screen alternatives ---

    @Test
    fun `an available passkey offers passwordless sign-in and invokes its action`() {
        var used = 0
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                passkeyAvailable = true
            ),
            onUsePasswordlessPasskey = { used++ }
        )
        composeTestRule.onNodeWithText("Sign in with a passkey")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, used)
    }

    @Test
    fun `an enrolled arrival prompts for biometrics once`() {
        var used = 0
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                biometricAvailable = true
            ),
            onUseBiometric = { used++ },
            autoPromptBiometrics = true
        )
        composeTestRule.waitForIdle()
        assertEquals(1, used)

        // A recomposition (the prompt was cancelled and left this screen up) must
        // not re-open the OS dialog in a loop; the explicit button remains.
        composeTestRule.waitForIdle()
        assertEquals(1, used)
        composeTestRule.onNodeWithText("Sign in with biometrics")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun `biometrics prompts when the enrollment check resolves after arrival`() {
        var used = 0
        var state by mutableStateOf(
            LoginUiState(serverUrl = "https://crm.example.com", biometricAvailable = false)
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = state,
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    onUseBiometric = { used++ },
                    autoPromptBiometrics = true
                )
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(0, used)

        state = state.copy(biometricAvailable = true)
        composeTestRule.waitForIdle()
        assertEquals(1, used)
    }

    @Test
    fun `a two-factor step never gets an automatic biometric prompt`() {
        var used = 0
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                biometricAvailable = true,
                twoFactorStep = true
            ),
            onUseBiometric = { used++ },
            autoPromptBiometrics = true
        )
        composeTestRule.waitForIdle()
        assertEquals(0, used)
    }

    @Test
    fun `an in-flight login never gets an automatic biometric prompt`() {
        var used = 0
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                biometricAvailable = true,
                isLoading = true
            ),
            onUseBiometric = { used++ },
            autoPromptBiometrics = true
        )
        composeTestRule.waitForIdle()
        assertEquals(0, used)
    }

    @Test
    fun `a cancelled automatic prompt is not re-opened by a later availability change`() {
        var used = 0
        var state by mutableStateOf(
            LoginUiState(serverUrl = "https://crm.example.com", biometricAvailable = true)
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = state,
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    onUseBiometric = { used++ },
                    autoPromptBiometrics = true
                )
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(1, used)

        state = state.copy(biometricAvailable = false)
        composeTestRule.waitForIdle()
        state = state.copy(biometricAvailable = true)
        composeTestRule.waitForIdle()
        assertEquals(1, used)
    }

    @Test
    fun `a stateless caller keeps biometrics click-only`() {
        var used = 0
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                biometricAvailable = true
            ),
            onUseBiometric = { used++ },
            autoPromptBiometrics = false
        )
        composeTestRule.waitForIdle()
        assertEquals(0, used)
    }

    @Test
    fun `an available device grant offers biometric sign-in and invokes its action`() {
        var used = 0
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                biometricAvailable = true
            ),
            onUseBiometric = { used++ }
        )
        composeTestRule.onNodeWithText("Sign in with biometrics")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, used)
    }

    @Test
    fun `the login alternatives are hidden when their gates are closed`() {
        setContent(uiState = LoginUiState(serverUrl = "https://crm.example.com"))
        composeTestRule.onNodeWithText("Sign in with a passkey").assertDoesNotExist()
        composeTestRule.onNodeWithText("Sign in with biometrics").assertDoesNotExist()
    }

    @Test
    fun `the login alternatives are not offered in api token mode`() {
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                mode = LoginMode.API_TOKEN,
                passkeyAvailable = true,
                biometricAvailable = true
            )
        )
        composeTestRule.onNodeWithText("Sign in with a passkey").assertDoesNotExist()
        composeTestRule.onNodeWithText("Sign in with biometrics").assertDoesNotExist()
    }

    @Test
    fun `renders server row and credential fields`() {
        setContent()
        composeTestRule.onNodeWithTag("login_server_row").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server").assertIsDisplayed()
        composeTestRule.onNodeWithText("Choose a server").assertIsDisplayed()
        composeTestRule.onNodeWithText("Username or email").performScrollTo().assertIsDisplayed()
        composeTestRule.onNode(
            hasText("Password") and hasSetTextAction()
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Sign in").performScrollTo().assertIsDisplayed()
    }

    // Issue #1760: a disabled control must say what enables it.
    @Test
    fun `sso is disabled and explains why until a server url is entered`() {
        setContent()
        composeTestRule.onNodeWithText("Sign in with SSO").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithText(
            "Enter a server URL to use SSO"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Sign in with SSO")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "Enter a server URL to use SSO"
                )
            )
    }

    // Issue #3747: a typed URL alone no longer enables SSO; the server must
    // advertise OIDC via /auth/oidc/config.
    @Test
    fun `a server without oidc disables sso and explains why`() {
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                ssoEnabled = false
            )
        )
        composeTestRule.onNodeWithText("Sign in with SSO").performScrollTo().assertIsNotEnabled()
        composeTestRule.onNodeWithText(
            "This server doesn't have single sign-on set up"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Sign in with SSO")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.StateDescription,
                    "This server doesn't have single sign-on set up"
                )
            )
        composeTestRule.onNodeWithText("Enter a server URL to use SSO").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "de")
    fun `the no-sso reason is shown in German`() {
        val reason = RuntimeEnvironment.getApplication()
            .getString(R.string.login_sso_not_configured_hint)
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                ssoEnabled = false
            )
        )
        composeTestRule.onNodeWithText(reason).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a server with oidc enabled enables sso and drops the hints`() {
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                ssoEnabled = true
            )
        )
        composeTestRule.onNodeWithText("Sign in with SSO").performScrollTo().assertIsEnabled()
        composeTestRule.onNodeWithText("Enter a server URL to use SSO").assertDoesNotExist()
        composeTestRule.onNodeWithText(
            "This server doesn't have single sign-on set up"
        ).assertDoesNotExist()
    }

    @Test
    fun `sso hands the typed server url to the callback`() {
        var ssoUrl: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = LoginUiState(
                        serverUrl = "https://crm.example.com",
                        ssoEnabled = true
                    ),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    onSignInWithSso = { ssoUrl = it }
                )
            }
        }
        composeTestRule.onNodeWithText("Sign in with SSO").performScrollTo().performClick()
        assertEquals("https://crm.example.com", ssoUrl)
    }

    // Issue #3747/#3866: the ViewModel hydrates the persisted server profile
    // asynchronously, so the active profile arrives in uiState AFTER the first
    // composition. The server row must pick it up.
    @Test
    fun `a remembered server arriving after first composition updates the server row`() {
        val uiState = mutableStateOf(LoginUiState())
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = uiState.value,
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        composeTestRule.onNodeWithTag("login_server_row")
            .assert(hasText("Choose a server"))

        uiState.value = LoginUiState(
            serverUrl = "https://crm.example.com",
            servers = listOf(
                RememberedServer(
                    "a",
                    "Home",
                    "crm.example.com",
                    "https://crm.example.com",
                    active = true
                )
            )
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("login_server_row").assert(hasText("Home"))
        composeTestRule.onNodeWithTag("login_server_row").assert(hasText("crm.example.com"))
    }

    @Test
    fun `api token mode swaps the credential field`() {
        var mode: LoginMode? = null
        setContent(onModeChange = { mode = it })
        composeTestRule.onNodeWithText("API token").performClick()
        assertEquals(LoginMode.API_TOKEN, mode)
    }

    @Test
    fun `submit passes the selected server and entered values to the callback`() {
        var captured: List<String>? = null
        setContent(
            uiState = LoginUiState(
                serverUrl = "https://crm.example.com",
                servers = listOf(
                    RememberedServer(
                        "a",
                        "Home",
                        "crm.example.com",
                        "https://crm.example.com",
                        active = true
                    )
                )
            ),
            onSubmit = { serverUrl, identifier, password, apiToken ->
                captured = listOf(serverUrl, identifier, password, apiToken)
            }
        )
        composeTestRule.onNodeWithText("Username or email").performTextInput("alice")
        composeTestRule.onNode(
            hasText("Password") and hasSetTextAction()
        ).performTextInput("secret")
        composeTestRule.onNodeWithText("Sign in").performScrollTo().performClick()

        assertEquals(listOf("https://crm.example.com", "alice", "secret", ""), captured)
    }

    // Password managers/Autofill match a field by its semantics ContentType,
    // not its label text -- a typo here (e.g. NewPassword instead of
    // Password, which tells the OS this is account *creation*) would compile
    // and pass every other test in this file, since none of them touch
    // semantics. This is what actually makes autofill work on this screen.
    //
    // The identifier field's ContentType is a *combined* one
    // (Username + EmailAddress) -- verified empirically that
    // androidx.compose.ui.autofill.ContentType's `+` result has no
    // equals()/hashCode() override, so two separately-constructed combined
    // values (this test's vs. LoginScreenContent's) are never
    // SemanticsMatcher.expectValue-equal even when built from the identical
    // expression. keyIsDefined is the strongest assertion actually available
    // for a combined ContentType; the single, non-combined Password field
    // doesn't have that limitation, so it gets the exact-value assertion.
    @Test
    fun `the identifier and password fields advertise their content type`() {
        setContent()

        composeTestRule.onNodeWithText("Username or email").performScrollTo()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentType))
        composeTestRule.onNode(hasText("Password") and hasSetTextAction()).performScrollTo()
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password)
            )
    }

    @Test
    fun `loading state hides the submit button`() {
        setContent(uiState = LoginUiState(isLoading = true))
        composeTestRule.onNodeWithText("Sign in").assertDoesNotExist()
    }

    // M26: the login screen links the register and forgot-password flows.
    @Test
    fun `register and forgot-password links are present and invoke their callbacks`() {
        var registered = false
        var forgot = false
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = LoginUiState(),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    onRegisterClick = { registered = true },
                    onForgotPasswordClick = { forgot = true }
                )
            }
        }

        composeTestRule.onNodeWithText("No account? Create one").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Forgot your password?").performScrollTo().performClick()

        assertEquals(true, registered)
        assertEquals(true, forgot)
    }

    // #203: the OIDC native-return failure (MainActivity) used to be a Toast
    // -- it's now injected as `oidcError` and shown through this screen's own
    // SnackbarHostState, same as the screen's own submit errors.
    @Test
    fun `an injected oidc error is shown via the snackbar`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = LoginUiState(),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    oidcError = "Single sign-on failed",
                    onOidcErrorShown = {}
                )
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Single sign-on failed").assertIsDisplayed()
    }

    @Test
    fun `the snackbar host is an assertive live region`() {
        setContent()

        // Not exercising assertIsDisplayed() -- an empty SnackbarHost with no
        // active message has zero visible size, which Compose UI testing
        // treats as "not displayed" even though the node (and its live
        // region) genuinely exists in the tree.
        composeTestRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        )
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
            )
    }

    @Test
    fun `the loading spinner announces itself while signing in`() {
        setContent(uiState = LoginUiState(isLoading = true))

        composeTestRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Saving"))
        )
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Saving")
                )
            )
    }

    // N8 (#814): a 2FA account moves the login form to the code-entry step.
    @Test
    fun `two-factor step shows the code prompt instead of the credentials form`() {
        setContent(uiState = LoginUiState(twoFactorStep = true, mode = LoginMode.PASSWORD))

        composeTestRule.onNodeWithText(
            "Two-Factor Authentication"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Enter the 6-digit code from your authenticator app, or one of your recovery codes."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Verification code").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Back to sign in").performScrollTo().assertIsDisplayed()

        // The credentials form is hidden while the code step is up.
        composeTestRule.onNodeWithTag("login_server_row").assertDoesNotExist()
        composeTestRule.onNodeWithText("Username or email").assertDoesNotExist()
        // No SSO/register links on the second step (web parity).
        composeTestRule.onNodeWithText("No account? Create one").assertDoesNotExist()
    }

    @Test
    fun `submitting a code on the two-factor step forwards the code`() {
        var submitted: String? = null
        setContent(
            uiState = LoginUiState(twoFactorStep = true, mode = LoginMode.PASSWORD),
            onTwoFactorSubmit = { submitted = it }
        )
        composeTestRule.onNodeWithText(
            "Verification code"
        ).performScrollTo().performTextInput("123456")
        composeTestRule.onNodeWithText("Sign in").performScrollTo().performClick()

        assertEquals("123456", submitted)
    }

    // Issue #1293: passkey-only account on a build/server without the ceremony.
    @Test
    fun `passkey-only prompt steers to a recovery code and keeps the field reachable`() {
        var submitted: String? = null
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.RECOVERY_CODE_ONLY,
                twoFactorMethods = listOf("webauthn")
            ),
            onTwoFactorSubmit = { submitted = it }
        )

        composeTestRule.onNodeWithText(
            "Your account uses a passkey, but passkeys aren't available on this app for this server. " +
                "Enter one of your recovery codes to sign in."
        ).performScrollTo().assertIsDisplayed()
        // The bare TOTP-only copy is gone; the field is labelled for a recovery code.
        composeTestRule.onNodeWithText(
            "Enter the 6-digit code from your authenticator app, or one of your recovery codes."
        ).assertDoesNotExist()
        composeTestRule.onNodeWithText(
            "Recovery code"
        ).performScrollTo().performTextInput("AAAAA-BBBBB-CCCCC")
        composeTestRule.onNodeWithText("Sign in").performScrollTo().performClick()

        assertEquals("AAAAA-BBBBB-CCCCC", submitted)
    }

    @Test
    fun `mixed account shows the normal code field plus the unavailable note`() {
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.CODE_WITH_PASSKEY_NOTE,
                twoFactorMethods = listOf("totp", "webauthn")
            )
        )

        composeTestRule.onNodeWithText(
            "Enter the 6-digit code from your authenticator app, or one of your recovery codes."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Your account also has a passkey, but passkeys aren't available on this app for this server."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Verification code").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `an open gate shows Use a passkey next to the code field`() {
        var used = 0
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.CODE_OR_PASSKEY
            ),
            onUsePasskey = { used++ }
        )
        composeTestRule.onNodeWithText(
            "Use a passkey"
        ).performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText("Verification code").performScrollTo().assertIsDisplayed()
        assertEquals(1, used)
    }

    @Test
    fun `a passkey-only open gate leads with the passkey and labels the field for a recovery code`() {
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.PASSKEY_OR_RECOVERY_CODE
            )
        )
        composeTestRule.onNodeWithText(
            "Use your passkey to sign in, or enter one of your recovery codes."
        )
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Use a passkey").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Recovery code").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `the passkey action is disabled while a request is in flight`() {
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.CODE_OR_PASSKEY,
                isLoading = true
            )
        )
        composeTestRule.onNodeWithText("Use a passkey").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `degraded prompts never show the passkey action`() {
        val prompt = mutableStateOf(SecondFactorPrompt.STANDARD)
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = LoginUiState(twoFactorStep = true, twoFactorPrompt = prompt.value),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        for (p in listOf(
            SecondFactorPrompt.STANDARD,
            SecondFactorPrompt.CODE_WITH_PASSKEY_NOTE,
            SecondFactorPrompt.RECOVERY_CODE_ONLY
        )) {
            prompt.value = p
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("Use a passkey").assertDoesNotExist()
        }
    }

    @Test
    fun `a not-associated server is explained on the passkey-only prompt`() {
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.RECOVERY_CODE_ONLY,
                passkeyIssue = PasskeyIssue.NOT_ASSOCIATED
            )
        )
        composeTestRule.onNodeWithText(
            "Your account uses a passkey, but this server isn't set up for passkeys on Android. " +
                "Enter one of your recovery codes to sign in."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Recovery code").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a missing provider is explained on the passkey-only prompt`() {
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.RECOVERY_CODE_ONLY,
                passkeyIssue = PasskeyIssue.NO_PROVIDER
            )
        )
        composeTestRule.onNodeWithText(
            "Your account uses a passkey, but this device has no passkey provider set up. " +
                "Enter one of your recovery codes to sign in."
        ).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `mixed account notes the runtime reason and keeps the code field`() {
        setContent(
            uiState = LoginUiState(
                twoFactorStep = true,
                twoFactorPrompt = SecondFactorPrompt.CODE_WITH_PASSKEY_NOTE,
                passkeyIssue = PasskeyIssue.NOT_ASSOCIATED
            )
        )
        composeTestRule.onNodeWithText(
            "Your account also has a passkey, but this server isn't set up for passkeys on Android."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Verification code").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `standard prompt shows no passkey note`() {
        setContent(uiState = LoginUiState(twoFactorStep = true))
        composeTestRule.onNodeWithText(
            "Your account also has a passkey, but passkeys aren't available on this app for this server."
        ).assertDoesNotExist()
    }

    @Test
    fun `the back link leaves the code step`() {
        var backed = false
        setContent(
            uiState = LoginUiState(twoFactorStep = true, mode = LoginMode.PASSWORD),
            onBackToCredentials = { backed = true }
        )
        composeTestRule.onNodeWithText("Back to sign in").performScrollTo().performClick()

        assertEquals(true, backed)
    }

    // --- Issue #3148 + #3866: server field, picker, remembered servers ---

    private val servers = listOf(
        RememberedServer(
            "a",
            "Home",
            "home.example.com",
            "https://home.example.com",
            active = true
        ),
        RememberedServer(
            "b",
            "Work",
            "work.example.com",
            "https://work.example.com",
            active = false
        )
    )

    private fun openPicker() {
        composeTestRule.onNodeWithTag("login_server_row").performClick()
        composeTestRule.onNodeWithTag("server_picker").assertIsDisplayed()
    }

    @Test
    fun `server row shows choose a server when no profile is active`() {
        setContent(uiState = LoginUiState())
        composeTestRule.onNodeWithTag("login_server_row")
            .assert(hasText("Choose a server"))
    }

    @Test
    fun `server row shows the active remote label and host`() {
        setContent(uiState = LoginUiState(servers = servers))
        composeTestRule.onNodeWithTag("login_server_row")
            .assert(hasText("Home"))
            .assert(hasText("home.example.com"))
    }

    @Test
    fun `server row shows this device when the local profile is active`() {
        setContent(
            uiState = LoginUiState(
                localProfileActive = true,
                servers = servers.map { it.copy(active = false) }
            )
        )
        composeTestRule.onNodeWithTag("login_server_row")
            .assertTextEquals("Server", "This device")
    }

    @Test
    fun `server row announces its label and value as a button`() {
        setContent(uiState = LoginUiState(servers = servers))
        composeTestRule.onNodeWithTag("login_server_row")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertTextEquals("Server", "Home", "home.example.com")
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `zero one and five remembered servers render the same fixed-height server row`() {
        var state by mutableStateOf(LoginUiState())
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = state,
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        fun rowHeight(): Int =
            composeTestRule.onNodeWithTag("login_server_row").fetchSemanticsNode().size.height

        val withNone = rowHeight()
        composeTestRule.onNodeWithText("Saved servers").assertDoesNotExist()
        composeTestRule.onNodeWithTag("remembered_server_a").assertDoesNotExist()

        state = LoginUiState(servers = listOf(servers[0]))
        composeTestRule.waitForIdle()
        val withOne = rowHeight()
        composeTestRule.onNodeWithTag("remembered_server_a").assertDoesNotExist()

        state = LoginUiState(
            servers = servers + listOf(
                RememberedServer(
                    "c",
                    "Cafe",
                    "cafe.example.com",
                    "https://cafe.example.com",
                    false
                ),
                RememberedServer("d", "Lab", "lab.example.com", "https://lab.example.com", false),
                RememberedServer("e", "Trip", "trip.example.com", "https://trip.example.com", false)
            )
        )
        composeTestRule.waitForIdle()
        val withFive = rowHeight()
        composeTestRule.onNodeWithText("Saved servers").assertDoesNotExist()

        assertEquals(withNone, withOne)
        assertEquals(withNone, withFive)
    }

    @Test
    fun `tapping the server row opens the picker listing remembered servers with the active one selected`() {
        setContent(uiState = LoginUiState(servers = servers))
        openPicker()

        composeTestRule.onNodeWithText("Choose a Server").assertIsDisplayed()
        composeTestRule.onNodeWithTag("remembered_server_a")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
            .assert(hasText("Home"))
            .assert(hasText("home.example.com"))
        composeTestRule.onNodeWithTag("remembered_server_b")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
            .assert(hasText("Work"))
            .assert(hasText("work.example.com"))
    }

    @Test
    fun `selecting a remembered server invokes its callback and returns to login`() {
        var selected: String? = null
        setContent(
            uiState = LoginUiState(servers = servers),
            onSelectServer = { selected = it }
        )
        openPicker()
        composeTestRule.onNodeWithTag("remembered_server_b").performClick()

        assertEquals("b", selected)
        composeTestRule.onNodeWithTag("server_picker").assertDoesNotExist()
        composeTestRule.onNodeWithTag("login_server_row").assertIsDisplayed()
    }

    @Test
    fun `a selected remote updates the server row when state changes`() {
        var state by mutableStateOf(LoginUiState(servers = servers))
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = state,
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    onSelectServer = { id ->
                        state = state.copy(
                            serverUrl = servers.first { it.id == id }.url,
                            servers = servers.map { it.copy(active = it.id == id) }
                        )
                    }
                )
            }
        }
        openPicker()
        composeTestRule.onNodeWithTag("remembered_server_b").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("login_server_row")
            .assertTextEquals("Server", "Work", "work.example.com")
    }

    @Test
    fun `this device only appears in the picker only when local mode is enabled`() {
        var enabled by mutableStateOf(false)
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = LoginUiState(servers = servers),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    localModeEnabled = enabled
                )
            }
        }
        composeTestRule.onNodeWithText("Use on this device only").assertDoesNotExist()
        openPicker()
        composeTestRule.onNodeWithText("This device only").assertDoesNotExist()
        composeTestRule.onNodeWithTag("local_server_row").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("server_picker").assertDoesNotExist()

        enabled = true
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Use on this device only").assertDoesNotExist()
        openPicker()
        composeTestRule.onNodeWithText("This device only").assertIsDisplayed()
        composeTestRule.onNodeWithTag("local_server_row")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, false))
    }

    @Test
    fun `picker marks the active local profile selected`() {
        setContent(
            uiState = LoginUiState(
                localProfileActive = true,
                servers = servers.map { it.copy(active = false) }
            ),
            localModeEnabled = true
        )
        openPicker()
        composeTestRule.onNodeWithTag("local_server_row")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
    }

    @Test
    fun `selecting this device only invokes local mode and returns to login`() {
        var usedLocal = 0
        setContent(
            uiState = LoginUiState(servers = servers),
            localModeEnabled = true,
            onUseLocalOnly = { usedLocal++ }
        )
        openPicker()
        composeTestRule.onNodeWithTag("local_server_row").performClick()

        assertEquals(1, usedLocal)
        composeTestRule.onNodeWithTag("server_picker").assertDoesNotExist()
        composeTestRule.onNodeWithTag("login_server_row").assertIsDisplayed()
    }

    @Test
    fun `forgetting needs confirmation and cancel keeps the server`() {
        var forgotten: String? = null
        setContent(
            uiState = LoginUiState(servers = servers),
            onForgetServer = { forgotten = it }
        )
        openPicker()

        composeTestRule.onNodeWithTag("forget_server_b").performClick()
        composeTestRule.onNodeWithText("Forget this server?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        assertEquals(null, forgotten)

        composeTestRule.onNodeWithTag("forget_server_b").performClick()
        composeTestRule.onNode(hasText("Forget") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("b", forgotten)
    }

    @Test
    fun `add server opens the url entry from the picker`() {
        setContent(uiState = LoginUiState(servers = servers))
        openPicker()
        composeTestRule.onNodeWithTag("add_server").performClick()

        composeTestRule.onNodeWithTag("add_server_url").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server URL").assertIsDisplayed()
        composeTestRule.assertAccessibleSemantics()
    }

    @Test
    fun `back from add server returns to the picker list`() {
        setContent(uiState = LoginUiState(servers = servers))
        openPicker()
        composeTestRule.onNodeWithTag("add_server").performClick()
        composeTestRule.onNodeWithTag("add_server_url").assertIsDisplayed()

        composeTestRule.onNodeWithContentDescription("Back").performClick()

        composeTestRule.onNodeWithTag("add_server_url").assertDoesNotExist()
        composeTestRule.onNodeWithTag("remembered_server_a").assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_server").assertIsDisplayed()
    }

    @Test
    fun `add server rejects an invalid url with the shared error`() {
        var added = 0
        var changed: String? = null
        setContent(
            uiState = LoginUiState(),
            onAddServer = { added++ },
            onServerUrlChange = { changed = it }
        )
        openPicker()
        composeTestRule.onNodeWithTag("add_server").performClick()
        composeTestRule.onNodeWithTag("add_server_url").performTextInput("not a url")
        composeTestRule.onNodeWithTag("add_server_confirm").performClick()

        composeTestRule.onNodeWithText(
            "Enter a valid server URL, e.g. https://crm.example.com"
        ).assertIsDisplayed()
        assertEquals(0, added)
        assertEquals(null, changed)
        composeTestRule.onNodeWithTag("server_picker").assertIsDisplayed()
    }

    @Test
    fun `add server creates a profile through the existing add flow`() {
        val calls = mutableListOf<String>()
        setContent(
            uiState = LoginUiState(),
            onAddServer = { calls += "add" },
            onServerUrlChange = { calls += "url:$it" }
        )
        openPicker()
        composeTestRule.onNodeWithTag("add_server").performClick()
        composeTestRule.onNodeWithTag("add_server_url")
            .performTextInput("  https://new.example.com/  ")
        composeTestRule.onNodeWithTag("add_server_confirm").performClick()

        assertEquals(listOf("add", "url:https://new.example.com"), calls)
        composeTestRule.onNodeWithTag("server_picker").assertDoesNotExist()
        composeTestRule.onNodeWithTag("login_server_row").assertIsDisplayed()
    }

    @Test
    fun `picker controls have accessible labels and no unlabeled interactive element`() {
        setContent(
            uiState = LoginUiState(servers = servers),
            localModeEnabled = true
        )
        openPicker()
        composeTestRule.assertAccessibleSemantics()
    }

    // --- Issue #3866: visible scroll cue ---

    @Test
    @Config(qualifiers = "w320dp-h470dp-normal-notlong-notround-any-160dpi")
    fun `scroll cue is visible when the login content extends below the viewport`() {
        setContent()
        composeTestRule.onNodeWithTag("login_scroll_cue").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = RobolectricDeviceQualifiers.Pixel7)
    fun `scroll cue is visible at 2x font scale on a phone`() {
        RuntimeEnvironment.setFontScale(2f)
        setContent()
        composeTestRule.onNodeWithTag("login_scroll_cue").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w411dp-h2000dp-normal-long-notround-any-420dpi")
    fun `scroll cue is absent when the login content fits`() {
        setContent()
        composeTestRule.onNodeWithTag("login_scroll_cue").assertDoesNotExist()
    }

    // --- Issue #4316 ---

    @Test
    fun `losing unsent data must be confirmed`() {
        val choices = mutableListOf<DataLossChoice>()
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = LoginUiState(),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    dataLoss = DataLossPrompt(DataAtRisk(0, 2, 0)),
                    onDataLoss = { choices += it }
                )
            }
        }

        composeTestRule.onNodeWithText("2 calls and texts not synced").assertIsDisplayed()
        composeTestRule.onNodeWithText("Switch server").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.onNodeWithText("I understand that this cannot be undone").performClick()
        composeTestRule.onNodeWithText("Switch server").performClick()
        assertEquals(listOf(DataLossChoice.Cancel, DataLossChoice.Confirm), choices)
    }

    @Test
    fun `forgetting a server with unsent data names that action`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = LoginUiState(dataLossAction = LoginDataLoss.Forget),
                    onServerUrlChange = {},
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> },
                    dataLoss = DataLossPrompt(DataAtRisk(1, 0, 0))
                )
            }
        }

        composeTestRule.onNodeWithText("Forget").assertIsNotEnabled()
    }
}
