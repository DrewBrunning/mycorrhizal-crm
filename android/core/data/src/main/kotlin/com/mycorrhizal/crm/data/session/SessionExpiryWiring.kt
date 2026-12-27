package com.mycorrhizal.crm.data.session

import com.mycorrhizal.crm.network.SessionExpiryNotifier
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Glue between the network layer's 401 detection and the session store (issue
 * #678): every session-expiry signal ends the session, which flips the app to
 * the auth flow. Kept as its own class rather than inline in DI so the
 * behavior is unit-testable — the session must never survive a 401.
 *
 * Issue #722: when this install holds a device grant, the 401 first tries one
 * grant exchange ([refresher]) — a session that expired because its JWT ran
 * out is seamlessly renewed on a device whose owner already passed the local
 * biometric gate. Only when that refresh fails (grant revoked / network
 * rejected) — or when no grant is enrolled, the default — does the session
 * clear. A grant that the server has revoked therefore still ends exactly as
 * a 401 always has.
 *
 * Issue #1312: a Local profile's 401 (the embedded server's session idled out or
 * expired) re-mints via [localRemint] instead of clearing; the session is only
 * cleared if that restart fails. Issue #1353: the rejected request's bearer is
 * passed along so a 401 for a token older than the running server (a request
 * queued across a start) adopts/ignores instead of restarting.
 *
 * Issue #957/#967 — two guards on the naive "every 401 launches a refresh"
 * design, both real bugs found by the same adversarial review pass:
 *  - **Re-entrancy** ([SessionManager.isClearingSession]): [clearSession]'s
 *    own authenticated teardown step (FCM deregister, session revoke) makes
 *    network calls with the bearer being invalidated right now, so it can
 *    401 too. Without this guard that 401 would attempt a grant exchange —
 *    silently logging the user back in seconds after an explicit logout.
 *  - **Single-flight** ([refreshInFlight]): with no guard, a burst of
 *    concurrent 401s — or the grant-exchange request's own 401 re-firing
 *    this same listener recursively — each launched their own refresh,
 *    producing a storm of grant-exchange requests instead of one clean
 *    outcome (only the backend's 429 used to stop it).
 */
class SessionExpiryWiring(
    private val sessionExpiryNotifier: SessionExpiryNotifier,
    private val sessionManager: SessionManager,
    private val refresher: suspend (generation: Long) -> Boolean = { false },
    /**
     * Issue #1312: re-mint hook for a `Local` profile, which has no login and no
     * device grant. Returns null when the active profile is not Local (fall
     * through to [refresher]); otherwise whether the embedded server restarted
     * and a fresh session was adopted. [generation] is the session epoch the
     * 401 was observed under (issue #2051): a re-mint that resolves after
     * logout must be discarded, not adopted.
     */
    private val localRemint: suspend (generation: Long, rejectedBearer: String?) -> Boolean? =
        { _, _ -> null }
) {
    private val refreshInFlight = AtomicBoolean(false)

    fun start(scope: CoroutineScope) {
        sessionExpiryNotifier.register { rejectedBearer ->
            // Issue #2051: capture the epoch before launching. A refresh that
            // resolves after logout/profile-switch must be rejected, not
            // persisted into the newer session.
            val generation = sessionManager.sessionGeneration()
            if (sessionManager.isClearingSession()) return@register
            // No session to renew: a late 401 from a request that outlived
            // logout (or a pre-hydration request) must not mint a new one.
            val currentBearer = sessionManager.bearerToken() ?: return@register
            if (!refreshInFlight.compareAndSet(false, true)) return@register
            scope.launch {
                try {
                    val reminted = localRemint(generation, rejectedBearer)
                    // Issue #3285: a 401 naming a bearer this session no
                    // longer holds is a late response from the previous
                    // session — its dashboard fetches can outlive the logout
                    // and land after the next login. It says nothing about the
                    // current token: a grant exchange would pay for a dead
                    // 401, and clearing would revoke the fresh session
                    // server-side, 401ing every request the new screen makes.
                    // A Local profile has already handled staleness in
                    // [localRemint], so this only skips the Remote fallback.
                    if (reminted == null &&
                        rejectedBearer != null &&
                        rejectedBearer != currentBearer
                    ) {
                        return@launch
                    }
                    val refreshed = reminted ?: refresher(generation)
                    // Only clear if this is still the session the 401 belonged
                    // to. If a login/switch/logout replaced it meanwhile, or its
                    // token was re-issued (issue #4171), clearing would log out
                    // the newer one.
                    if (!refreshed) {
                        // Issue #3453: an expiry is not a hand-over of the device — keep
                        // the owner-tagged outbox for the same user's next login.
                        sessionManager.clearSessionIfCurrent(
                            generation,
                            currentBearer,
                            retainOutbox = true
                        )
                    }
                } finally {
                    refreshInFlight.set(false)
                }
            }
        }
    }
}
