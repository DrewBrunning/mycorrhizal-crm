package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput

/**
 * Drives the real login screen from any Compose test rule.
 *
 * This is shared by [E2eBaseTest] and the suites that cannot extend it
 * ([CrossTaskIntentE2eTest] uses an empty rule and starts the activity itself)
 * or that log in to a different backend ([OldServerCompatibilityE2ETest]).
 *
 * The submit is re-entered when the dashboard does not appear within
 * [LOGIN_ATTEMPT_MS]. Every test starts with a UI login after clearing the
 * session, and on a loaded emulator that submit sometimes never leaves the form
 * (nightly #3248/#3263: no `/login` request, the wait then times out with the
 * whole 30s budget). Re-entering the credentials is safe — a successful login
 * is idempotent — and still fails if the app cannot log in at all, so it
 * de-flakes the harness without weakening the assertion.
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeTestRule.loginViaUi(
    serverUrl: String = E2eConfig.serverUrl,
    username: String = E2eConfig.SEED_USERNAME,
    password: String = E2eConfig.SEED_PASSWORD,
    timeoutMs: Long = LOGIN_TIMEOUT_MS
) {
    val deadline = System.currentTimeMillis() + timeoutMs
    var firstAttempt = true
    while (true) {
        // A slow submit from the previous attempt may still complete; accept
        // a late success instead of typing into a screen that is going away.
        if (!firstAttempt && runCatching { awaitText("Dashboard", LATE_LOGIN_MS) }.isSuccess) return
        firstAttempt = false

        awaitText("Sign in", remaining(deadline))
        replaceField("Server URL", serverUrl, remaining(deadline))
        replaceField("Username or email", username, remaining(deadline))
        // "Password" also labels the mode-segmented button, so the editable
        // field needs the SetText disambiguation (LoginScreenTest's idiom).
        awaitText("Password", remaining(deadline))
        // Clear first: a retry must not append a second password to the one
        // the field kept from the previous attempt.
        val passwordField = onNode(hasText("Password") and hasSetTextAction())
        passwordField.performTextClearance()
        passwordField.performTextInput(password)
        // #3229: LoginScreen now has imePadding (#3219); with the soft keyboard up the
        // button can sit below the visible area, so scroll to it before tapping.
        onNodeWithText("Sign in").performScrollTo().performClick()

        val attemptMs = minOf(LOGIN_ATTEMPT_MS, remaining(deadline))
        if (runCatching { awaitText("Dashboard", attemptMs) }.isSuccess) return
        if (System.currentTimeMillis() >= deadline) awaitText("Dashboard", 1_000L)
    }
}

/**
 * Polls until at least one node matches [matcher].
 *
 * Deliberately not `waitUntilAtLeastOneExists`: when a cross-task `am start`
 * is (re)launching MainActivity there is a frame with no compose root at all,
 * and that helper lets the "No compose hierarchies found in the app"
 * `IllegalStateException` escape on its first evaluation instead of retrying
 * (#1438). Catching it here and reporting `false` lets the poll ride out that
 * window; a hierarchy that never comes back still times out with the real wait
 * error.
 */
@OptIn(ExperimentalTestApi::class)
private fun ComposeTestRule.awaitText(text: String, timeoutMs: Long) {
    awaitNode(hasText(text), timeoutMs)
}

@OptIn(ExperimentalTestApi::class)
private fun ComposeTestRule.awaitNode(matcher: SemanticsMatcher, timeoutMs: Long) {
    waitUntil(timeoutMs) {
        try {
            onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
        } catch (_: IllegalStateException) {
            false
        }
    }
}

private fun ComposeTestRule.replaceField(label: String, text: String, timeoutMs: Long) {
    awaitText(label, timeoutMs)
    val field = onNodeWithText(label)
    field.performTextClearance()
    field.performTextInput(text)
}

/** The time left before [deadline], never zero (waitUntil rejects it). */
private fun remaining(deadline: Long): Long =
    (deadline - System.currentTimeMillis()).coerceAtLeast(1L)

/** A full login + first-load against the docker stack. */
private const val LOGIN_TIMEOUT_MS = 30_000L

/**
 * How long a submitted login gets before the form is re-entered. A local
 * round-trip is milliseconds; a loaded CI emulator needs a few seconds, so
 * five keeps several attempts inside [LOGIN_TIMEOUT_MS].
 */
private const val LOGIN_ATTEMPT_MS = 5_000L

/** How long a late submit from the previous attempt gets to complete. */
private const val LATE_LOGIN_MS = 2_000L
