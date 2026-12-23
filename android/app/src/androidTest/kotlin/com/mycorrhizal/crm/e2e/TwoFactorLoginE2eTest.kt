package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #3470: a TOTP-enabled account must log in through the real login UI,
 * a consumed code must be rejected with the localized reason (#873's
 * single-use rule), and a recovery code must work.
 *
 * Each test uses its own throwaway account so enabling 2FA never changes the
 * shared seed account other E2E suites log into. Teardown erases that account
 * using two unused recovery codes (login + the deletion's own proof).
 */
@RunWith(AndroidJUnit4::class)
class TwoFactorLoginE2eTest : E2eBaseTest() {

    private val token = UUID.randomUUID().toString().replace("-", "").take(8)
    private val username = "e2e2fa$token"
    private val email = "$username@example.com"
    private val password = "E2eTwoFactorPassword123!"

    private lateinit var enrollment: E2eBackend.TwoFactorEnrollment

    @Before
    fun enableTwoFactorForThisTest() {
        val enrollmentBackend = E2eBackend()
        enrollmentBackend.registerSeedUser(username, email, password)
        enrollmentBackend.login(username, password)
        enrollment = enrollmentBackend.enableTwoFactor()

        // The base setup logged the shared seed account in. Drop that session so
        // the test starts on the real login screen for the 2FA account.
        clearSession()
    }

    @After
    fun eraseEnrollmentAccount() {
        if (!::enrollment.isInitialized) return
        val codes = enrollment.recoveryCodes
        if (codes.size < 2) return
        runCatching {
            val cleanup = E2eBackend()
            cleanup.loginWithRecoveryCode(username, password, codes[codes.size - 2])
            cleanup.deleteAccount(password, codes.last())
        }
    }

    @Test
    fun totpCodeFromAnAdjacentStepSignsIn() {
        submitPasswordStep()
        logInWithAdjacentTotpSteps()
        waitForText("Dashboard")
    }

    @Test
    fun reusedTotpCodeIsRejectedWithTheLocalizedReason() {
        submitPasswordStep()
        val usedCode = logInWithAdjacentTotpSteps()
        waitForText("Dashboard")

        // A fresh password step mints a fresh challenge; the TOTP step itself is
        // still single-use, so replaying the code that just logged in fails.
        clearSession()
        // The login screen's ViewModel outlives the session, so it comes back on the stale 2FA
        // step; go back to the credentials step first.
        clickTextWhenStable("Back to sign in")
        submitPasswordStep()
        submitCode(usedCode)

        waitForText("Invalid code. Please try again.")
        check(
            compose.onAllNodesWithText(
                "Two-factor authentication"
            ).fetchSemanticsNodes().isNotEmpty()
        ) {
            "a rejected code must leave the user on the 2FA step"
        }
    }

    @Test
    fun recoveryCodeSignsIn() {
        submitPasswordStep()
        submitCode(enrollment.recoveryCodes.first())
        waitForText("Dashboard")
    }

    /** Fills and submits the credentials step, stopping at the 2FA step. */
    private fun submitPasswordStep() {
        waitForText("Sign in")
        compose.ensureServerConfigured(E2eConfig.serverUrl, timeoutMs = 30_000L)
        replaceTextInField("Username or email", username)
        waitForText("Password")
        // "Password" also labels the segmented mode button, so disambiguate the
        // editable field (the E2eLogin helper's idiom).
        val passwordField = compose.onNode(hasText("Password") and hasSetTextAction())
        passwordField.performTextClearance()
        passwordField.performTextInput(password)
        compose.onNodeWithText("Sign in").performScrollTo().performClick()
        waitForText("Two-factor authentication")
    }

    private fun submitCode(code: String) {
        replaceTextInField("Verification code", code)
        compose.onNodeWithText("Sign in").performScrollTo().performClick()
    }

    /**
     * Walks the counters around the current step. Confirming the enrollment
     * burned S at setup time, so the next-first order (S+1, S, S-1) both avoids
     * the spent code and rides out a step-boundary tick; the server accepts
     * ±1 step. Returns the accepted code so the reuse test can replay it.
     */
    private fun logInWithAdjacentTotpSteps(): String {
        for (offset in intArrayOf(1, 0, -1)) {
            val code = Totp.codeAt(enrollment.secret, offsetSteps = offset)
            submitCode(code)
            val arrived = runCatching {
                compose.waitUntil(15_000L) {
                    compose.onAllNodesWithText("Dashboard").fetchSemanticsNodes().isNotEmpty()
                }
            }.isSuccess
            if (arrived) return code
            // Wait for the rejection before retrying: a still-in-flight submit
            // would otherwise make the next candidate's outcome ambiguous.
            waitForText("Invalid code. Please try again.")
        }
        throw AssertionError("TOTP codes for S+1, S and S-1 were all rejected")
    }
}
