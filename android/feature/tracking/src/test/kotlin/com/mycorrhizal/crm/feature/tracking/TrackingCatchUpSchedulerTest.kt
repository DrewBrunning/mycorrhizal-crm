package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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
 * [WorkManagerTestInitHelper]; the policy is asserted on the enqueue call.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrackingCatchUpSchedulerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setup() {
        // Every worker asks for a retry (delayed by backoff), so enqueued work
        // stays ENQUEUED and the REPLACE/KEEP policy is observable.
        val retryFactory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker = object : Worker(appContext, workerParameters) {
                override fun doWork(): Result = Result.retry()
            }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setWorkerFactory(retryFactory).build()
        )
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

    private fun runsFor(name: String): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    // WorkManager 2.12 made getInstance(Context) inline, so it can no longer be
    // mocked; the policy is observed on the real test WorkManager instead.
    @Test
    fun `the call-log catch-up replaces an existing run rather than stacking`() {
        val scheduler = TrackingCatchUpSchedulerImpl(context)
        scheduler.enqueueCallLogCatchUp()
        val first = runsFor(TrackingWorkerScheduler.UNIQUE_CALL_LOG_SYNC).single()

        scheduler.enqueueCallLogCatchUp()

        val current = runsFor(TrackingWorkerScheduler.UNIQUE_CALL_LOG_SYNC).single()
        assertNotEquals(first.id, current.id)
        assertEquals(WorkInfo.State.ENQUEUED, current.state)
        val old = WorkManager.getInstance(context).getWorkInfoById(first.id).get()
        assertTrue(old == null || old.state == WorkInfo.State.CANCELLED)
    }

    @Test
    fun `the SMS backfill keeps an existing run rather than stacking`() {
        val scheduler = TrackingCatchUpSchedulerImpl(context)
        scheduler.enqueueSmsBackfill()
        val first = runsFor(TrackingWorkerScheduler.UNIQUE_SMS_BACKFILL_ONCE).single()

        scheduler.enqueueSmsBackfill()

        val runs = runsFor(TrackingWorkerScheduler.UNIQUE_SMS_BACKFILL_ONCE)
        assertEquals(listOf(first.id), runs.map { it.id })
        assertEquals(WorkInfo.State.ENQUEUED, runs.single().state)
    }
}
