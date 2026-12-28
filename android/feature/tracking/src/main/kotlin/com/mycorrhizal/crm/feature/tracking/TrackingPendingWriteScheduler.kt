package com.mycorrhizal.crm.feature.tracking

import android.content.Context
import com.mycorrhizal.crm.data.queue.PendingWriteScheduler
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** ADR 0052: a queued save asks WorkManager to send it. */
class TrackingPendingWriteScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) : PendingWriteScheduler {
    override fun scheduleSend() = TrackingWorkerScheduler.enqueuePendingWriteSend(context)
}
