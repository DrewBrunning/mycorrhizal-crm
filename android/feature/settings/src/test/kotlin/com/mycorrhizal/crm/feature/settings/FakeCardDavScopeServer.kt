package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.CardDavSyncScopeRepository
import com.mycorrhizal.crm.domain.repository.CircleRepository
import com.mycorrhizal.crm.model.network.CardDavSyncScope
import com.mycorrhizal.crm.model.network.CardDavSyncScopeInput
import com.mycorrhizal.crm.model.network.CardDavSyncScopePreview
import com.mycorrhizal.crm.model.network.CardDavSyncScopeWarning
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

/**
 * Issue #3900: one account's CardDAV sync scope and circles, answering like the server
 * (carddav_sync_scope.go in backend/services). It has 80 contacts: 12 in Family, 5 in Work, 1 in
 * Friends, nobody in two of them. A scope that breaks a rule, or names a circle that does not
 * exist, is a 400 for the preview and for the save.
 */
internal class FakeCardDavScopeServer(
    var scope: CardDavSyncScopeInput = ALL,
    var circles: List<Circle> = listOf(family, friends, work)
) : CardDavSyncScopeRepository {

    /** Every scope sent, refused ones included. */
    val saves = mutableListOf<CardDavSyncScopeInput>()
    val previews = mutableListOf<CardDavSyncScopeInput>()

    var totalCount = 80
    val members = mutableMapOf(family.id to 12, friends.id to 1, work.id to 5)

    var scopeError: ApiError? = null
    var circlesError: ApiError? = null
    var previewError: ApiError? = null
    var saveError: ApiError? = null

    /** Warnings of the preview's or the scope's answer, instead of the real ones. */
    var previewWarnings: List<CardDavSyncScopeWarning>? = null
    var scopeWarnings: List<CardDavSyncScopeWarning>? = null

    /** False for an older server, whose preview has no `removed_count`. */
    var reportsRemovedCount = true

    /** What the server stores instead of what was sent. */
    var storedInstead: CardDavSyncScopeInput? = null

    /** While set, a call waits for it after it is recorded; its answer is from before the wait. */
    var scopeGate: CompletableDeferred<Unit>? = null
    var circlesGate: CompletableDeferred<Unit>? = null
    var previewGate: CompletableDeferred<Unit>? = null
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

    fun viewModel() = CardDavSyncScopeViewModel(this, circleRepository)

    fun inScope(scope: CardDavSyncScopeInput): Int {
        val inCircles = scope.circleIds.distinct().sumOf { members[it] ?: 0 }
        return when (scope.mode) {
            "include" -> inCircles
            "exclude" -> totalCount - inCircles
            else -> totalCount
        }
    }

    override suspend fun get(): Result<CardDavSyncScope> {
        scopeGate?.await()
        return answer(scopeError) { stored() }
    }

    override suspend fun preview(input: CardDavSyncScopeInput): Result<CardDavSyncScopePreview> {
        previews += input
        val result = answer(previewError ?: refusal(input)) {
            CardDavSyncScopePreview(
                mode = input.mode,
                circleIds = input.circleIds.distinct().sorted(),
                inScopeCount = inScope(input),
                totalCount = totalCount,
                warnings = previewWarnings ?: warningsOf(input),
                removedCount = if (reportsRemovedCount) removedBy(input) else null
            )
        }
        previewGate?.await()
        return result
    }

    override suspend fun save(input: CardDavSyncScopeInput): Result<CardDavSyncScope> {
        saves += input
        saveGate?.await()
        return answer(saveError ?: refusal(input)) {
            scope = storedInstead ?: input.copy(circleIds = input.circleIds.distinct().sorted())
            stored()
        }
    }

    /**
     * The contacts the stored scope serves and [input] does not. No contact is in two circles here;
     * the null key stands for the contacts in none.
     */
    private fun removedBy(input: CardDavSyncScopeInput): Int {
        val groups = mapOf<String?, Int>(null to totalCount - members.values.sum()) + members
        return groups.filterKeys { serves(scope, it) && !serves(input, it) }.values.sum()
    }

    private fun serves(scope: CardDavSyncScopeInput, circleId: String?) = when (scope.mode) {
        "include" -> circleId in scope.circleIds
        "exclude" -> circleId !in scope.circleIds
        else -> true
    }

    private fun stored() = CardDavSyncScope(
        mode = scope.mode,
        circleIds = scope.circleIds,
        defaultCircleId = scope.defaultCircleId,
        updatedAt = null,
        inScopeCount = inScope(scope),
        totalCount = totalCount,
        warnings = scopeWarnings ?: warningsOf(scope)
    )

    private fun warningsOf(scope: CardDavSyncScopeInput): List<CardDavSyncScopeWarning> = when {
        scope.mode == "include" && scope.circleIds.isEmpty() -> listOf(warning("scope_empty"))

        scope.mode == "include" && scope.defaultCircleId == null ->
            listOf(warning("default_circle_missing"))

        scope.mode == "exclude" && scope.circleIds.isEmpty() -> listOf(warning("exclusion_empty"))

        else -> emptyList()
    }

    private fun refusal(sent: CardDavSyncScopeInput): ApiError? {
        val default = sent.defaultCircleId
        val valid = when (sent.mode) {
            "all" -> sent.circleIds.isEmpty() && default == null
            "include" -> default != null && default in sent.circleIds
            "exclude" -> sent.circleIds.isNotEmpty() && default !in sent.circleIds
            else -> false
        }
        val known = circles.map { it.id }.containsAll(sent.circleIds + listOfNotNull(default))
        return if (valid && known) null else ApiError.Client(400, RAW_SERVER_TEXT)
    }

    private fun <T> answer(error: ApiError?, value: () -> T): Result<T> =
        if (error != null) Result.failure(error) else Result.success(value())

    companion object {
        /** English developer text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        val ALL = CardDavSyncScopeInput("all", emptyList(), null)

        val family = Circle(id = "c1-family", name = "Family")
        val friends = Circle(id = "c2-friends", name = "Friends")
        val work = Circle(id = "c3-work", name = "Work")

        fun include(vararg circles: Circle, default: Circle?) =
            CardDavSyncScopeInput("include", circles.map { it.id }, default?.id)

        fun exclude(vararg circles: Circle, default: Circle? = null) =
            CardDavSyncScopeInput("exclude", circles.map { it.id }, default?.id)

        fun warning(code: String) = CardDavSyncScopeWarning(code, RAW_SERVER_TEXT)

        /** [count] circles: "Circle 1" with the id "id-1", and so on. */
        fun manyCircles(count: Int) = (1..count).map { Circle(id = "id-$it", name = "Circle $it") }

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)
    }
}
