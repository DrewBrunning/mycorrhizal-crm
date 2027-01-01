package com.mycorrhizal.crm.feature.settings

import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.mycorrhizal.crm.data.passkey.PasskeyResult
import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.PasskeyRepository
import com.mycorrhizal.crm.domain.repository.SecondFactorProof
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.TwoFactorStatusResponse
import com.mycorrhizal.crm.model.network.WebAuthnCredential
import com.mycorrhizal.crm.model.network.WebAuthnRegisterResponse
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.FakePasskeyClient
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 1600dp tall so that the add dialog shows every field; see [BiometricReauthDialogTest] for the width. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w320dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PasskeysScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val phone = WebAuthnCredential("id-phone", "Phone", "2026-09-01T10:00:00Z", null)
    private val key = WebAuthnCredential(
        "id-key",
        "YubiKey",
        "2026-09-02T10:00:00Z",
        "2026-09-03T10:00:00Z"
    )

    private fun setContent(
        state: PasskeysUiState,
        onStartAdd: () -> Unit = {},
        onConfirmAdd: (String, String, String) -> Unit = { _, _, _ -> },
        onAddWithPasskey: (String, String) -> Unit = { _, _ -> },
        onRequestRemove: (WebAuthnCredential) -> Unit = {},
        onRemoveWithCode: (String) -> Unit = {},
        onRemoveWithPasskey: () -> Unit = {},
        onDismissRecoveryCodes: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                PasskeysContent(
                    state = state,
                    onStartAdd = onStartAdd,
                    onDismissAdd = {},
                    onConfirmAdd = onConfirmAdd,
                    onAddWithPasskey = onAddWithPasskey,
                    onRequestRemove = onRequestRemove,
                    onDismissRemove = {},
                    onRemoveWithCode = onRemoveWithCode,
                    onRemoveWithPasskey = onRemoveWithPasskey,
                    onDismissRecoveryCodes = onDismissRecoveryCodes
                )
            }
        }
    }

    private fun ready(
        passkeys: List<WebAuthnCredential> = listOf(phone, key),
        available: Boolean = true,
        block: PasskeysUiState.() -> PasskeysUiState = { this }
    ) = PasskeysUiState(loading = false, available = available, passkeys = passkeys).block()

    @Test
    fun `lists credentials with added and last-used dates`() {
        setContent(ready())
        composeTestRule.onNodeWithText("Phone").assertIsDisplayed()
        composeTestRule.onNodeWithText("YubiKey").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Added", substring = true).assertCountEquals(2)
        composeTestRule.onNodeWithText("never used", substring = true).assertExists()
        composeTestRule.onNodeWithText("last used", substring = true).assertExists()
    }

    @Test
    fun `an empty list says so and offers add`() {
        var added = 0
        setContent(ready(passkeys = emptyList()), onStartAdd = { added++ })
        composeTestRule.onNodeWithText("No passkeys yet").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add a passkey").performScrollTo().performClick()
        assertEquals(1, added)
    }

    @Test
    fun `a closed gate explains and offers no add`() {
        setContent(ready(available = false))
        composeTestRule.onNodeWithText(
            "Passkeys aren't available on this app for this server."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Add a passkey").assertDoesNotExist()
    }

    @Test
    fun `a blocked account shows the server text and no add`() {
        setContent(ready { copy(blockedText = "Not available for identity-provider accounts") })
        composeTestRule.onNodeWithText(
            "Not available for identity-provider accounts"
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Add a passkey").assertDoesNotExist()
    }

    @Test
    fun `a not-associated server shows its state and no add`() {
        setContent(ready { copy(blockedRes = R.string.settings_passkeys_not_associated) })
        composeTestRule.onNodeWithText(
            "This server isn't set up for passkeys on Android",
            substring = true
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Add a passkey").assertDoesNotExist()
    }

    @Test
    fun `the add dialog submits the typed label`() {
        var label: String? = null
        setContent(
            ready(passkeys = emptyList()) { copy(adding = true) },
            onConfirmAdd = { name, _, _ -> label = name }
        )
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        typePassword()
        composeTestRule.onNodeWithText("Continue").performClick()
        assertEquals("Laptop", label)
    }

    // --- issue #1337: a further factor needs a live proof ---

    @Test
    fun `the first passkey needs no proof field`() {
        setContent(ready(passkeys = emptyList()) { copy(adding = true) })
        composeTestRule.onNodeWithText("Verification or recovery code").assertDoesNotExist()
        composeTestRule.onNodeWithText(
            "Verify with an existing passkey instead"
        ).assertDoesNotExist()
    }

    @Test
    fun `an account with a factor must type a code before Continue and it is submitted with the name`() {
        var submitted: Pair<String, String>? = null
        setContent(
            ready { copy(adding = true) },
            onConfirmAdd = { name, code, _ -> submitted = name to code }
        )
        typePassword()
        composeTestRule.onNodeWithText("Continue").assertIsNotEnabled()
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        composeTestRule.onNodeWithText(
            "Verification or recovery code"
        ).performTextInput("ABCDE-12345")
        composeTestRule.onNodeWithText("Continue").assertIsEnabled().performClick()
        assertEquals("Laptop" to "ABCDE-12345", submitted)
    }

    @Test
    fun `a TOTP-only account is asked for a proof but offered no passkey route`() {
        setContent(ready(passkeys = emptyList()) { copy(adding = true, totpEnabled = true) })
        composeTestRule.onNodeWithText("Verification or recovery code").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Verify with an existing passkey instead"
        ).assertDoesNotExist()
    }

    @Test
    fun `verifying with an existing passkey passes the typed name`() {
        var name: String? = null
        setContent(ready { copy(adding = true) }, onAddWithPasskey = { typed, _ -> name = typed })
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        typePassword()
        composeTestRule.onNodeWithText("Verify with an existing passkey instead").performClick()
        assertEquals("Laptop", name)
    }

    @Test
    fun `the add dialog shows progress and blocks while waiting for the device`() {
        setContent(ready(passkeys = emptyList()) { copy(adding = true, busy = true) })
        composeTestRule.onNodeWithText("Waiting for your device…").assertIsDisplayed()
        composeTestRule.onNodeWithText("Continue").assertIsNotEnabled()
    }

    @Test
    fun `remove opens the proof dialog and submits a code`() {
        var removed: WebAuthnCredential? = null
        var code: String? = null
        setContent(
            ready { copy(removing = phone) },
            onRequestRemove = { removed = it },
            onRemoveWithCode = { code = it }
        )
        composeTestRule.onNodeWithText("Verification or recovery code").performTextInput("123456")
        // Title and confirm button share the text; the confirm button is the last one.
        composeTestRule.onAllNodes(hasText("Remove passkey")).onLast().performClick()
        assertEquals("123456", code)
        assertEquals(null, removed)
    }

    @Test
    fun `the remove button per row requests removal`() {
        var removed: WebAuthnCredential? = null
        setContent(ready(), onRequestRemove = { removed = it })
        composeTestRule.onNodeWithContentDescription("Remove passkey YubiKey").performClick()
        assertEquals(key, removed)
    }

    @Test
    fun `another-passkey proof is offered only when another passkey exists`() {
        var used = 0
        setContent(
            ready(listOf(phone, key)) { copy(removing = phone) },
            onRemoveWithPasskey = { used++ }
        )
        composeTestRule.onNodeWithText("Verify with another passkey instead").performClick()
        assertEquals(1, used)
    }

    @Test
    fun `the sole passkey has no another-passkey option`() {
        setContent(ready(listOf(phone)) { copy(removing = phone) })
        composeTestRule.onNodeWithText("Verification or recovery code").assertIsDisplayed()
        composeTestRule.onNodeWithText("Verify with another passkey instead").assertDoesNotExist()
    }

    @Test
    fun `a closed gate hides the another-passkey option even with two passkeys`() {
        setContent(ready(listOf(phone, key), available = false) { copy(removing = phone) })
        composeTestRule.onNodeWithText("Verify with another passkey instead").assertDoesNotExist()
    }

    @Test
    fun `proof errors appear inside the dialog`() {
        setContent(
            ready { copy(removing = phone, errorRes = R.string.settings_passkeys_invalid_proof) }
        )
        composeTestRule.onNodeWithText("Verification failed. Please try again.").assertIsDisplayed()
    }

    @Test
    fun `a server message for 404 and 409 is shown in the dialog`() {
        setContent(
            ready {
                copy(
                    removing = phone,
                    error = ApiError.Client(400, "No other passkey is registered")
                )
            }
        )
        composeTestRule.onNodeWithText("No other passkey is registered").assertIsDisplayed()
    }

    @Test
    fun `recovery codes are shown once with a done action`() {
        var done = 0
        setContent(
            ready { copy(recoveryCodes = listOf("AAAAA-BBBBB-CCCCC", "DDDDD-EEEEE-FFFFF")) },
            onDismissRecoveryCodes = { done++ }
        )
        composeTestRule.onNodeWithText("AAAAA-BBBBB-CCCCC").assertIsDisplayed()
        composeTestRule.onNodeWithText("Done").performClick()
        assertEquals(1, done)
    }

    @Test
    fun `success and error lines are shown outside dialogs`() {
        setContent(
            ready {
                copy(
                    messageRes = R.string.settings_passkeys_add_success,
                    error = ApiError.Client(400, "Boom")
                )
            }
        )
        composeTestRule.onNodeWithText("Passkey added.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Passkey added.")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Polite
                )
            )
        composeTestRule.onNodeWithText("Boom").assertIsDisplayed()
        composeTestRule.onNodeWithText("Boom")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.LiveRegion,
                    LiveRegionMode.Assertive
                )
            )
    }

    @Test
    fun `loading shows a spinner and no list`() {
        setContent(PasskeysUiState(loading = true))
        composeTestRule.onNodeWithTag(LOADING_TAG).assertIsDisplayed()
        composeTestRule.onNodeWithText("No passkeys yet").assertDoesNotExist()
    }

    // Issue #4039: the warning must show whatever the screen is showing underneath.
    @Test
    fun `a lost first registration points to the recovery codes`() {
        val repo = mockk<PasskeyRepository>()
        val auth = mockk<AuthRepository>()
        coEvery { repo.listPasskeys() } returns Result.success(emptyList())
        coEvery { auth.getTwoFactorStatus() } returns
            Result.success(TwoFactorStatusResponse(enabled = false))
        coEvery { repo.beginRegistration(any(), any(), any()) } returns Result.success("{}")
        coEvery { repo.finishRegistration(any()) } returns
            Result.failure(ApiError.Network(IOException("reset")))
        val client = FakePasskeyClient().apply {
            createResult = PasskeyResult.Success("{}")
        }
        val viewModel = PasskeysViewModel(repo, client, auth) { true }
        composeTestRule.setContent {
            MycorrhizalTheme { PasskeysScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()

        composeTestRule.runOnIdle {
            viewModel.startAdd()
            viewModel.addPasskey(mockk(relaxed = true), "Laptop", currentPassword = PASSWORD)
        }

        composeTestRule.onNodeWithText("recovery codes you haven", substring = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("OK").performClick()
        composeTestRule.onNodeWithText("recovery codes you haven", substring = true)
            .assertDoesNotExist()
    }

    // --- issue #4434: the two-factor status could not be read ---

    private fun screenFor(status: Result<TwoFactorStatusResponse>): PasskeyRepository {
        val repo = mockk<PasskeyRepository>()
        val auth = mockk<AuthRepository>()
        coEvery { repo.listPasskeys() } returns Result.success(emptyList())
        coEvery { auth.getTwoFactorStatus() } returns status
        coEvery { repo.beginRegistration(any(), any(), any()) } returns Result.failure(
            ApiError.Client(
                400,
                "Required field 'code' is missing",
                reason = ErrorReason(
                    ErrorReasonCode.VALIDATION_MISSING_FIELD,
                    mapOf("field" to "code")
                ),
                details = mapOf("field" to "code"),
                errorCode = "MISSING_FIELD"
            )
        )
        val viewModel = PasskeysViewModel(repo, FakePasskeyClient(), auth) { true }
        composeTestRule.setContent {
            MycorrhizalTheme { PasskeysScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Add a passkey").performScrollTo().performClick()
        return repo
    }

    @Test
    fun `4434 an unknown status shows an optional code until the server requires it`() {
        val repo = screenFor(Result.failure(ApiError.Server(500, "boom")))
        composeTestRule.onNodeWithText("Verification or recovery code (optional)")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")

        typePassword()
        composeTestRule.onNodeWithText("Continue").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        coVerify { repo.beginRegistration("Laptop", null, PASSWORD) }
        composeTestRule.onNodeWithText("Verification or recovery code").assertIsDisplayed()
        composeTestRule.onNodeWithText("Laptop").assertIsDisplayed()
        // Only the code is missing now.
        typePassword()
        composeTestRule.onNodeWithText("Continue").assertIsNotEnabled()
    }

    @Test
    fun `4434 a server that needs a code reveals the field and keeps the typed name`() {
        screenFor(Result.success(TwoFactorStatusResponse(enabled = false)))
        composeTestRule.onNodeWithText("Verification or recovery code", substring = true)
            .assertDoesNotExist()
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        typePassword()

        composeTestRule.onNodeWithText("Continue").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Verification or recovery code").assertIsDisplayed()
        composeTestRule.onNodeWithText("Laptop").assertIsDisplayed()
    }

    // --- issue #4530: the server wants the account password for every passkey added here ---

    private fun passwordField() = composeTestRule.onNode(
        hasText(PASSWORD_LABEL) and hasSetTextAction()
    )

    private fun typePassword(password: String = PASSWORD) {
        passwordField().performTextClearance()
        passwordField().performTextInput(password)
    }

    private fun codeField() = composeTestRule.onNodeWithText("Verification or recovery code")

    private fun assertPasswordEmpty() = passwordField().assert(
        SemanticsMatcher("has no typed text") {
            it.config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty().isEmpty()
        }
    )

    private fun hasError() = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    /** The real view model behind the screen, with the add dialog open. */
    private class Harness(val repo: PasskeyRepository, val client: FakePasskeyClient)

    private fun openAddDialog(
        passkeys: List<WebAuthnCredential> = emptyList(),
        begin: Result<String> = Result.success("{}")
    ): Harness {
        val repo = mockk<PasskeyRepository>()
        val auth = mockk<AuthRepository>()
        coEvery { repo.listPasskeys() } returns Result.success(passkeys)
        coEvery { auth.getTwoFactorStatus() } returns
            Result.success(TwoFactorStatusResponse(enabled = false))
        coEvery { repo.beginRegistration(any(), any(), any()) } returns begin
        coEvery { repo.finishRegistration(any()) } returns Result.success(
            WebAuthnRegisterResponse("new", "Laptop", "2026-09-29T10:00:00Z", emptyList())
        )
        val client = FakePasskeyClient()
        val viewModel = PasskeysViewModel(repo, client, auth) { true }
        composeTestRule.setContent {
            MycorrhizalTheme { PasskeysScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()
        startAdd()
        return Harness(repo, client)
    }

    private fun startAdd() {
        composeTestRule.onNodeWithText("Add a passkey").performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    private fun submit() {
        composeTestRule.onNodeWithText("Continue").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
    }

    private fun refused(status: Int, message: String, reason: String? = null) =
        Result.failure<String>(
            ApiError.Client(status, message, reason = reason?.let { ErrorReason(it, emptyMap()) })
        )

    private val wrongPassword = refused(
        400,
        "Current password is incorrect",
        ErrorReasonCode.ACCOUNT_CURRENT_PASSWORD_INCORRECT
    )

    @Test
    fun `4530 the first passkey asks for the password and nothing else`() {
        openAddDialog()

        passwordField().assertIsDisplayed()
        composeTestRule.onNodeWithText("Verification or recovery code", substring = true)
            .assertDoesNotExist()
    }

    @Test
    fun `4530 the password is asked for above the code`() {
        openAddDialog(passkeys = listOf(phone))

        val password = passwordField().fetchSemanticsNode().boundsInRoot
        val code = codeField().fetchSemanticsNode().boundsInRoot
        assertTrue("password $password, code $code", password.bottom <= code.top)
    }

    @Test
    fun `4530 the password field hides its text and is offered to the password manager`() {
        openAddDialog()

        passwordField()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentType,
                    ContentType.Password
                )
            )
    }

    @Test
    fun `4530 Continue is disabled with a hint until the password is typed`() {
        openAddDialog()

        composeTestRule.onNodeWithText("Continue").assertIsNotEnabled()
        val hints = composeTestRule
            .onAllNodes(
                hasText("password", substring = true, ignoreCase = true),
                useUnmergedTree = true
            )
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            .map { it.text }
            .filter { it != PASSWORD_LABEL }
        assertTrue("nothing says the password is needed", hints.isNotEmpty())

        typePassword()
        composeTestRule.onNodeWithText("Continue").assertIsEnabled()
    }

    @Test
    fun `4530 a code alone does not enable Continue or the passkey route`() {
        openAddDialog(passkeys = listOf(phone))
        codeField().performTextInput("123456")

        composeTestRule.onNodeWithText("Continue").assertIsNotEnabled()
        composeTestRule.onNodeWithText(USE_EXISTING).assertIsNotEnabled()

        typePassword()
        composeTestRule.onNodeWithText("Continue").assertIsEnabled()
        composeTestRule.onNodeWithText(USE_EXISTING).assertIsEnabled()
    }

    @Test
    fun `4530 the first passkey sends the password alone`() {
        val harness = openAddDialog()
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        typePassword()

        submit()

        coVerify(exactly = 1) { harness.repo.beginRegistration("Laptop", null, PASSWORD) }
    }

    @Test
    fun `4530 another passkey sends the password with the code`() {
        val harness = openAddDialog(passkeys = listOf(phone))
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        typePassword()
        codeField().performTextInput("123456")

        submit()

        coVerify(exactly = 1) {
            harness.repo.beginRegistration("Laptop", SecondFactorProof.Code("123456"), PASSWORD)
        }
    }

    @Test
    fun `4530 another passkey sends the password with the assertion`() {
        val harness = openAddDialog(passkeys = listOf(phone))
        coEvery { harness.repo.beginProof(null) } returns Result.success("{}")
        harness.client.getResult = PasskeyResult.Success(ASSERTION)
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        typePassword()

        composeTestRule.onNodeWithText(USE_EXISTING).performClick()
        composeTestRule.waitForIdle()

        coVerify(exactly = 1) {
            harness.repo.beginRegistration(
                "Laptop",
                SecondFactorProof.Assertion(ASSERTION),
                PASSWORD
            )
        }
    }

    @Test
    fun `4530 a wrong password is shown on its field and keeps the name and code`() {
        openAddDialog(passkeys = listOf(phone), begin = wrongPassword)
        composeTestRule.onNodeWithText("Passkey name (optional)").performTextInput("Laptop")
        typePassword()
        codeField().performTextInput("ABCDE-12345")

        submit()

        passwordField()
            .assert(hasError())
            .assert(hasText("Current password is incorrect"))
        assertPasswordEmpty()
        codeField().assert(hasText("ABCDE-12345")).assert(hasError().not())
        composeTestRule.onNodeWithText("Laptop").assertIsDisplayed()
        composeTestRule.onNodeWithText("Verification failed. Please try again.")
            .assertDoesNotExist()
        composeTestRule.onNodeWithText("Continue").assertIsNotEnabled()
    }

    @Test
    fun `4530 a rejected code is not shown on the password field`() {
        openAddDialog(passkeys = listOf(phone), begin = refused(400, "Invalid code"))
        typePassword()
        codeField().performTextInput("000000")

        submit()

        composeTestRule.onNodeWithText("Verification failed. Please try again.")
            .assertIsDisplayed()
        passwordField().assert(hasError().not())
        assertPasswordEmpty()
    }

    @Test
    fun `4530 a lockout is not shown on the password field and clears the password`() {
        openAddDialog(begin = refused(429, "Too many failed verification attempts."))
        typePassword()

        submit()

        composeTestRule.onNodeWithText("Too many failed verification attempts.")
            .assertIsDisplayed()
        passwordField().assert(hasError().not())
        assertPasswordEmpty()
    }

    @Test
    fun `4530 the password is gone when the dialog is opened again after cancelling`() {
        openAddDialog()
        typePassword()

        composeTestRule.onNodeWithText("Cancel").performClick()
        composeTestRule.waitForIdle()
        startAdd()

        assertPasswordEmpty()
    }

    @Test
    fun `4530 the password is gone when the dialog is opened again after success`() {
        openAddDialog(passkeys = listOf(phone))
        typePassword()
        codeField().performTextInput("123456")

        submit()
        composeTestRule.onNodeWithText("Passkey added.").assertIsDisplayed()
        startAdd()

        assertPasswordEmpty()
    }

    @Test
    fun `4530 the typed password and code are not in the saved instance state`() {
        openAddDialog(passkeys = listOf(phone))
        typePassword()
        codeField().performTextInput(CODE)

        val saved = savedInstanceState()

        assertFalse("password saved", saved.holds(PASSWORD))
        assertFalse("code saved", saved.holds(CODE))
    }

    private fun savedInstanceState(): String {
        val saved = Bundle()
        composeTestRule.runOnUiThread {
            InstrumentationRegistry.getInstrumentation()
                .callActivityOnSaveInstanceState(composeTestRule.activity, saved)
        }
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(saved)
            String(parcel.marshall(), Charsets.ISO_8859_1)
        } finally {
            parcel.recycle()
        }
    }

    private fun String.holds(secret: String): Boolean =
        listOf(Charsets.UTF_8, Charsets.UTF_16LE).any { charset ->
            String(secret.toByteArray(charset), Charsets.ISO_8859_1) in this
        }

    private companion object {
        const val PASSWORD = "correct-horse-battery"
        const val CODE = "recovery-7f3a9c"
        const val PASSWORD_LABEL = "Current password"
        const val USE_EXISTING = "Verify with an existing passkey instead"
        const val ASSERTION = """{"id":"asserted"}"""
    }
}
