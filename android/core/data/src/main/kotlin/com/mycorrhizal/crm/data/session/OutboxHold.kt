package com.mycorrhizal.crm.data.session

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Issue #4340: pauses the periodic outbox sync while an account move runs, so a call
 * or text captured after the export is not saved to the copy that is about to be
 * archived. Changing the active profile releases it. In memory only: a restart
 * always releases it.
 */
@Singleton
class OutboxHold @Inject constructor() {
    @Volatile
    var isHeld: Boolean = false
        private set

    fun hold() {
        isHeld = true
    }

    fun release() {
        isHeld = false
    }
}
