package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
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

    @Test
    fun `the call-log catch-up replaces an existing run rather than stacking`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        mockkObject(WorkManager.Companion)
        every { WorkManager.Companion.getInstance(any<Context>()) } returns workManager
        try {
            TrackingCatchUpSchedulerImpl(context).enqueueCallLogCatchUp()

            verify(exactly = 1) {
                workManager.enqueueUniqueWork(
                    TrackingWorkerScheduler.UNIQUE_CALL_LOG_SYNC,
                    ExistingWorkPolicy.REPLACE,
                    any<OneTimeWorkRequest>()
                )
            }
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }

    @Test
    fun `the SMS backfill keeps an existing run rather than stacking`() {
        val workManager = mockk<WorkManager>(relaxed = true)
        mockkObject(WorkManager.Companion)
        every { WorkManager.Companion.getInstance(any<Context>()) } returns workManager
        try {
            TrackingCatchUpSchedulerImpl(context).enqueueSmsBackfill()

            verify(exactly = 1) {
                workManager.enqueueUniqueWork(
                    TrackingWorkerScheduler.UNIQUE_SMS_BACKFILL_ONCE,
                    ExistingWorkPolicy.KEEP,
                    any<OneTimeWorkRequest>()
                )
            }
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }
}
