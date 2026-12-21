package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import kotlinx.coroutines.flow.Flow

/**
 * The user's link field types registry (issue #3870): online-first, mirrored
 * into the Room cache for offline reads. Defaults are seeded server-side on
 * the first list call, so an empty list after a successful fetch is valid.
 */
interface LinkFieldTypeRepository {
    /** Fetch the registry, replacing the cache; falls back to non-empty cached rows on failure. */
    suspend fun list(): Result<List<LinkFieldType>>

    /** Observe the cached registry ordered by position, then name. */
    fun observe(): Flow<List<LinkFieldType>>

    suspend fun create(input: LinkFieldTypeInput): Result<LinkFieldType>

    suspend fun update(id: String, input: LinkFieldTypeInput): Result<LinkFieldType>

    suspend fun delete(id: String): Result<Unit>

    /** Persist a new order for every type id; replaces the cache from the response. */
    suspend fun reorder(ids: List<String>): Result<List<LinkFieldType>>
}
