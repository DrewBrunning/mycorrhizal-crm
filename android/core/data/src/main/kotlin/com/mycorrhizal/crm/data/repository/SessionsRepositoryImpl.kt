package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.SessionsRepository
import com.mycorrhizal.crm.model.network.SessionInfo
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.toApiError
import javax.inject.Inject
import javax.inject.Singleton

/** Issue #3896: active-session list, one revoke and "revoke the others", thin over [ApiClient]. */
@Singleton
class SessionsRepositoryImpl @Inject constructor(private val apiClient: ApiClient) :
    SessionsRepository {

    override suspend fun list(): Result<List<SessionInfo>> = apiClient.listSessions().mapError()

    override suspend fun revoke(id: String): Result<Unit> = apiClient.revokeSession(id).mapError()

    override suspend fun revokeOthers(): Result<Int> = apiClient.revokeOtherSessions().mapError()

    private fun <T> Result<T>.mapError(): Result<T> =
        fold(onSuccess = { Result.success(it) }, onFailure = { Result.failure(it.toApiError()) })
}
