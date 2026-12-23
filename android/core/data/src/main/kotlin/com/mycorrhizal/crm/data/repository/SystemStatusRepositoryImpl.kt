package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.SystemStatusRepository
import com.mycorrhizal.crm.model.network.SystemStatusResponse
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.toApiError
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Issue #3903: the admin system-status snapshot, thin over [ApiClient]. Failures are
 * mapped to [com.mycorrhizal.crm.network.ApiError] so the screen can word them.
 */
@Singleton
class SystemStatusRepositoryImpl @Inject constructor(private val apiClient: ApiClient) :
    SystemStatusRepository {

    override suspend fun get(): Result<SystemStatusResponse> =
        apiClient.getSystemStatus().mapError()

    private fun <T> Result<T>.mapError(): Result<T> =
        fold(onSuccess = { Result.success(it) }, onFailure = { Result.failure(it.toApiError()) })
}
