package com.mycorrhizal.crm.feature.auth

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.data.passkey.PasskeyIssue
import com.mycorrhizal.crm.data.passkey.SecondFactorPrompt
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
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
    fun `renders server url and credential fields`() {
        setContent()
        composeTestRule.onNodeWithText("Server URL").assertIsDisplayed()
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
        var state by mutableStateOf(LoginUiState())
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = state,
                    onServerUrlChange = { value ->
                        state = state.copy(serverUrl = value, ssoEnabled = true)
                    },
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        composeTestRule.onNodeWithText("Server URL").performTextInput("https://crm.example.com")
        composeTestRule.waitForIdle()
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

    @Test
    fun `typing server url forwards the change`() {
        var value: String? = null
        setContent(onServerUrlChange = { value = it })
        composeTestRule.onNodeWithText("Server URL").performTextInput("https://crm.example.com")
        assertEquals("https://crm.example.com", value)
    }

    // Issue #723: the ViewModel hydrates the persisted server URL asynchronously
    // (init awaits the startup session hydration), so the value arrives in
    // uiState AFTER the first composition. The field must pick it up.
    @Test
    fun `a server url arriving after first composition pre-fills the field`() {
        val uiState = mutableStateOf(LoginUiState())
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = uiState.value,
                    onServerUrlChange = { value ->
                        uiState.value = uiState.value.copy(
                            serverUrl = value
                        )
                    },
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        // Compose once empty, then deliver the stored URL the way the
        // ViewModel's init coroutine does.
        uiState.value = LoginUiState(serverUrl = "https://crm.example.com")
        composeTestRule.waitForIdle()

        composeTestRule.onNode(hasText("https://crm.example.com") and hasSetTextAction())
            .assertExists()
    }

    // Issue #723: mirroring a late-arriving uiState.serverUrl into the field
    // must never clobber text the user is actively typing — once the user has
    // edited, the field is the source of truth.
    @Test
    fun `a later ui state change does not clobber an in-progress server url edit`() {
        val uiState = mutableStateOf(LoginUiState())
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = uiState.value,
                    onServerUrlChange = { value ->
                        uiState.value = uiState.value.copy(
                            serverUrl = value
                        )
                    },
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        composeTestRule.onNodeWithText("Server URL").performTextInput("https://typed.example.com")
        // Simulate a rogue/out-of-band uiState update after the user typed
        // (e.g. a delayed hydration value) — the typed text must win.
        uiState.value = uiState.value.copy(serverUrl = "https://stored.example.com")
        composeTestRule.waitForIdle()

        composeTestRule.onNode(hasText("https://typed.example.com") and hasSetTextAction())
            .assertExists()
        composeTestRule.onNode(hasText("https://stored.example.com") and hasSetTextAction())
            .assertDoesNotExist()
    }

    // Issue #723: a pre-filled URL stays fully editable — clearing and typing
    // a new one drives the normal change callback (which persists it).
    @Test
    fun `editing the pre-filled server url still forwards the change`() {
        val uiState = mutableStateOf(LoginUiState(serverUrl = "https://crm.example.com"))
        var changed: String? = null
        composeTestRule.setContent {
            MycorrhizalTheme {
                LoginScreenContent(
                    uiState = uiState.value,
                    onServerUrlChange = { value ->
                        changed = value
                        uiState.value = uiState.value.copy(serverUrl = value)
                    },
                    onModeChange = {},
                    onSubmit = { _, _, _, _ -> }
                )
            }
        }
        composeTestRule.onNodeWithText("Server URL").performTextClearance()
        composeTestRule.onNodeWithText("Server URL").performTextInput("https://beta.example.com")
        composeTestRule.waitForIdle()

        assertEquals("https://beta.example.com", changed)
        composeTestRule.onNode(hasText("https://beta.example.com") and hasSetTextAction())
            .assertExists()
    }

    @Test
    fun `api token mode swaps the credential field`() {
        var mode: LoginMode? = null
        setContent(onModeChange = { mode = it })
        composeTestRule.onNodeWithText("API token").performClick()
        assertEquals(LoginMode.API_TOKEN, mode)
    }

    @Test
    fun `submit passes the entered values to the callback`() {
        var captured: List<String>? = null
        setContent(onSubmit = { serverUrl, identifier, password, apiToken ->
            captured = listOf(serverUrl, identifier, password, apiToken)
        })
        composeTestRule.onNodeWithText("Server URL").performTextInput("https://crm.example.com")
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
            "Two-factor authentication"
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Enter the 6-digit code from your authenticator app, or one of your recovery codes."
        ).performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Verification code").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Back to sign in").performScrollTo().assertIsDisplayed()

        // The credentials form is hidden while the code step is up.
        composeTestRule.onNodeWithText("Server URL").assertDoesNotExist()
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

    // --- Issue #3148: remembered servers ---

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

    @Test
    fun `remembered servers render and a tap selects one`() {
        var selected: String? = null
        setContent(
            uiState = LoginUiState(servers = servers),
            onSelectServer = { selected = it }
        )

        composeTestRule.onNodeWithText("Saved servers").assertIsDisplayed()
        composeTestRule.onNodeWithText("Work").performScrollTo().performClick()

        assertEquals("b", selected)
    }

    @Test
    fun `forgetting needs confirmation and cancel keeps the server`() {
        var forgotten: String? = null
        setContent(
            uiState = LoginUiState(servers = servers),
            onForgetServer = { forgotten = it }
        )

        composeTestRule.onNodeWithTag("forget_server_b").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Forget this server?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancel").performClick()
        assertEquals(null, forgotten)

        composeTestRule.onNodeWithTag("forget_server_b").performScrollTo().performClick()
        composeTestRule.onNode(hasText("Forget") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("b", forgotten)
    }

    @Test
    fun `add a server is offered and no list shows without remembered servers`() {
        var added = false
        setContent(uiState = LoginUiState(servers = servers), onAddServer = { added = true })
        composeTestRule.onNodeWithText("Add a server").performScrollTo().performClick()
        assertEquals(true, added)
    }

    @Test
    fun `no saved servers heading when none are remembered`() {
        setContent(uiState = LoginUiState())
        composeTestRule.onNodeWithText("Saved servers").assertDoesNotExist()
    }
}
