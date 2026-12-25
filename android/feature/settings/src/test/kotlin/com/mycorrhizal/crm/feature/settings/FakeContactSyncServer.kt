package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.CalendarSubscriptionRepository
import com.mycorrhizal.crm.domain.repository.ContactSubscriptionRepository
import com.mycorrhizal.crm.model.network.CalendarSubscription
import com.mycorrhizal.crm.model.network.ContactSubscription
import com.mycorrhizal.crm.model.network.ContactSubscriptionInput
import com.mycorrhizal.crm.model.network.ContactSyncResult
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.mockk
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import kotlinx.coroutines.CompletableDeferred

/**
 * Issue #3901: one account's CardDAV address books, answering like the server
 * (contact_subscription_controller.go). An update replaces the user name even when it is left out,
 * keeps the password unless one is sent or it is cleared, lets a clear win over a new password, and
 * refuses to take a stored password along to another server.
 */
internal class FakeContactSyncServer(
    books: List<ContactSubscription> = listOf(family()),
    calendars: List<CalendarSubscription> = emptyList()
) : ContactSubscriptionRepository {

    data class Update(val id: Int, val input: ContactSubscriptionInput)

    /** Every request, refused ones included; [lists] counts the reads. */
    val creates = mutableListOf<ContactSubscriptionInput>()
    val updates = mutableListOf<Update>()
    val deletes = mutableListOf<Int>()
    val syncs = mutableListOf<Int>()
    var lists = 0

    var books: List<ContactSubscription> = books
        private set

    /** The stored passwords by id. */
    val passwords = books.filter { it.hasPassword }
        .associate { it.id to STORED_PASSWORD }.toMutableMap()

    var counts = ContactSyncResult(created = 3, updated = 2, archived = 1, skipped = 4)

    var listError: ApiError? = null
    var createError: ApiError? = null
    var updateError: ApiError? = null
    var deleteError: ApiError? = null
    var syncError: ApiError? = null

    /** While set, a write is carried out but its answer never arrives. */
    var lostAnswer: ApiError? = null

    /** While set, a call waits for it after it is recorded and before it does anything. */
    var listGate: CompletableDeferred<Unit>? = null
    var saveGate: CompletableDeferred<Unit>? = null
    var deleteGate: CompletableDeferred<Unit>? = null
    val syncGates = mutableMapOf<Int, CompletableDeferred<Unit>>()

    /** Anything but reading the calendars fails the test. */
    private val calendarRepository = mockk<CalendarSubscriptionRepository> {
        coEvery { list() } returns Result.success(calendars)
    }

    fun viewModel() = CalendarSyncViewModel(calendarRepository, this)

    fun book(id: Int) = books.single { it.id == id }

    /** Someone else, such as the web app, deletes the address book. */
    fun deleteElsewhere(id: Int) {
        books = books.filterNot { it.id == id }
        passwords -= id
    }

    override suspend fun list(): Result<List<ContactSubscription>> {
        lists++
        // The server reads at once; only the answer is held back.
        val read = books
        val error = listError
        listGate?.await()
        return answer(error) { read }
    }

    override suspend fun create(input: ContactSubscriptionInput): Result<ContactSubscription> {
        creates += input
        saveGate?.await()
        return written(createError ?: refusal(input)) {
            val id = (books.maxOfOrNull { it.id } ?: 0) + 1
            input.password?.takeIf { it.isNotEmpty() }?.let { passwords[id] = it }
            store(
                ContactSubscription(
                    id = id,
                    name = input.name,
                    url = input.url,
                    username = input.username.orEmpty(),
                    syncEnabled = input.syncEnabled != false
                )
            )
        }
    }

    override suspend fun update(
        id: Int,
        input: ContactSubscriptionInput
    ): Result<ContactSubscription> {
        updates += Update(id, input)
        saveGate?.await()
        return written(updateError ?: missing(id) ?: refusal(input) ?: movesPassword(id, input)) {
            val password = input.password.orEmpty()
            if (input.clearPassword == true) {
                passwords -= id
            } else if (password.isNotEmpty()) {
                passwords[id] = password
            }
            val old = book(id)
            store(
                old.copy(
                    name = input.name,
                    url = input.url,
                    username = input.username.orEmpty(),
                    syncEnabled = input.syncEnabled ?: old.syncEnabled
                )
            )
        }
    }

    override suspend fun delete(id: Int): Result<Unit> {
        deletes += id
        deleteGate?.await()
        return written(deleteError ?: missing(id)) { deleteElsewhere(id) }
    }

    /** A sync that fails is recorded in the address book, like a good one. */
    override suspend fun sync(id: Int): Result<ContactSyncResult> {
        syncs += id
        syncGates[id]?.await()
        val error = missing(id)
        if (error == null) {
            val failed = syncError != null
            store(
                book(id).copy(
                    lastSyncedAt = if (failed) book(id).lastSyncedAt else SYNCED_AT,
                    lastSyncStatus = if (failed) "error" else "success"
                )
            )
        }
        return answer(error ?: syncError) { counts }
    }

    private fun store(book: ContactSubscription): ContactSubscription {
        val stored = book.copy(hasPassword = book.id in passwords)
        books = if (books.any { it.id == stored.id }) {
            books.map { if (it.id == stored.id) stored else it }
        } else {
            books + stored
        }
        return stored
    }

    private fun missing(id: Int): ApiError? = if (books.any { it.id == id }) {
        null
    } else {
        ApiError.Client(
            404,
            RAW_SERVER_TEXT,
            ErrorReason(ErrorReasonCode.CONTACT_SUBSCRIPTION_NOT_FOUND, emptyMap())
        )
    }

    private fun refusal(sent: ContactSubscriptionInput): ApiError? = when {
        sent.name.length !in 1..100 || sent.url.length !in 1..2048 ||
            sent.username.orEmpty().length > 200 || sent.password.orEmpty().length > 500 ->
            ApiError.Client(400, RAW_SERVER_TEXT)

        URI(sent.url).scheme?.lowercase() !in listOf("http", "https") -> ApiError.Client(
            400,
            RAW_SERVER_TEXT,
            ErrorReason(ErrorReasonCode.CONTACT_SUBSCRIPTION_URL_SCHEME_INVALID, emptyMap())
        )

        else -> null
    }

    private fun movesPassword(id: Int, sent: ContactSubscriptionInput): ApiError? {
        val keeps = id in passwords && sent.password.isNullOrEmpty() && sent.clearPassword != true
        return if (keeps && origin(sent.url) != origin(book(id).url)) {
            ApiError.Client(
                400,
                RAW_SERVER_TEXT,
                ErrorReason(ErrorReasonCode.INTEGRATION_PASSWORD_REENTRY_REQUIRED, emptyMap())
            )
        } else {
            null
        }
    }

    private fun origin(url: String) = URI(url).run { Triple(scheme.lowercase(), host, port) }

    private fun <T> written(error: ApiError?, write: () -> T): Result<T> {
        val result = answer(error, write)
        val lost = lostAnswer
        return if (result.isSuccess && lost != null) Result.failure(lost) else result
    }

    private fun <T> answer(error: ApiError?, value: () -> T): Result<T> =
        if (error != null) Result.failure(error) else Result.success(value())

    companion object {
        /** English developer text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        const val STORED_PASSWORD = "stored-on-the-server"
        const val NEW_PASSWORD = "fake-new-password"
        const val SYNCED_AT = "2026-12-22T08:15:30Z"
        const val FAMILY_URL = "https://dav.example.com/addressbooks/family/"
        const val WORK_URL = "https://work.example.com/dav/contacts/"

        /** A protected address book that has never been synced. */
        fun family() = ContactSubscription(
            id = 1,
            name = "Family",
            url = FAMILY_URL,
            username = "drew",
            hasPassword = true,
            syncEnabled = true
        )

        /** An open one that is left out of automatic syncs. */
        fun work() = ContactSubscription(id = 2, name = "Work", url = WORK_URL, syncEnabled = false)

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun timeout(): ApiError = ApiError.Timeout(SocketTimeoutException("120 s"))

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)

        fun loginRefused(): ApiError = ApiError.Server(
            502,
            RAW_SERVER_TEXT,
            reason = ErrorReason(ErrorReasonCode.CONTACT_SUBSCRIPTION_AUTH_FAILED, emptyMap())
        )
    }
}
