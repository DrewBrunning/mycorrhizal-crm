package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedCreateResponse
import com.mycorrhizal.crm.model.network.FeedInput

/**
 * Private Atom feed management (issue #3902; ADR 0030), mirroring web's
 * `frontend/src/api/feeds.ts`. Create and rotate answer with the subscription URL
 * exactly once: it is a credential and must not be logged or persisted beyond the
 * one-shot reveal dialog. Implementations resolve a server-relative URL against the
 * active server's origin.
 */
interface FeedRepository {
    suspend fun list(): Result<List<Feed>>
    suspend fun create(input: FeedInput): Result<FeedCreateResponse>
    suspend fun rotate(id: String): Result<FeedCreateResponse>
    suspend fun revoke(id: String): Result<Unit>
    suspend fun revokeAll(): Result<Int>
}
