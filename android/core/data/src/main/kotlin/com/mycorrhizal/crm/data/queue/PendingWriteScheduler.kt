package com.mycorrhizal.crm.data.queue

/**
 * Asks for the queue to be sent once there is a network, even if the app is gone by then.
 * Implemented in `feature:tracking`, which has WorkManager.
 */
fun interface PendingWriteScheduler {
    fun scheduleSend()
}
