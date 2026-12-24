package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.domain.repository.FeedRepository
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedCreateResponse
import com.mycorrhizal.crm.model.network.FeedInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.BaseUrlProvider
import com.mycorrhizal.crm.network.toApiError
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Issue #3902: private Atom feed management, thin over [ApiClient].
 *
 * Create and rotate return the subscription address once. When the server answers a
 * relative path (because its FRONTEND_URL is the dev sentinel `*`), it is resolved
 * against the active server's origin — scheme, host and port only, dropping any path
 * just as [com.mycorrhizal.crm.network.BaseUrlInterceptor] does for API calls. The
 * address is never logged here.
 */
@Singleton
class FeedRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val baseUrlProvider: BaseUrlProvider
) : FeedRepository {

    override suspend fun list(): Result<List<Feed>> = apiClient.listFeeds().mapError()

    override suspend fun create(input: FeedInput): Result<FeedCreateResponse> =
        issue { apiClient.createFeed(input) }

    override suspend fun rotate(id: String): Result<FeedCreateResponse> =
        issue { apiClient.rotateFeed(id) }

    /** The server is read before the call: the user can switch to another one while it runs. */
    private suspend fun issue(
        call: suspend () -> Result<FeedCreateResponse>
    ): Result<FeedCreateResponse> {
        val server = baseUrlProvider.baseUrl()
        return call().mapError().map { it.copy(url = resolveAddress(it.url, server)) }
    }

    override suspend fun revoke(id: String): Result<Unit> = apiClient.revokeFeed(id).mapError()

    override suspend fun revokeAll(): Result<Int> = apiClient.revokeAllFeeds().mapError()

    private fun resolveAddress(url: String, server: String): String {
        if (!url.startsWith("/")) return url
        val base = server.toHttpUrlOrNull() ?: return url
        val defaultPort = HttpUrl.defaultPort(base.scheme)
        val port = if (base.port != defaultPort) ":${base.port}" else ""
        return "${base.scheme}://${base.host}$port$url"
    }

    private fun <T> Result<T>.mapError(): Result<T> =
        fold(onSuccess = { Result.success(it) }, onFailure = { Result.failure(it.toApiError()) })
}
