package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.data.session.SessionManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Whose queue the app is looking at, and whether it opens. */
internal data class QueueKey(
    val ownerKey: String,
    val serverUrl: String,
    val availability: QueueAvailability
)

/** Follows the session, the active profile and the database; null when there is no queue. */
internal fun SessionManager.observeQueueKey(queue: QueueDatabaseHolder): Flow<QueueKey?> =
    combine(observeSession(), observeActiveProfile(), queue.availability) { _, _, availability ->
        availability
    }
        .map { availability ->
            queueOwner()?.let { QueueKey(it.ownerKey, it.serverUrl, availability) }
        }
        .distinctUntilChanged()
