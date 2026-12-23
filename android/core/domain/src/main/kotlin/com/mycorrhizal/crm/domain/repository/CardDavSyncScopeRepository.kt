package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.CardDavSyncScope
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopePreview

/**
 * Issue #3900 (web parity: `frontend/src/api/carddavSyncScope.ts`): the account's CardDAV sync
 * scope. [get] reads the stored scope, [preview] computes the counts and warnings of an unsaved
 * selection, and [save] replaces it and returns what the server stored.
 */
interface CardDavSyncScopeRepository {
    suspend fun get(): Result<CardDavSyncScope>

    suspend fun preview(input: CardDavSyncScopeInput): Result<CardDavSyncScopePreview>

    suspend fun save(input: CardDavSyncScopeInput): Result<CardDavSyncScope>
}
