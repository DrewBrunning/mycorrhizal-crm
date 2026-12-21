package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CachedLinkFieldType
import com.mycorrhizal.crm.data.local.CachedLinkFieldTypeDao
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.network.ApiClient
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Online-first link field type registry access (issue #3870), following the
 * cadence/timeline full-resync pattern: a successful list or reorder replaces
 * the cached rows; writes mirror the returned record. A failed fetch answers
 * from non-empty cached rows so the registry stays usable offline, while a
 * successful empty list remains valid (the server seeds defaults on first call).
 */
class LinkFieldTypeRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedLinkFieldTypeDao
) : LinkFieldTypeRepository {

    override suspend fun list(): Result<List<LinkFieldType>> {
        val result = apiClient.listLinkFieldTypes()
        val response = result.getOrNull()
        if (response != null) {
            replaceCache(response.linkFieldTypes)
            return Result.success(response.linkFieldTypes)
        }
        val cached = dao.getAll()
        if (cached.isNotEmpty()) {
            return Result.success(cached.map { it.toModel() })
        }
        return result.map { it.linkFieldTypes }
    }

    override fun observe(): Flow<List<LinkFieldType>> =
        dao.observeAll().map { rows -> rows.map { it.toModel() } }

    override suspend fun create(input: LinkFieldTypeInput): Result<LinkFieldType> {
        val result = apiClient.createLinkFieldType(input)
        result.getOrNull()?.let { dao.upsert(it.toCached()) }
        return result
    }

    override suspend fun update(id: String, input: LinkFieldTypeInput): Result<LinkFieldType> {
        val result = apiClient.updateLinkFieldType(id, input)
        result.getOrNull()?.let { dao.upsert(it.toCached()) }
        return result
    }

    override suspend fun delete(id: String): Result<Unit> {
        val result = apiClient.deleteLinkFieldType(id)
        if (result.isSuccess) dao.deleteById(id)
        return result
    }

    override suspend fun reorder(ids: List<String>): Result<List<LinkFieldType>> {
        val result = apiClient.reorderLinkFieldTypes(ids)
        val response = result.getOrNull()
        if (response != null) {
            replaceCache(response.linkFieldTypes)
        }
        return result.map { it.linkFieldTypes }
    }

    private suspend fun replaceCache(types: List<LinkFieldType>) {
        dao.deleteAll()
        dao.upsertAll(types.map { it.toCached() })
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
