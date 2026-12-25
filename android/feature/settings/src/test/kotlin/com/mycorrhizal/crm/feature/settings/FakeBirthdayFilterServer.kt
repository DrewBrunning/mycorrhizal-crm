package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.BirthdayFilterRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.model.network.BirthdayFilter
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

/**
 * Issue #3899: one account's birthday filter and circles, answering like the server
 * (birthday_filter.go in backend/services): `all` with circles, `include` or `exclude` without any,
 * and an unknown circle are each a 400; a saved selection comes back sorted.
 */
internal class FakeBirthdayFilterServer(
    var filter: BirthdayFilter = ALL,
    var circles: List<Circle> = listOf(family, friends, work)
) : BirthdayFilterRepository {

    /** Every filter sent, refused ones included. */
    val saves = mutableListOf<BirthdayFilter>()

    var filterError: ApiError? = null
    var circlesError: ApiError? = null
    var saveError: ApiError? = null

    /** What the server stores instead of what was sent. */
    var storedInstead: BirthdayFilter? = null

    /** While set, the call waits for it after it is recorded. */
    var filterGate: CompletableDeferred<Unit>? = null
    var circlesGate: CompletableDeferred<Unit>? = null
    var saveGate: CompletableDeferred<Unit>? = null

    /**
     * `list()` answers with its first page of 100 and does not say that there is more, like the
     * real one; only `listAll()` has every circle. Anything else on it fails the test.
     */
    private val circleRepository = mockk<CircleRepository> {
        coEvery { list(any(), any()) } coAnswers {
            circlesGate?.await()
            answer(circlesError) { circles.take(secondArg()) }
        }
        coEvery { listAll() } coAnswers {
            circlesGate?.await()
            answer(circlesError) { circles }
        }
    }

    fun viewModel() = BirthdayFilterViewModel(this, circleRepository)

    override suspend fun get(): Result<BirthdayFilter> {
        filterGate?.await()
        return answer(filterError) { filter }
    }

    override suspend fun save(filter: BirthdayFilter): Result<BirthdayFilter> {
        saves += filter
        saveGate?.await()
        return answer(saveError ?: refusal(filter)) {
            val stored = filter.copy(circleIds = filter.circleIds.distinct().sorted())
            (storedInstead ?: stored).also { this.filter = it }
        }
    }

    private fun refusal(sent: BirthdayFilter): ApiError? {
        val valid = when (sent.mode) {
            "all" -> sent.circleIds.isEmpty()
            "include", "exclude" -> sent.circleIds.isNotEmpty()
            else -> false
        }
        val known = circles.map { it.id }.containsAll(sent.circleIds)
        return if (valid && known) null else ApiError.Client(400, RAW_SERVER_TEXT)
    }

    private fun <T> answer(error: ApiError?, value: () -> T): Result<T> =
        if (error != null) Result.failure(error) else Result.success(value())

    companion object {
        /** English developer text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        val ALL = BirthdayFilter(mode = "all", circleIds = emptyList())

        val family = Circle(id = "c1-family", name = "Family")
        val friends = Circle(id = "c2-friends", name = "Friends")
        val work = Circle(id = "c3-work", name = "Work")

        fun include(vararg circles: Circle) = BirthdayFilter("include", circles.map { it.id })

        fun exclude(vararg circles: Circle) = BirthdayFilter("exclude", circles.map { it.id })

        /** [count] circles: "Circle 1" with the id "id-1", and so on. */
        fun manyCircles(count: Int) = (1..count).map { Circle(id = "id-$it", name = "Circle $it") }

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)
    }
}
