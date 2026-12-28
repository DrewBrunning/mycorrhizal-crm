package com.mycorrhizal.crm.data.queue

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** What another account's sign-in removed: a count and a date, never names or content. */
data class QueueRemovedNotice(val ownerKey: String, val count: Int, val removedAt: Long)

interface QueueRemovedNoticeStore {
    val notices: Flow<List<QueueRemovedNotice>>

    /** Replaces any notice already kept for the same owner. */
    suspend fun save(notice: QueueRemovedNotice)

    suspend fun delete(ownerKey: String)

    suspend fun deleteProfile(profileId: String)
}

/**
 * The `queue_removed_notices` DataStore, one entry per owner key. It holds no names and no
 * content, and no wipe touches it.
 */
class DataStoreQueueRemovedNoticeStore(private val dataStore: DataStore<Preferences>) :
    QueueRemovedNoticeStore {

    override val notices: Flow<List<QueueRemovedNotice>> = dataStore.data.map { prefs ->
        prefs.asMap().mapNotNull { (key, value) -> decode(key.name, value.toString()) }
    }

    override suspend fun save(notice: QueueRemovedNotice) {
        dataStore.edit {
            it[stringPreferencesKey(notice.ownerKey)] = "${notice.count},${notice.removedAt}"
        }
    }

    override suspend fun delete(ownerKey: String) {
        dataStore.edit { it.remove(stringPreferencesKey(ownerKey)) }
    }

    override suspend fun deleteProfile(profileId: String) {
        dataStore.edit { prefs ->
            prefs.asMap().keys
                .filter { it.name.startsWith("$profileId:") }
                .forEach { prefs.remove(it) }
        }
    }

    private fun decode(ownerKey: String, value: String): QueueRemovedNotice? {
        val count = value.substringBefore(',').toIntOrNull()
        val removedAt = value.substringAfter(',').toLongOrNull()
        return if (count == null || removedAt == null) {
            null
        } else {
            QueueRemovedNotice(ownerKey, count, removedAt)
        }
    }
}
