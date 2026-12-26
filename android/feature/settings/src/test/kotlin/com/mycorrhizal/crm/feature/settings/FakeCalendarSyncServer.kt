package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.CalendarSubscriptionRepository
import com.mycorrhizal.crm.domain.repository.ContactSubscriptionRepository
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.CalendarSubscriptionInput
import com.mycorrhizal.crm.model.network.CalendarSyncResult
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred

/**
 * Issue #4036: one account's calendar subscriptions, answering like calendar_controller.go. An
 * update replaces the user name and keeps the password unless one is sent or it is cleared.
 */
internal class FakeCalendarSyncServer(calendars: List<CalendarSubscription> = listOf(team())) :
    CalendarSubscriptionRepository {

    data class Update(val id: Int, val input: CalendarSubscriptionInput)

    val creates = mutableListOf<CalendarSubscriptionInput>()
    val updates = mutableListOf<Update>()
    val deletes = mutableListOf<Int>()
    val syncs = mutableListOf<Int>()
    var lists = 0

    var calendars: List<CalendarSubscription> = calendars
        private set

    var counts = CalendarSyncResult(created = 3, updated = 2, skipped = 4)

    var listError: ApiError? = null
    var createError: ApiError? = null
    var updateError: ApiError? = null
    var deleteError: ApiError? = null
    var syncError: ApiError? = null

    /** While set, a write is carried out but its answer never arrives. */
    var lostAnswer: ApiError? = null

    /** While set, a call waits for it after it is recorded and before it answers. */
    var listGate: CompletableDeferred<Unit>? = null
    var saveGate: CompletableDeferred<Unit>? = null
    var deleteGate: CompletableDeferred<Unit>? = null
    var syncGate: CompletableDeferred<Unit>? = null

    private val contactRepository = mockk<ContactSubscriptionRepository> {
        coEvery { list() } returns Result.success(emptyList())
    }

    fun viewModel() = CalendarSyncViewModel(this, contactRepository)

    fun calendar(id: Int) = calendars.single { it.id == id }

    /** Someone else, such as the web app, deletes the calendar. */
    fun deleteElsewhere(id: Int) {
        calendars = calendars.filterNot { it.id == id }
    }

    override suspend fun list(): Result<List<CalendarSubscription>> {
        lists++
        // The server reads at once; only the answer is held back.
        val read = calendars
        val error = listError
        listGate?.await()
        return answer(error) { read }
    }

    override suspend fun create(input: CalendarSubscriptionInput): Result<CalendarSubscription> {
        creates += input
        saveGate?.await()
        return written(createError) {
            val id = (calendars.maxOfOrNull { it.id } ?: 0) + 1
            store(
                CalendarSubscription(
                    id = id,
                    name = input.name,
                    url = input.url,
                    username = input.username.orEmpty(),
                    hasPassword = !input.password.isNullOrEmpty(),
                    syncEnabled = input.syncEnabled != false
                )
            )
        }
    }

    override suspend fun update(
        id: Int,
        input: CalendarSubscriptionInput
    ): Result<CalendarSubscription> {
        updates += Update(id, input)
        saveGate?.await()
        return written(updateError ?: missing(id)) {
            val old = calendar(id)
            store(
                old.copy(
                    name = input.name,
                    url = input.url,
                    username = input.username.orEmpty(),
                    hasPassword = input.clearPassword != true &&
                        (old.hasPassword || !input.password.isNullOrEmpty())
                )
            )
        }
    }

    override suspend fun delete(id: Int): Result<Unit> {
        deletes += id
        deleteGate?.await()
        return written(deleteError ?: missing(id)) { deleteElsewhere(id) }
    }

    override suspend fun sync(id: Int): Result<CalendarSyncResult> {
        syncs += id
        syncGate?.await()
        return answer(missing(id) ?: syncError) { counts }
    }

    private fun store(calendar: CalendarSubscription): CalendarSubscription {
        calendars = if (calendars.any { it.id == calendar.id }) {
            calendars.map { if (it.id == calendar.id) calendar else it }
        } else {
            calendars + calendar
        }
        return calendar
    }

    private fun missing(id: Int): ApiError? =
        if (calendars.any { it.id == id }) null else ApiError.Client(404, "raw server text")

    private fun <T> written(error: ApiError?, write: () -> T): Result<T> {
        val result = answer(error, write)
        val lost = lostAnswer
        return if (result.isSuccess && lost != null) Result.failure(lost) else result
    }

    private fun <T> answer(error: ApiError?, value: () -> T): Result<T> =
        if (error != null) Result.failure(error) else Result.success(value())

    companion object {
        fun team() = CalendarSubscription(
            id = 1,
            name = "Team",
            url = "https://dav.example.com/team.ics",
            username = "drew",
            hasPassword = true,
            syncEnabled = true
        )

        fun home() = CalendarSubscription(
            id = 2,
            name = "Home",
            url = "https://example.com/home.ics",
            syncEnabled = true
        )
    }
}
