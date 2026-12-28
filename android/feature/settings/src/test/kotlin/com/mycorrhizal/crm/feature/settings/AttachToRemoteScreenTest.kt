package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.data.attach.AttachException
import com.mycorrhizal.crm.data.attach.AttachFailure
import com.mycorrhizal.crm.data.attach.AttachFinishResult
import com.mycorrhizal.crm.data.attach.AttachPreview
import com.mycorrhizal.crm.data.attach.AttachProgress
import com.mycorrhizal.crm.data.attach.AttachSignInResult
import com.mycorrhizal.crm.data.attach.AttachStage
import com.mycorrhizal.crm.data.attach.AttachToRemoteCoordinator
import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.model.network.ImportRowPreview
import com.mycorrhizal.crm.model.network.MycorrhizalBundleCounts
import com.mycorrhizal.crm.model.network.SourceImportIssue
import com.mycorrhizal.crm.model.network.SourceImportPreviewResponse
import com.mycorrhizal.crm.model.network.SourceImportResult
import com.mycorrhizal.crm.testing.FakePasskeyClient
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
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
class AttachToRemoteScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val local = ServerProfile("loc", ServerProfileKind.Local, "On this device")
    private val home = ServerProfile("r1", ServerProfileKind.Remote("https://home.example"), "Home")

    private val coordinator = mockk<AttachToRemoteCoordinator>(relaxed = true)
    private val session = mockk<SessionManager>(relaxed = true)

    private val preview = AttachPreview(
        totals = MycorrhizalBundleCounts(contacts = 3, notes = 4, activities = 5),
        preview = SourceImportPreviewResponse(
            sessionId = "s",
            rows = listOf(
                ImportRowPreview(rowIndex = 0, parsedContact = mapOf("firstname" to "Ada"))
            ),
            lossReport = listOf(
                SourceImportIssue(record = "c1", field = "f", category = "lossy", message = "m")
            )
        )
    )

    private var backCount = 0

    private fun show(beginOk: Boolean = true, remotes: List<ServerProfile> = listOf(home)) {
        coEvery { coordinator.begin() } returns
            if (beginOk) {
                Result.success(local)
            } else {
                Result.failure(AttachException(AttachFailure.NotSignedIn))
            }
        coEvery { session.profiles() } returns listOf(local) + remotes
        val vm = AttachToRemoteViewModel(
            coordinator,
            session,
            FakePasskeyClient(),
            DataLossGate(session, NetworkStatus { false })
        )
        composeTestRule.setContent {
            MycorrhizalTheme { AttachToRemoteScreen(onBack = { backCount++ }, viewModel = vm) }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `sign-in lists the configured servers and signs in to the chosen one`() {
        coEvery { coordinator.signIn(any(), any(), any(), any(), any()) } returns
            Result.failure(AttachException(AttachFailure.NotSignedIn))
        show()

        composeTestRule.onNodeWithText("Home").assertIsDisplayed()
        composeTestRule.onNodeWithText("Add a new server").assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-identifier").performTextInput("alice")
        composeTestRule.onNodeWithTag("attach-password").performTextInput("pw")
        composeTestRule.onNodeWithTag("attach-sign-in").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        coVerify { coordinator.signIn("r1", "", "", "alice", "pw") }
        composeTestRule.onNodeWithTag("attach-error").assertIsDisplayed()
    }

    @Test
    fun `choosing to add a new server reveals the url fields and sends them`() {
        coEvery { coordinator.signIn(any(), any(), any(), any(), any()) } returns
            Result.failure(AttachException(AttachFailure.NotSignedIn))
        show()

        composeTestRule.onNodeWithTag("attach-server-new").performClick()
        composeTestRule.onNodeWithTag("attach-label").performTextInput("Work")
        composeTestRule.onNodeWithTag("attach-url").performTextInput("https://work.example.com")
        composeTestRule.onNodeWithTag("attach-identifier").performTextInput("alice")
        composeTestRule.onNodeWithTag("attach-password").performTextInput("pw")
        composeTestRule.onNodeWithTag("attach-sign-in").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        coVerify { coordinator.signIn(null, "Work", "https://work.example.com", "alice", "pw") }
    }

    @Test
    fun `with no configured servers only the new-server form is offered`() {
        show(remotes = emptyList())

        composeTestRule.onNodeWithTag("attach-url").assertIsDisplayed()
    }

    @Test
    fun `a blocked start explains that only the on-device profile can be moved`() {
        show(beginOk = false)

        composeTestRule.onNodeWithText(
            "Only the on-device profile can be moved to a server."
        ).assertIsDisplayed()
    }

    @Test
    fun `two-factor accounts are asked for a code`() {
        coEvery { coordinator.signIn(any(), any(), any(), any(), any()) } returns
            Result.success(AttachSignInResult.TwoFactorRequired())
        coEvery {
            coordinator.completeTwoFactor(
                any()
            )
        } returns Result.failure(AttachException(AttachFailure.NotSignedIn))
        show()

        composeTestRule.onNodeWithTag("attach-identifier").performTextInput("alice")
        composeTestRule.onNodeWithTag("attach-password").performTextInput("pw")
        composeTestRule.onNodeWithTag("attach-sign-in").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("attach-2fa-code").performTextInput("123456")
        composeTestRule.onNodeWithTag("attach-2fa-submit").performClick()
        composeTestRule.waitForIdle()

        coVerify { coordinator.completeTwoFactor("123456") }
    }

    // --- Issue #1293: the 2FA step honours `methods` and the passkey gate ---

    private fun showTwoFactorStep(
        prompt: com.mycorrhizal.crm.data.passkey.SecondFactorPrompt,
        issue: com.mycorrhizal.crm.data.passkey.PasskeyIssue? = null,
        onSubmit: (String) -> Unit = {},
        onUsePasskey: () -> Unit = {}
    ) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                TwoFactorStep(
                    prompt = prompt,
                    passkeyIssue = issue,
                    onSubmit = onSubmit,
                    onUsePasskey = onUsePasskey
                )
            }
        }
    }

    @Test
    fun `the standard step is unchanged and has no passkey action`() {
        showTwoFactorStep(com.mycorrhizal.crm.data.passkey.SecondFactorPrompt.STANDARD)
        composeTestRule.onNodeWithText("Enter your two-factor code").assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-2fa-passkey").assertDoesNotExist()
    }

    @Test
    fun `an open gate offers the passkey next to the code field`() {
        var used = 0
        showTwoFactorStep(
            com.mycorrhizal.crm.data.passkey.SecondFactorPrompt.CODE_OR_PASSKEY,
            onUsePasskey = { used++ }
        )
        composeTestRule.onNodeWithTag("attach-2fa-passkey").performClick()
        composeTestRule.onNodeWithTag("attach-2fa-code").assertIsDisplayed()
        org.junit.Assert.assertEquals(1, used)
    }

    @Test
    fun `a passkey-only open gate labels the field for a recovery code`() {
        showTwoFactorStep(
            com.mycorrhizal.crm.data.passkey.SecondFactorPrompt.PASSKEY_OR_RECOVERY_CODE
        )
        composeTestRule.onNodeWithText(
            "Use your passkey to sign in, or enter one of your recovery codes."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText("Recovery code").assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-2fa-passkey").assertIsDisplayed()
    }

    @Test
    fun `a passkey-only degraded step steers to a recovery code and keeps the field`() {
        var submitted: String? = null
        showTwoFactorStep(
            com.mycorrhizal.crm.data.passkey.SecondFactorPrompt.RECOVERY_CODE_ONLY,
            onSubmit = { submitted = it }
        )
        composeTestRule.onNodeWithText(
            "Your account uses a passkey, but passkeys aren't available on this app for this server. " +
                "Enter one of your recovery codes to sign in."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-2fa-passkey").assertDoesNotExist()
        composeTestRule.onNodeWithTag("attach-2fa-code").performTextInput("AAAAA-BBBBB-CCCCC")
        composeTestRule.onNodeWithTag("attach-2fa-submit").performClick()
        org.junit.Assert.assertEquals("AAAAA-BBBBB-CCCCC", submitted)
    }

    @Test
    fun `a mixed degraded step notes why with the runtime reason`() {
        showTwoFactorStep(
            com.mycorrhizal.crm.data.passkey.SecondFactorPrompt.CODE_WITH_PASSKEY_NOTE,
            com.mycorrhizal.crm.data.passkey.PasskeyIssue.NOT_ASSOCIATED
        )
        composeTestRule.onNodeWithText(
            "Your account also has a passkey, but this server isn't set up for passkeys on Android."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-2fa-code").assertIsDisplayed()
    }

    @Test
    fun `the working step shows the stage the coordinator reports`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { coordinator.signIn(any(), any(), any(), any(), any()) } returns
            Result.success(AttachSignInResult.SignedIn)
        coEvery { coordinator.prepare(any()) } coAnswers {
            firstArg<(AttachProgress) -> Unit>().invoke(AttachProgress(AttachStage.Uploading, 1, 4))
            gate.await()
            Result.success(preview)
        }
        show()

        composeTestRule.onNodeWithTag("attach-identifier").performTextInput("alice")
        composeTestRule.onNodeWithTag("attach-password").performTextInput("pw")
        composeTestRule.onNodeWithTag("attach-sign-in").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Uploading to the server…").assertIsDisplayed()
        composeTestRule.onNodeWithText("1 of 4").assertIsDisplayed()
        gate.complete(Unit)
        composeTestRule.waitForIdle()
    }

    @Test
    fun `a prepare failure offers a retry`() {
        coEvery { coordinator.signIn(any(), any(), any(), any(), any()) } returns
            Result.success(AttachSignInResult.SignedIn)
        coEvery { coordinator.prepare(any()) } returnsMany
            listOf(
                Result.failure(AttachException(AttachFailure.NotSignedIn)),
                Result.success(preview)
            )
        show()

        composeTestRule.onNodeWithTag("attach-identifier").performTextInput("alice")
        composeTestRule.onNodeWithTag("attach-password").performTextInput("pw")
        composeTestRule.onNodeWithTag("attach-sign-in").performScrollTo().performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(
            "The move could not be prepared. Nothing on this device was changed."
        )
            .assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-retry").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(
            "Ready to move 3 contacts, 4 notes and 5 activities."
        ).assertIsDisplayed()
    }

    private fun reachReview() {
        coEvery { coordinator.signIn(any(), any(), any(), any(), any()) } returns
            Result.success(AttachSignInResult.SignedIn)
        coEvery { coordinator.prepare(any()) } returns Result.success(preview)
        show()
        composeTestRule.onNodeWithTag("attach-identifier").performTextInput("alice")
        composeTestRule.onNodeWithTag("attach-password").performTextInput("pw")
        composeTestRule.onNodeWithTag("attach-sign-in").performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `review shows the totals the loss report and the shared per-row review`() {
        reachReview()

        composeTestRule.onNodeWithText(
            "Ready to move 3 contacts, 4 notes and 5 activities."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-loss").assertIsDisplayed()
        composeTestRule.onNodeWithText("Ada").assertIsDisplayed()
        composeTestRule.onNodeWithText("Apply decisions (1)").assertIsDisplayed()
    }

    @Test
    fun `confirming imports then shows the done summary and the archive note`() {
        coEvery { coordinator.confirm(any(), any()) } returns
            Result.success(SourceImportResult(created = 7, updated = 2, skipped = 1))
        coEvery { coordinator.finish(false) } returns AttachFinishResult.Done
        reachReview()

        composeTestRule.onNodeWithText("Apply decisions (1)").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Data moved").assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-result").assertIsDisplayed()
        composeTestRule.onNodeWithText("7 created, 2 merged, 1 skipped.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-done").performClick()
        // Done: leaving must NOT cancel a run that has already completed.
        coVerify(exactly = 0) { coordinator.cancel() }
        assertTrue(backCount == 1)
    }

    @Test
    fun `unsent local activity prompts before finishing and can be discarded`() {
        coEvery { coordinator.confirm(any(), any()) } returns Result.success(SourceImportResult())
        coEvery { coordinator.finish(false) } returns AttachFinishResult.NeedsConfirmation(
            DataAtRisk(0, 2, 0)
        )
        coEvery { coordinator.finish(true) } returns AttachFinishResult.Done
        coEvery { session.dataAtRisk() } returns DataAtRisk(0, 2, 0)
        coEvery { session.token() } returns null
        reachReview()

        composeTestRule.onNodeWithText("Apply decisions (1)").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("2 calls and texts not synced").assertIsDisplayed()
        composeTestRule.onNodeWithText("Switch server").assertIsNotEnabled()
        composeTestRule.onNodeWithText("I understand that this cannot be undone").performClick()
        composeTestRule.onNodeWithText("Switch server").performClick()
        composeTestRule.waitForIdle()

        coVerify { coordinator.finish(true) }
        composeTestRule.onNodeWithText("Data moved").assertIsDisplayed()
    }

    @Test
    fun `backing out before the switch cancels the run`() {
        show()

        composeTestRule.onNodeWithContentDescriptionBack().performClick()
        composeTestRule.waitForIdle()

        coVerify { coordinator.cancel() }
        assertTrue(backCount == 1)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithContentDescriptionBack() =
        onNodeWithContentDescription("Back")

    // --- Issue #4339: the wizard names what it leaves behind ---

    private fun reachReviewWith(leftBehind: LeftBehind, issues: List<SourceImportIssue>) {
        coEvery { coordinator.signIn(any(), any(), any(), any(), any()) } returns
            Result.success(AttachSignInResult.SignedIn)
        coEvery { coordinator.prepare(any()) } returns Result.success(
            preview.copy(
                preview = preview.preview.copy(lossReport = issues),
                leftBehind = leftBehind
            )
        )
        coEvery { coordinator.confirm(any(), any()) } returns
            Result.success(SourceImportResult(created = 1))
        coEvery { coordinator.finish(false) } returns AttachFinishResult.Done
        show()
        composeTestRule.onNodeWithTag("attach-identifier").performTextInput("alice")
        composeTestRule.onNodeWithTag("attach-password").performTextInput("pw")
        composeTestRule.onNodeWithTag("attach-sign-in").performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    private fun finishFromReview() {
        composeTestRule.onNodeWithText("Apply decisions (1)").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Data moved").assertIsDisplayed()
    }

    @Test
    fun `the intro says that attachments are not copied`() {
        show()

        composeTestRule.onNodeWithText("File attachments are not copied.", substring = true)
            .assertExists()
        composeTestRule.onNodeWithText("copies everything", substring = true).assertDoesNotExist()
    }

    @Test
    fun `review and done name the counts that stay on the device`() {
        reachReviewWith(LeftBehind(attachments = 12, photos = 0, images = 3), emptyList())

        composeTestRule.onNodeWithTag("attach-left-behind").assertIsDisplayed()
            .assertTextContains("Not moved: 12 attachments and 3 images")

        finishFromReview()
        composeTestRule.onNodeWithTag("attach-left-behind").assertIsDisplayed()
            .assertTextContains("12 attachments and 3 images", substring = true)
            .assertTextContains("only on this device", substring = true)
    }

    @Test
    fun `one of each uses the singular`() {
        reachReviewWith(LeftBehind(attachments = 1, photos = 1, images = 1), emptyList())

        composeTestRule.onNodeWithTag("attach-left-behind")
            .assertTextContains("1 attachment, 1 profile photo, and 1 image", substring = true)
    }

    @Test
    fun `nothing left behind shows no line`() {
        reachReviewWith(LeftBehind(0, 0, 0), emptyList())

        composeTestRule.onNodeWithTag("attach-left-behind").assertDoesNotExist()
        finishFromReview()
        composeTestRule.onNodeWithTag("attach-left-behind").assertDoesNotExist()
    }

    @Test
    fun `an unknown attachment count warns instead of staying silent`() {
        reachReviewWith(LeftBehind(), emptyList())

        composeTestRule.onNodeWithTag("attach-left-behind")
            .assertTextContains("Attachments are not moved", substring = true)
    }

    @Test
    fun `the loss report lists each entry, not only how many there are`() {
        reachReviewWith(
            LeftBehind(1, 0, 0),
            listOf(
                SourceImportIssue(
                    record = "Dana Scully",
                    field = "attachment",
                    category = "unsupported",
                    message = "the file will.pdf was not moved"
                )
            )
        )

        composeTestRule.onNodeWithTag("attach-loss").assertIsDisplayed()
        composeTestRule.onNodeWithTag("attach-loss-group-unsupported").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("attach-loss-item-unsupported-0").assertExists()
    }

    // --- Issue #4340: calls and texts that could not be sent before the export ---

    @Test
    fun `unsent calls are explained, with try again and continue`() {
        coEvery { coordinator.sendUnsent() } returnsMany listOf(3, 1)
        reachReview()

        composeTestRule.onNodeWithText(
            "3 calls and texts could not be saved to this device\u2019s data yet, " +
                "so they will not be moved."
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("attach-unsent-retry").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(
            "1 call or text could not be saved to this device\u2019s data yet, " +
                "so it will not be moved."
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("attach-unsent-continue").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(
            "Ready to move 3 contacts, 4 notes and 5 activities."
        ).assertIsDisplayed()
    }
}
