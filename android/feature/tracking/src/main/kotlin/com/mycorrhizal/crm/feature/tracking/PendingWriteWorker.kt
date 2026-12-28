package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.mycorrhizal.crm.data.queue.PendingWriteSender
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlin.coroutines.cancellation.CancellationException

/**
 * ADR 0052: sends the queue of unsent notes and activities. Not gated on the call or text tracking
 * settings, and takes no input data, so nothing the user typed reaches WorkManager's own database.
 * It always succeeds: a row that was not sent stays queued for the next trigger.
 */
@HiltWorker
class PendingWriteWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val sender: PendingWriteSender
) : CoroutineWorker(appContext, workerParams) {

    @Suppress("TooGenericExceptionCaught") // Any failure means the same: try again next time.
    override suspend fun doWork(): Result {
        try {
            sender.drainQueue()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PendingWriteWorker", "The pass failed: ${e.javaClass.name}")
        }
        return Result.success()
    }
}
