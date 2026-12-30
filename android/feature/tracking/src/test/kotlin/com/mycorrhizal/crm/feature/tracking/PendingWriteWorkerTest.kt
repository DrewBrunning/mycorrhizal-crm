package com.mycorrhizal.crm.feature.tracking

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.mycorrhizal.crm.data.queue.PendingWriteSender
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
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

    private fun sends() = work(TrackingWorkerScheduler.UNIQUE_PENDING_WRITE_SEND)

    // Issue #4423: a run that has started may already have read the queue.
    @Test
    fun `a save during a running send gets a second send after it`() = runBlocking<Unit> {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val passes = AtomicInteger()
        val sender = mockk<PendingWriteSender>()
        coEvery { sender.drainQueue() } coAnswers {
            if (passes.incrementAndGet() == 1) {
                started.complete(Unit)
                finish.await()
            }
        }
        useSender(sender)
        val driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        val scheduler = TrackingPendingWriteScheduler(context)

        scheduler.scheduleSend()
        val first = sends().single().id
        driver.setAllConstraintsMet(first)
        withTimeout(WAIT_MILLIS) { started.await() }

        scheduler.scheduleSend()
        val followUps = sends().filter { it.id != first }
        finish.complete(Unit)
        awaitSuccess(first)

        assertEquals("sends queued behind the running one", 1, followUps.size)
        driver.setAllConstraintsMet(followUps.single().id)
        awaitSuccess(followUps.single().id)
        assertEquals(2, passes.get())
    }

    @Test
    fun `a second save keeps the waiting send and queues one behind it`() {
        val scheduler = TrackingPendingWriteScheduler(context)

        scheduler.scheduleSend()
        val first = sends().single().id
        scheduler.scheduleSend()

        val states = sends().associate { it.id to it.state }
        assertEquals(WorkInfo.State.ENQUEUED, states[first])
        assertEquals(listOf(WorkInfo.State.BLOCKED), (states - first).values.toList())
    }

    @Test
    fun `a cancelled send does not block the next one`() {
        val scheduler = TrackingPendingWriteScheduler(context)
        scheduler.scheduleSend()
        WorkManager.getInstance(context)
            .cancelUniqueWork(TrackingWorkerScheduler.UNIQUE_PENDING_WRITE_SEND).result.get()

        scheduler.scheduleSend()

        assertEquals(1, sends().count { it.state == WorkInfo.State.ENQUEUED })
    }

    private fun useSender(sender: PendingWriteSender) {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                workerParameters: WorkerParameters
            ): ListenableWorker = PendingWriteWorker(appContext, workerParameters, sender)
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build()
        )
    }

    private suspend fun awaitSuccess(id: UUID) {
        val done = withTimeout(WAIT_MILLIS) {
            WorkManager.getInstance(context).getWorkInfoByIdFlow(id)
                .first { it?.state?.isFinished == true }
        }
        assertEquals(WorkInfo.State.SUCCEEDED, done?.state)
    }

    private companion object {
        const val WAIT_MILLIS = 10_000L
    }
}
