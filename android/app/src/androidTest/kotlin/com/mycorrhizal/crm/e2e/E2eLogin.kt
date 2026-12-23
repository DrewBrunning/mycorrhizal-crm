package com.mycorrhizal.crm.e2e

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.domain.profile.defaultProfileLabel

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
    submitLoginUntil(
        expected = hasText("Dashboard"),
        labels = ENGLISH_LOGIN_FORM,
        serverUrl = serverUrl,
        username = username,
        password = password,
        timeoutMs = timeoutMs
    )
}

/**
 * Re-enters the login form until [expected] appears, for suites whose login
 * does not end on the dashboard (issue #3285: LocalizedErrorE2eTest submits a
 * wrong password in German and waits for the translated error instead).
 *
 * The submit is re-entered when [expected] does not appear within
 * [LOGIN_ATTEMPT_MS]; on a loaded emulator a tap sometimes never leaves the
 * form (nightly #3248/#3263 — LocalizedErrorE2eTest had no `/login` request at
 * all, so the whole wait burned with no error to see). Re-entering is safe and
 * still fails if the screen never reaches [expected].
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeTestRule.submitLoginUntil(
    expected: SemanticsMatcher,
    labels: LoginFormLabels,
    serverUrl: String,
    username: String,
    password: String,
    timeoutMs: Long = LOGIN_TIMEOUT_MS
) {
    val deadline = System.currentTimeMillis() + timeoutMs
    var firstAttempt = true
    while (true) {
        // A slow submit from the previous attempt may still complete; accept
        // a late result instead of typing into a screen that is going away.
        if (!firstAttempt && runCatching { awaitNode(expected, LATE_LOGIN_MS) }.isSuccess) return
        firstAttempt = false

        awaitText(labels.signIn, remaining(deadline))
        ensureServerConfigured(serverUrl, labels, remaining(deadline))
        replaceField(labels.username, username, remaining(deadline))
        // The password label also names the mode-segmented button, so the
        // editable field needs the SetText disambiguation (LoginScreenTest's
        // idiom).
        awaitText(labels.password, remaining(deadline))
        // Clear first: a retry must not append a second password to the one
        // the field kept from the previous attempt.
        val passwordField = onNode(hasText(labels.password) and hasSetTextAction())
        passwordField.performTextClearance()
        passwordField.performTextInput(password)
        // #3229: LoginScreen now has imePadding (#3219); with the soft keyboard up the
        // button can sit below the visible area, so scroll to it before tapping.
        onNodeWithText(labels.submit).performScrollTo().performClick()

        val attemptMs = minOf(LOGIN_ATTEMPT_MS, remaining(deadline))
        if (runCatching { awaitNode(expected, attemptMs) }.isSuccess) return
        if (System.currentTimeMillis() >= deadline) awaitNode(expected, 1_000L)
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

/**
 * Issue #3866: the login screen no longer has an inline Server URL field. If the
 * active server row already speaks for [serverUrl], keep it; otherwise open the
 * drill-in picker and select a matching remembered profile or add the URL there.
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeTestRule.ensureServerConfigured(
    serverUrl: String,
    labels: LoginFormLabels = ENGLISH_LOGIN_FORM,
    timeoutMs: Long = LOGIN_TIMEOUT_MS,
    waitForActiveServer: Boolean = true
) {
    val deadline = System.currentTimeMillis() + timeoutMs
    val host = defaultProfileLabel(serverUrl)
    // Already selected (the row shows label + host, or label == host): no tap.
    if (runCatching { awaitNode(hasText(host), minOf(SETTLE_MS, remaining(deadline))) }.isSuccess) {
        return
    }

    awaitText(labels.server, remaining(deadline))
    onNodeWithText(labels.server).performClick()
    awaitText(labels.chooseServer, remaining(deadline))
    // A remembered profile pointing at this server may already be in the list.
    if (runCatching { awaitNode(hasText(host), minOf(SETTLE_MS, remaining(deadline))) }
            .isSuccess
    ) {
        onAllNodes(hasText(host)).onFirst().performClick()
        if (waitForActiveServer) {
            awaitNode(hasText(host), remaining(deadline))
            awaitText(labels.signIn, remaining(deadline))
        }
        return
    }

    awaitText(labels.addServer, remaining(deadline))
    onNodeWithText(labels.addServer).performClick()
    awaitText(labels.serverUrl, remaining(deadline))
    replaceField(labels.serverUrl, serverUrl, remaining(deadline))
    onNodeWithText(labels.add).performClick()
    if (waitForActiveServer) {
        // Wait for the new profile to become active on the login row, not just for
        // the button to appear: submitting before the profile switch lands would
        // race the default server URL. Pre-login compatibility gate tests pass
        // false because the gate replaces the login screen instead.
        awaitNode(hasText(host), remaining(deadline))
        awaitText(labels.signIn, remaining(deadline))
    }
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

/** Short settle window for the remembered profile list / active row. */
private const val SETTLE_MS = 750L
