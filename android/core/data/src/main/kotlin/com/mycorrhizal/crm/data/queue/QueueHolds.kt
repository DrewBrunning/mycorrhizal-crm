package com.mycorrhizal.crm.data.queue

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The items an open editor holds, which the sender leaves alone (ADR 0052). In memory only, so a
 * dead process releases them.
 */
@Singleton
class QueueHolds @Inject constructor() {
    private val held = ConcurrentHashMap.newKeySet<String>()

    fun hold(localId: String) {
        held.add(localId)
    }

    fun release(localId: String) {
        held.remove(localId)
    }

    fun isHeld(localId: String): Boolean = localId in held
}
