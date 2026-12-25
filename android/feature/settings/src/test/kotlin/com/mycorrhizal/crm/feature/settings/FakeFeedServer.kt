package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.FeedRepository
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.Feed
import com.mycorrhizal.crm.model.network.FeedCreateResponse
import com.mycorrhizal.crm.model.network.FeedInput
import com.mycorrhizal.crm.network.ApiError
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

/**
 * Issue #3902: one account's private feeds, answering like the server (feed_controller.go in
 * backend/controllers). The newest feed comes first. Rotating replaces the feed with a new one, so
 * its id changes and its old address stops working. An address is only in the answer to create and
 * rotate; every one is different.
 */
internal class FakeFeedServer(vararg feeds: Feed) : FeedRepository {

    var feeds: List<Feed> = feeds.toList()
        private set

    /** Every call in order: "list", "create", "rotate <id>", "revoke <id>" and "revokeAll". */
    val calls = mutableListOf<String>()
    val creates = mutableListOf<FeedInput>()

    /** Every address given out, in order. */
    val issued = mutableListOf<String>()

    /** The addresses that still work, by feed id. */
    val working = mutableMapOf<String, String>()

    var listError: ApiError? = null
    var createError: ApiError? = null
    var rotateError: ApiError? = null
    var revokeError: ApiError? = null
    var revokeAllError: ApiError? = null

    /** Create/rotate that changes the server and then loses the answer (decision for #3902). */
    var createLostAnswer: ApiError? = null
    var rotateLostAnswer: ApiError? = null

    /** The count the server answers, when it is not the number of rows on screen. */
    var revokedCount: Int? = null

    /** While set, the call waits for it after it is recorded. */
    var listGate: CompletableDeferred<Unit>? = null
    var createGate: CompletableDeferred<Unit>? = null
    var rotateGate: CompletableDeferred<Unit>? = null
    var revokeGate: CompletableDeferred<Unit>? = null
    var revokeAllGate: CompletableDeferred<Unit>? = null

    fun viewModel(saved: SavedStateHandle = SavedStateHandle()) = FeedsViewModel(this, saved)

    fun count(call: String) = calls.count { it == call }

    fun revokeElsewhere(id: String) {
        feeds = feeds.filterNot { it.id == id }
        working -= id
    }

    /** The list is as it was when it was asked for, however late the answer arrives. */
    override suspend fun list(): Result<List<Feed>> {
        calls += "list"
        val now = feeds
        listGate?.await()
        return answer(listError) { now }
    }

    override suspend fun create(input: FeedInput): Result<FeedCreateResponse> {
        calls += "create"
        creates += input
        createGate?.await()
        createLostAnswer?.let { failure ->
            issue(
                Feed(
                    id = "",
                    name = input.name,
                    kind = input.kind,
                    entityId = input.entityId.orEmpty(),
                    detail = input.detail ?: "headlines",
                    createdAt = "",
                    lastAccessedAt = null
                )
            )
            return Result.failure(failure)
        }
        return answer(createError) {
            issue(
                Feed(
                    id = "",
                    name = input.name,
                    kind = input.kind,
                    entityId = input.entityId.orEmpty(),
                    detail = input.detail ?: "headlines",
                    createdAt = "",
                    lastAccessedAt = null
                )
            )
        }
    }

    override suspend fun rotate(id: String): Result<FeedCreateResponse> {
        calls += "rotate $id"
        rotateGate?.await()
        rotateLostAnswer?.let { failure ->
            val old = feeds.single { it.id == id }
            revokeElsewhere(id)
            issue(old)
            return Result.failure(failure)
        }
        return answer(rotateError ?: missing(id)) {
            val old = feeds.single { it.id == id }
            revokeElsewhere(id)
            issue(old)
        }
    }

    override suspend fun revoke(id: String): Result<Unit> {
        calls += "revoke $id"
        revokeGate?.await()
        return answer(revokeError ?: missing(id)) { revokeElsewhere(id) }
    }

    override suspend fun revokeAll(): Result<Int> {
        calls += "revokeAll"
        revokeAllGate?.await()
        return answer(revokeAllError) {
            val count = feeds.size
            feeds.forEach { revokeElsewhere(it.id) }
            revokedCount ?: count
        }
    }

    private fun issue(feed: Feed): FeedCreateResponse {
        val number = issued.size + 1
        val new = feed.copy(
            id = "new-$number",
            createdAt = "2026-12-22T20:00:0${number}Z",
            lastAccessedAt = null
        )
        val address = address(number)
        feeds = listOf(new) + feeds
        issued += address
        working[new.id] = address
        return FeedCreateResponse(feed = new, url = address)
    }

    private fun missing(id: String): ApiError? = if (feeds.any { it.id == id }) null else notFound()

    private fun <T> answer(error: ApiError?, value: () -> T): Result<T> =
        if (error != null) Result.failure(error) else Result.success(value())

    companion object {
        /** In every address: whatever contains it leaks one. */
        const val TOKEN = "mycorrhizal_feed_fake"

        /** English developer text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        /** The [number]th address the server gives out, starting at 1. */
        fun address(number: Int) =
            "https://crm.example/api/v1/feeds/atom?token=${TOKEN}_$number-end"

        /** A feed of all contacts that no reader has fetched yet. */
        val weekly = Feed(
            id = "f-weekly",
            name = "Weekly",
            kind = "aggregate",
            entityId = "",
            detail = "headlines",
            createdAt = "2026-11-02T08:15:00Z",
            lastAccessedAt = null
        )

        /** A feed of one contact, made on the web. */
        val ada = Feed(
            id = "f-ada",
            name = "Ada",
            kind = "contact",
            entityId = "c3a1f0de-1111-4222-8333-944455556666",
            detail = "full",
            createdAt = "2026-11-01T08:15:00Z",
            lastAccessedAt = "2026-12-22T19:05:42Z"
        )
        val news = weekly.copy(id = "f-news", name = "News", createdAt = "2026-10-01T08:15:00Z")

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun timeout(): ApiError = ApiError.Timeout(java.net.SocketTimeoutException("timed out"))

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)

        fun notFound(): ApiError = ApiError.Client(
            404,
            RAW_SERVER_TEXT,
            ErrorReason(ErrorReasonCode.FEED_NOT_FOUND, emptyMap())
        )
    }
}
