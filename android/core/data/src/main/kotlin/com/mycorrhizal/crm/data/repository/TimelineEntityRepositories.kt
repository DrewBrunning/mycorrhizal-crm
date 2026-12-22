package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheSyncState
import com.mycorrhizal.crm.data.local.CachedConversationAgenda
import com.mycorrhizal.crm.data.local.CachedConversationAgendaDao
import com.mycorrhizal.crm.data.local.CachedGift
import com.mycorrhizal.crm.data.local.CachedGiftDao
import com.mycorrhizal.crm.data.local.CachedLifeEvent
import com.mycorrhizal.crm.data.local.CachedLifeEventDao
import com.mycorrhizal.crm.data.local.CachedPreference
import com.mycorrhizal.crm.data.local.CachedPreferenceDao
import com.mycorrhizal.crm.domain.repository.ConversationAgendaRepository
import com.mycorrhizal.crm.domain.repository.GiftRepository
import com.mycorrhizal.crm.domain.repository.LifeEventRepository
import com.mycorrhizal.crm.domain.repository.PreferenceRepository
import com.mycorrhizal.crm.model.network.ConversationAgenda
import com.mycorrhizal.crm.model.network.ConversationAgendaInput
import com.mycorrhizal.crm.model.network.Gift
import com.mycorrhizal.crm.model.network.GiftInput
import com.mycorrhizal.crm.model.network.LifeEvent
import com.mycorrhizal.crm.model.network.LifeEventInput
import com.mycorrhizal.crm.model.network.Preference
import com.mycorrhizal.crm.model.network.PreferenceInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.canServeSavedData
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import java.time.Clock
import java.time.Instant
import javax.inject.Inject

/**
 * Online-first access for the four contact-scoped timeline entities. Each list
 * is full-resync for the contact, so fetching replaces the cached rows; writes
 * mirror the returned record. All are user-authored content (soft delete
 * server-side), so the cache keeps tombstones for the `?since=` feed.
 */
class LifeEventRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedLifeEventDao
) : LifeEventRepository {
    override suspend fun listForContact(entityId: String): Result<List<LifeEvent>> {
        val result = apiClient.listLifeEvents(entityId = entityId)
        val page = result.getOrNull()
        if (page != null) {
            dao.deleteForContact(entityId)
            dao.upsertAll(
                page.lifeEvents.filterNot { it.deleted == true }.map { it.toCached(entityId) }
            )
        }
        return result.map { page -> page.lifeEvents }
    }

    override suspend fun create(input: LifeEventInput): Result<LifeEvent> {
        val result = apiClient.createLifeEvent(input)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun update(
        id: String,
        input: LifeEventInput,
        revision: Int?
    ): Result<LifeEvent> {
        val result = apiClient.updateLifeEvent(id, input, revision)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun delete(id: String, revision: Int?): Result<Unit> {
        val result = apiClient.deleteLifeEvent(id, revision)
        if (result.isSuccess) dao.deleteById(id)
        return result
    }

    private fun LifeEvent.toCached(entityId: String): CachedLifeEvent = CachedLifeEvent(
        id = id,
        entityId = entityId,
        type = type,
        category = category,
        date = date?.let { listOfNotNull(it.year, it.month, it.day).joinToString("-") },
        description = description,
        remind = remind,
        updatedAt = updatedAt
    )
}

/**
 * Online-first gift access (ADR 0048). The cache stores the full server shape
 * (SQLCipher-encrypted); a connectivity-class failure on the list serves the
 * saved rows flagged `servedFromCache` with the last-sync timestamp.
 */
class GiftRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedGiftDao,
    private val clock: Clock
) : GiftRepository {

    constructor(apiClient: ApiClient, dao: CachedGiftDao) : this(
        apiClient,
        dao,
        Clock.systemUTC()
    )

    override suspend fun listForContact(entityId: String): Result<List<Gift>> {
        val result = apiClient.listGifts(entityId = entityId)
        val page = result.getOrNull()
        if (page != null) {
            dao.replaceForContact(
                entityId,
                page.gifts.filterNot { it.deleted == true }.map { it.toCached(entityId) }
            )
            recordSuccess()
            return Result.success(page.gifts)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = dao.getForContact(entityId)
            if (saved.isNotEmpty()) {
                val sync = recordAttempt("cached")
                return Result.success(
                    saved.map {
                        it.toGift(
                            servedFromCache = true,
                            lastSyncedAt = sync?.lastSyncedAt
                        )
                    }
                )
            }
        }
        recordAttempt("error")
        return Result.failure(error)
    }

    override suspend fun create(input: GiftInput): Result<Gift> {
        val result = apiClient.createGift(input)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun update(id: String, input: GiftInput): Result<Gift> {
        val result = apiClient.updateGift(id, input)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val result = apiClient.deleteGift(id)
        if (result.isSuccess) dao.deleteById(id)
        return result
    }

    private suspend fun recordSuccess() {
        val now = Instant.now(clock).toString()
        val existing = dao.getSyncState(CacheSurfaces.GIFTS)
        dao.upsertSyncState(
            (existing ?: CacheSyncState(surface = CacheSurfaces.GIFTS)).copy(
                lastSyncedAt = now,
                lastAttemptAt = now,
                lastResult = "success",
                rowCount = dao.count(),
                approxBytes = dao.approxBytes()
            )
        )
    }

    private suspend fun recordAttempt(result: String): CacheSyncState? {
        val existing = dao.getSyncState(CacheSurfaces.GIFTS)
        val updated = (existing ?: CacheSyncState(surface = CacheSurfaces.GIFTS)).copy(
            lastAttemptAt = Instant.now(clock).toString(),
            lastResult = result,
            rowCount = dao.count(),
            approxBytes = dao.approxBytes()
        )
        dao.upsertSyncState(updated)
        return existing
    }

    private fun Gift.toCached(entityId: String): CachedGift = CachedGift(
        id = id,
        entityId = entityId.ifBlank { this.entityId },
        status = status,
        occasion = occasion,
        description = description,
        updatedAt = updatedAt ?: createdAt,
        deleted = deleted ?: false,
        url = url,
        notes = notes,
        date = date,
        valueCents = valueCents,
        currency = currency,
        lifeEventId = lifeEventId,
        activityId = activityId
    )

    private fun CachedGift.toGift(
        servedFromCache: Boolean = false,
        lastSyncedAt: String? = null
    ): Gift = Gift(
        id = id,
        createdAt = updatedAt,
        updatedAt = updatedAt,
        entityId = entityId,
        status = status,
        occasion = occasion,
        description = description,
        url = url,
        notes = notes,
        date = date,
        valueCents = valueCents,
        currency = currency,
        lifeEventId = lifeEventId,
        activityId = activityId,
        deleted = deleted,
        servedFromCache = servedFromCache,
        lastSyncedAt = lastSyncedAt
    )
}

class PreferenceRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedPreferenceDao
) : PreferenceRepository {
    override suspend fun listForContact(entityId: String): Result<List<Preference>> {
        val result = apiClient.listPreferences(entityId = entityId)
        val page = result.getOrNull()
        if (page != null) {
            dao.deleteForContact(entityId)
            dao.upsertAll(
                page.preferences.filterNot { it.deleted == true }.map { it.toCached(entityId) }
            )
        }
        return result.map { page -> page.preferences }
    }

    override suspend fun create(input: PreferenceInput): Result<Preference> {
        val result = apiClient.createPreference(input)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun update(id: String, input: PreferenceInput): Result<Preference> {
        val result = apiClient.updatePreference(id, input)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val result = apiClient.deletePreference(id)
        if (result.isSuccess) dao.deleteById(id)
        return result
    }

    private fun Preference.toCached(entityId: String): CachedPreference = CachedPreference(
        id = id,
        entityId = entityId,
        category = category,
        key = key,
        value = value,
        sensitivity = sensitivity,
        updatedAt = updatedAt
    )
}

class ConversationAgendaRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedConversationAgendaDao
) : ConversationAgendaRepository {
    override suspend fun listForContact(entityId: String): Result<List<ConversationAgenda>> {
        val result = apiClient.listConversationAgenda(entityId = entityId)
        val page = result.getOrNull()
        if (page != null) {
            dao.deleteForContact(entityId)
            dao.upsertAll(
                page.conversationAgenda.filterNot { it.deleted == true }.map {
                    it.toCached(
                        entityId
                    )
                }
            )
        }
        return result.map { page -> page.conversationAgenda }
    }

    override suspend fun create(input: ConversationAgendaInput): Result<ConversationAgenda> {
        val result = apiClient.createConversationAgenda(input)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun update(
        id: String,
        input: ConversationAgendaInput
    ): Result<ConversationAgenda> {
        val result = apiClient.updateConversationAgenda(id, input)
        result.getOrNull()?.let { dao.upsert(it.toCached(input.entityId)) }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val result = apiClient.deleteConversationAgenda(id)
        if (result.isSuccess) dao.deleteById(id)
        return result
    }

    override suspend fun discuss(id: String, activityId: Int?): Result<ConversationAgenda> {
        val result = apiClient.discussConversationAgenda(id, activityId)
        result.getOrNull()?.let { dao.upsert(it.toCached(it.entityId)) }
        return result
    }

    private fun ConversationAgenda.toCached(entityId: String): CachedConversationAgenda =
        CachedConversationAgenda(
            id = id,
            entityId = entityId,
            content = content,
            referenceUrl = referenceUrl,
            discussedAt = discussedAt,
            updatedAt = updatedAt
        )
}
