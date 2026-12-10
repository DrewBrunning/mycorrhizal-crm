package com.mycorrhizal.crm.e2e

import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.mycorrhizal.crm.MainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Issue #1372: the one teardown every intent-delivery E2E class shares
 * ([DeepLinkE2eTest], [ShareToCrmE2eTest], [CrossTaskIntentE2eTest]).
 *
 * A test that delivers an intent (deep link / share) leaves MainActivity PAUSED behind
 * the instrumentation's own EmptyActivity task, and `ActivityScenarioRule`'s teardown
 * (`ActivityScenario.close`) then blocks until it gives up with `Activity never becomes
 * requested state "[DESTROYED]" (last lifecycle transition = "PAUSED")` — failing a test
 * whose body passed. Finishing the activity ourselves, *before* the rule's `after` runs,
 * leaves `close()` nothing to wait for.
 *
 * Every function here is safe to call from the main thread or a test thread (the
 * lifecycle monitor must be read on the main thread, and `runOnMainSync` throws when
 * already on it — the #1372 `CrossTaskIntentE2eTest` failure).
 */
internal object E2eActivities {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /** Runs [block] on the main thread and returns its result, without re-entering `runOnMainSync`. */
    fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    /** Every MainActivity the lifecycle monitor still considers alive. */
    fun mainActivities(): List<MainActivity> = onMain {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        Stage.values()
            .filter { it != Stage.DESTROYED }
            .flatMap { monitor.getActivitiesInStage(it).filterIsInstance<MainActivity>() }
    }

    /**
     * Finishes every live MainActivity directly and waits (bounded, never throws) until
     * they are gone, so a following `ActivityScenario.close()` is already satisfied.
     * Lifecycle callbacks replace a fixed-interval sleep: DESTROYED is delivered
     * synchronously as each task is removed.
     */
    fun finishAllMainActivities(timeoutMs: Long = 10_000) {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val live = onMain { mainActivities() }
        if (live.isEmpty()) return
        val destroyed = CountDownLatch(live.size)
        val callback = object : ActivityLifecycleCallback {
            override fun onActivityLifecycleChanged(activity: android.app.Activity, stage: Stage) {
                if (activity is MainActivity && stage == Stage.DESTROYED) destroyed.countDown()
            }
        }
        onMain { monitor.addLifecycleCallback(callback) }
        try {
            onMain { live.forEach { it.finishAndRemoveTask() } }
            destroyed.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            onMain { monitor.removeLifecycleCallback(callback) }
        }
    }
}
