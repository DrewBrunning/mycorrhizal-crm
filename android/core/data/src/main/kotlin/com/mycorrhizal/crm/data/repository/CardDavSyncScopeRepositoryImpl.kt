package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.CardDavSyncScopeRepository
import com.mycorrhizal.crm.model.network.CardDavSyncScope
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopePreview
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.toApiError
import javax.inject.Inject
import javax.inject.Singleton

/** Issue #3900: reading, previewing and replacing the CardDAV sync scope, thin over [ApiClient]. */
@Singleton
class CardDavSyncScopeRepositoryImpl @Inject constructor(private val apiClient: ApiClient) :
    CardDavSyncScopeRepository {

    override suspend fun get(): Result<CardDavSyncScope> =
        apiClient.getCardDavSyncScope().mapError()

    override suspend fun preview(input: CardDavSyncScopeInput): Result<CardDavSyncScopePreview> =
        apiClient.previewCardDavSyncScope(input).mapError()

    override suspend fun save(input: CardDavSyncScopeInput): Result<CardDavSyncScope> =
        apiClient.saveCardDavSyncScope(input).mapError()

    private fun <T> Result<T>.mapError(): Result<T> =
        fold(onSuccess = { Result.success(it) }, onFailure = { Result.failure(it.toApiError()) })
}
