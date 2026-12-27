package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedLinkFieldType
import com.mycorrhizal.crm.data.local.CachedLinkFieldTypeDao
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.canServeSavedData
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Online-first link field type registry access (issue #3870), following the
 * cadence/timeline full-resync pattern: a successful list or reorder replaces
 * the cached rows; writes mirror the returned record. A connectivity-class
 * failed fetch answers from non-empty cached rows, flagged `servedFromCache` so
 * the screen knows it is read-only offline (issue #3876); auth, forbidden and
 * not-found failures never fall back. A successful empty list remains valid
 * (the server seeds defaults on first call).
 */
class LinkFieldTypeRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedLinkFieldTypeDao,
    private val guard: CacheSessionGuard
) : LinkFieldTypeRepository {

    override suspend fun list(): Result<List<LinkFieldType>> {
        val epoch = guard.epoch()
        val result = apiClient.listLinkFieldTypes()
        val response = result.getOrNull()
        if (response != null) {
            replaceCache(response.linkFieldTypes, epoch)
            return Result.success(response.linkFieldTypes)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val cached = guard.writeIfCurrent(epoch) { dao.getAll() }
            if (!cached.isNullOrEmpty()) {
                return Result.success(cached.map { it.toModel().copy(servedFromCache = true) })
            }
        }
        return Result.failure(error)
    }

    override fun observe(): Flow<List<LinkFieldType>> =
        dao.observeAll().map { rows -> rows.map { it.toModel() } }

    override suspend fun create(input: LinkFieldTypeInput): Result<LinkFieldType> {
        val epoch = guard.epoch()
        val result = apiClient.createLinkFieldType(input)
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { dao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun update(id: String, input: LinkFieldTypeInput): Result<LinkFieldType> {
        val epoch = guard.epoch()
        val result = apiClient.updateLinkFieldType(id, input)
        result.getOrNull()?.let { guard.writeIfCurrent(epoch) { dao.upsert(it.toCached()) } }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteLinkFieldType(id)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.deleteById(id) }
        return result
    }

    override suspend fun reorder(ids: List<String>): Result<List<LinkFieldType>> {
        val epoch = guard.epoch()
        val result = apiClient.reorderLinkFieldTypes(ids)
        val response = result.getOrNull()
        if (response != null) {
            replaceCache(response.linkFieldTypes, epoch)
        }
        return result.map { it.linkFieldTypes }
    }

    private suspend fun replaceCache(types: List<LinkFieldType>, epoch: Long) {
        guard.writeIfCurrent(epoch) { dao.replaceAll(types.map { it.toCached() }) }
    }

    private fun LinkFieldType.toCached(): CachedLinkFieldType = CachedLinkFieldType(
        id = id,
        name = name,
        protocol = protocol,
        category = category,
        icon = icon,
        isDefault = isDefault,
        position = position
    )

    private fun CachedLinkFieldType.toModel(): LinkFieldType = LinkFieldType(
        id = id,
        name = name,
        protocol = protocol,
        category = category,
        icon = icon,
        isDefault = isDefault,
        position = position
    )
}
