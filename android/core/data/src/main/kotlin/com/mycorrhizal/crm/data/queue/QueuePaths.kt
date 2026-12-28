package com.mycorrhizal.crm.data.queue

/** Where a queued create is posted. */
internal object QueuePaths {
    const val ACTIVITIES = "/api/v1/activities"

    fun note(contactId: Int?): String =
        if (contactId == null) "/api/v1/notes" else "/api/v1/contacts/$contactId/notes"
}
