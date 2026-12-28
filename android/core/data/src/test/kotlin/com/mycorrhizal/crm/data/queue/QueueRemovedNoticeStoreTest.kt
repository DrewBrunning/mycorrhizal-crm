package com.mycorrhizal.crm.data.queue

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QueueRemovedNoticeStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val store by lazy {
        DataStoreQueueRemovedNoticeStore(
            PreferenceDataStoreFactory.create(scope = scope) {
                File(folder.root, "notices.preferences_pb")
            }
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private suspend fun all() = store.notices.first().sortedBy { it.ownerKey }

    @Test
    fun `a notice is kept until it is deleted, one per owner`() = runBlocking {
        store.save(QueueRemovedNotice("p1:1", 3, 1_000))
        store.save(QueueRemovedNotice("p1:2", 1, 2_000))
        store.save(QueueRemovedNotice("p1:1", 4, 3_000))

        assertEquals(
            listOf(QueueRemovedNotice("p1:1", 4, 3_000), QueueRemovedNotice("p1:2", 1, 2_000)),
            all()
        )

        store.delete("p1:1")

        assertEquals(listOf(QueueRemovedNotice("p1:2", 1, 2_000)), all())
    }

    @Test
    fun `removing a profile drops only its own notices`() = runBlocking {
        store.save(QueueRemovedNotice("p1:1", 3, 1_000))
        store.save(QueueRemovedNotice("p1:2", 1, 1_000))
        store.save(QueueRemovedNotice("p10:1", 2, 1_000))

        store.deleteProfile("p1")

        assertEquals(listOf(QueueRemovedNotice("p10:1", 2, 1_000)), all())
    }
}
