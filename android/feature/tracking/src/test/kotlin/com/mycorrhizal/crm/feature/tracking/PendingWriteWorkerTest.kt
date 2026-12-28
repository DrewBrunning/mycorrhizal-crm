package com.mycorrhizal.crm.feature.tracking

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.mycorrhizal.crm.data.queue.PendingWriteSender
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** ADR 0052: the background send of the queue of unsent notes and activities. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PendingWriteWorkerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
    }

    private fun work(name: String): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()

    private fun worker(sender: PendingWriteSender) =
        PendingWriteWorker(context, mockk<WorkerParameters>(relaxed = true), sender)

    @Test
    fun `the worker drains the queue`() = runTest {
        val sender = mockk<PendingWriteSender>(relaxUnitFun = true)

        assertEquals(ListenableWorker.Result.success(), worker(sender).doWork())

        coVerify(exactly = 1) { sender.drainQueue() }
    }

    @Test
    fun `a failed pass is still a success`() = runTest {
        val sender = mockk<PendingWriteSender>()
        coEvery { sender.drainQueue() } throws IllegalStateException("boom")

        assertEquals(ListenableWorker.Result.success(), worker(sender).doWork())
    }

    @Test
    fun `both requests need a network and carry no data`() {
        val periodic = TrackingWorkerScheduler.pendingWritePeriodicRequest().workSpec
        val once = TrackingWorkerScheduler.pendingWriteSendRequest().workSpec

        listOf(periodic, once).forEach {
            assertEquals(NetworkType.CONNECTED, it.constraints.requiredNetworkType)
            assertEquals(Data.EMPTY, it.input)
        }
        assertEquals(TimeUnit.MINUTES.toMillis(15), periodic.intervalDuration)
    }

    @Test
    fun `the periodic send is scheduled even without the capture feature`() {
        TrackingWorkerScheduler.schedulePeriodic(context, callSmsCaptureAvailable = false)

        assertEquals(1, work(TrackingWorkerScheduler.UNIQUE_PENDING_WRITE_SYNC).size)
    }

    @Test
    fun `a queued save asks for one send, kept while one is waiting`() {
        val scheduler = TrackingPendingWriteScheduler(context)

        scheduler.scheduleSend()
        val first = work(TrackingWorkerScheduler.UNIQUE_PENDING_WRITE_SEND).single().id
        scheduler.scheduleSend()

        assertEquals(first, work(TrackingWorkerScheduler.UNIQUE_PENDING_WRITE_SEND).single().id)
    }
}
