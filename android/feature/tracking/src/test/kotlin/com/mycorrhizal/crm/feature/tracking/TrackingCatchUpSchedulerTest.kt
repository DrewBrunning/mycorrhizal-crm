package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #721: the Settings toggle's one-shot catch-ups must land under their
 * own unique names (so they never cancel the periodic chains) and with the
 * documented policy. The names are observed through
 * [WorkManagerTestInitHelper]; the policy is asserted on the resulting work states.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrackingCatchUpSchedulerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setup() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    private fun uniqueWorkExists(name: String): Boolean =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get().isNotEmpty()

    @Test
    fun `the call-log catch-up enqueues under its one-shot unique name`() {
        TrackingCatchUpSchedulerImpl(context).enqueueCallLogCatchUp()

        assertTrue(uniqueWorkExists(TrackingWorkerScheduler.UNIQUE_CALL_LOG_SYNC))
    }

    @Test
    fun `the SMS backfill enqueues under its one-shot unique name`() {
        TrackingCatchUpSchedulerImpl(context).enqueueSmsBackfill()

        assertTrue(uniqueWorkExists(TrackingWorkerScheduler.UNIQUE_SMS_BACKFILL_ONCE))
    }

    /** A delayed run parked under [name], standing in for one already pending. */
    private fun parkExistingRun(name: String): UUID {
        val pending = OneTimeWorkRequestBuilder<CallLogSyncWorker>()
            .setInitialDelay(1, TimeUnit.DAYS)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, pending)
            .result.get()
        return pending.id
    }

    @Test
    fun `the call-log catch-up replaces an existing run rather than stacking`() {
        val existing = parkExistingRun(TrackingWorkerScheduler.UNIQUE_CALL_LOG_SYNC)

        TrackingCatchUpSchedulerImpl(context).enqueueCallLogCatchUp()

        // REPLACE cancels (and prunes) the pending run: it is no longer live under the name.
        val live = infosFor(TrackingWorkerScheduler.UNIQUE_CALL_LOG_SYNC)
            .filter { it.id == existing }
            .filterNot { it.state == WorkInfo.State.CANCELLED }
        assertTrue(live.isEmpty())
    }

    @Test
    fun `the SMS backfill keeps an existing run rather than stacking`() {
        val existing = parkExistingRun(TrackingWorkerScheduler.UNIQUE_SMS_BACKFILL_ONCE)

        TrackingCatchUpSchedulerImpl(context).enqueueSmsBackfill()

        val infos = infosFor(TrackingWorkerScheduler.UNIQUE_SMS_BACKFILL_ONCE)
        assertEquals(listOf(existing), infos.map { it.id })
        assertEquals(WorkInfo.State.ENQUEUED, infos.single().state)
    }

    private fun infosFor(name: String): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()
}
