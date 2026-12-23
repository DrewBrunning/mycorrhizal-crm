package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.BirthdayFilterRepository
import com.mycorrhizal.crm.model.network.BirthdayFilter
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.toApiError
import javax.inject.Inject
import javax.inject.Singleton

/** Issue #3899: reading and replacing the birthday filter, thin over [ApiClient]. */
@Singleton
class BirthdayFilterRepositoryImpl @Inject constructor(private val apiClient: ApiClient) :
    BirthdayFilterRepository {

    override suspend fun get(): Result<BirthdayFilter> = apiClient.getBirthdayFilter().mapError()

    override suspend fun save(filter: BirthdayFilter): Result<BirthdayFilter> =
        apiClient.saveBirthdayFilter(filter).mapError()

    private fun <T> Result<T>.mapError(): Result<T> =
        fold(onSuccess = { Result.success(it) }, onFailure = { Result.failure(it.toApiError()) })
}
