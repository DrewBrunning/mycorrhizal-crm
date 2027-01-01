package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheScopes
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheWriteOrder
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
import com.mycorrhizal.crm.network.ApiError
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
    private val dao: CachedLifeEventDao,
    private val guard: CacheSessionGuard
) : LifeEventRepository {
    override suspend fun listForContact(entityId: String): Result<List<LifeEvent>> {
        val epoch = guard.epoch()
        val result = apiClient.listLifeEvents(entityId = entityId)
        val page = result.getOrNull()
        if (page != null) {
            guard.writeIfCurrent(epoch) {
                dao.deleteForContact(entityId)
                dao.upsertAll(
                    page.lifeEvents.filterNot { it.deleted == true }.map { it.toCached(entityId) }
                )
            }
        }
        return result.map { page -> page.lifeEvents }
    }

    override suspend fun create(input: LifeEventInput): Result<LifeEvent> {
        val epoch = guard.epoch()
        val result = apiClient.createLifeEvent(input)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun update(
        id: String,
        input: LifeEventInput,
        revision: Int?
    ): Result<LifeEvent> {
        val epoch = guard.epoch()
        val result = apiClient.updateLifeEvent(id, input, revision)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun delete(id: String, revision: Int?): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteLifeEvent(id, revision)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.deleteById(id) }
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
    private val clock: Clock,
    private val guard: CacheSessionGuard
) : GiftRepository {

    private val order = CacheWriteOrder<String>()

    constructor(apiClient: ApiClient, dao: CachedGiftDao) : this(
        apiClient,
        dao,
        Clock.systemUTC(),
        CacheSessionGuard()
    )

    override suspend fun listForContact(entityId: String): Result<List<Gift>> {
        val epoch = guard.epoch()
        val ticket = order.ticket()
        val scope = CacheScopes.entity(entityId)
        val gifts = mutableListOf<Gift>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        var failure: Throwable? = null
        do {
            val result = apiClient.listGifts(
                entityId = entityId,
                cursor = cursor,
                limit = CRAWL_PAGE_SIZE
            )
            val page = result.getOrNull()
            if (page == null) {
                failure = result.exceptionOrNull().toApiErrorOrUnknown()
            } else {
                gifts += page.gifts
                cursor = page.nextCursor?.takeIf { it.isNotEmpty() }
                if (cursor != null && !cursors.add(cursor)) {
                    failure = ApiError.Unknown(IllegalStateException("repeating page cursor"))
                }
            }
        } while (failure == null && cursor != null)

        val live = gifts.distinctBy { it.id }
        val cached = live.filterNot { it.deleted == true }.map { it.toCached(entityId) }
        if (failure == null) {
            guard.writeIfCurrent(epoch) {
                if (!order.claimList(scope, ticket)) return@writeIfCurrent
                dao.replaceForContact(entityId, cached, order.newerThan(ticket))
                dao.recordSuccess(
                    CacheSurfaces.GIFTS,
                    scope,
                    Instant.now(clock),
                    dao.count(),
                    dao.approxBytes()
                )
            }
            return Result.success(live)
        }
        // A crawl that stopped early only adds: nothing is removed from the mirror.
        if (cached.isNotEmpty()) {
            guard.writeIfCurrent(epoch) {
                if (!order.claimList(scope, ticket)) return@writeIfCurrent
                val newer = order.newerThan(ticket)
                dao.upsertAll(cached.filterNot { it.id in newer })
            }
        }
        val error = failure.toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = guard.writeIfCurrent(epoch) { savedGifts(entityId, scope) }
            if (!saved.isNullOrEmpty()) return Result.success(saved)
        }
        guard.writeIfCurrent(epoch) { recordAttempt(scope, "error") }
        return Result.failure(error)
    }

    private suspend fun savedGifts(entityId: String, scope: String): List<Gift> {
        val saved = dao.getForContact(entityId)
        if (saved.isEmpty()) return emptyList()
        recordAttempt(scope, "cached")
        val lastSyncedAt = dao.lastSyncedAt(CacheSurfaces.GIFTS, scope)
        return saved.newestFirst().map {
            it.toGift(servedFromCache = true, lastSyncedAt = lastSyncedAt)
        }
    }

    /** The server's list order: last update, then id, both descending. */
    private fun List<CachedGift>.newestFirst(): List<CachedGift> = sortedWith(
        compareByDescending<CachedGift> { instantOrNull(it.updatedAt) ?: Instant.MIN }
            .thenByDescending { it.id }
    )

    override suspend fun create(input: GiftInput): Result<Gift> {
        val epoch = guard.epoch()
        val result = apiClient.createGift(input)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                order.wrote(it.id)
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun update(id: String, input: GiftInput): Result<Gift> {
        val epoch = guard.epoch()
        val result = apiClient.updateGift(id, input)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                order.wrote(it.id)
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteGift(id)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                order.wrote(id)
                dao.deleteById(id)
            }
        }
        return result
    }

    private suspend fun recordAttempt(scope: String, result: String) {
        dao.recordAttempt(
            CacheSurfaces.GIFTS,
            scope,
            result,
            Instant.now(clock),
            dao.count(),
            dao.approxBytes()
        )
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
    private val dao: CachedPreferenceDao,
    private val guard: CacheSessionGuard
) : PreferenceRepository {
    override suspend fun listForContact(entityId: String): Result<List<Preference>> {
        val epoch = guard.epoch()
        val result = apiClient.listPreferences(entityId = entityId)
        val page = result.getOrNull()
        if (page != null) {
            guard.writeIfCurrent(epoch) {
                dao.deleteForContact(entityId)
                dao.upsertAll(
                    page.preferences.filterNot { it.deleted == true }.map { it.toCached(entityId) }
                )
            }
        }
        return result.map { page -> page.preferences }
    }

    override suspend fun create(input: PreferenceInput): Result<Preference> {
        val epoch = guard.epoch()
        val result = apiClient.createPreference(input)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun update(id: String, input: PreferenceInput): Result<Preference> {
        val epoch = guard.epoch()
        val result = apiClient.updatePreference(id, input)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deletePreference(id)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.deleteById(id) }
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
    private val dao: CachedConversationAgendaDao,
    private val guard: CacheSessionGuard
) : ConversationAgendaRepository {
    override suspend fun listForContact(entityId: String): Result<List<ConversationAgenda>> {
        val epoch = guard.epoch()
        val result = apiClient.listConversationAgenda(entityId = entityId)
        val page = result.getOrNull()
        if (page != null) {
            guard.writeIfCurrent(epoch) {
                dao.deleteForContact(entityId)
                dao.upsertAll(
                    page.conversationAgenda
                        .filterNot { it.deleted == true }
                        .map { it.toCached(entityId) }
                )
            }
        }
        return result.map { page -> page.conversationAgenda }
    }

    override suspend fun create(input: ConversationAgendaInput): Result<ConversationAgenda> {
        val epoch = guard.epoch()
        val result = apiClient.createConversationAgenda(input)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun update(
        id: String,
        input: ConversationAgendaInput
    ): Result<ConversationAgenda> {
        val epoch = guard.epoch()
        val result = apiClient.updateConversationAgenda(id, input)
        result.getOrNull()?.let {
            guard.writeIfCurrent(epoch) {
                dao.upsert(
                    it.toCached(input.entityId)
                )
            }
        }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteConversationAgenda(id)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.deleteById(id) }
        return result
    }

    override suspend fun discuss(id: String, activityId: Int?): Result<ConversationAgenda> {
        val epoch = guard.epoch()
        val result = apiClient.discussConversationAgenda(id, activityId)
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { dao.upsert(it.toCached(it.entityId)) } }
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
