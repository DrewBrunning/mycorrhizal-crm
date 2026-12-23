package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.AuthRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.SessionState
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.network.ApiError
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Issue #3897: one account's "this is me" pointer and its contacts. Like the real repositories, a
 * successful `updateSelfContact` also moves the pointer in the session, and `resolveByUid` leaves
 * out a contact it does not find.
 *
 * Every other repository call fails the test. That matters for `fetchCurrentUser()`: the server
 * answers GET /users/me for an account without a self contact by creating a new one
 * (`EnsureSelfContact` in backend/services/user_service.go), which would undo a Clear until the
 * server fix in #3987 lands.
 */
internal class FakeSelfContactServer(selfUid: String?, vararg contacts: ContactSummary) {

    var contacts: List<ContactSummary> = contacts.toList()

    val session = MutableStateFlow(SessionState(selfContactVCardUid = selfUid))

    /** Every requested pointer, recorded before it is answered; null is a clear. */
    val updates = mutableListOf<String?>()

    /** The argument of every `resolveByUid`, recorded before it is answered. */
    val lookups = mutableListOf<List<String>>()

    var lookupError: ApiError? = null
    var updateError: ApiError? = null

    /** A lookup of this uid waits for its gate after it is recorded. */
    val lookupGates = mutableMapOf<String, CompletableDeferred<Unit>>()

    /** While set, updates wait for it after they are recorded. */
    var updateGate: CompletableDeferred<Unit>? = null

    val authRepository = mockk<AuthRepository> {
        every { observeSession() } returns session
        coEvery { updateSelfContact(any()) } coAnswers { update(firstArg()) }
    }

    val contactRepository = mockk<ContactRepository> {
        coEvery { resolveByUid(any()) } coAnswers { resolve(firstArg()) }
    }

    fun viewModel() = SelfContactViewModel(authRepository, contactRepository)

    /** The pointer changes somewhere else, for example on the contact's own page. */
    fun mark(uid: String?) = session.update { it.copy(selfContactVCardUid = uid) }

    private suspend fun update(uid: String?): Result<Unit> {
        updates += uid
        updateGate?.await()
        updateError?.let { return Result.failure(it) }
        mark(uid)
        return Result.success(Unit)
    }

    private suspend fun resolve(uids: List<String>): Result<Map<String, ContactSummary>> {
        lookups += uids
        uids.forEach { lookupGates[it]?.await() }
        lookupError?.let { return Result.failure(it) }
        return Result.success(contacts.filter { it.uid in uids }.associateBy { it.uid!! })
    }

    companion object {
        /** English developer text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun serverError(): ApiError = ApiError.Server(500, RAW_SERVER_TEXT)

        // The formatted name differs from the display name, which the app builds from the parts.
        val alice = ContactSummary(
            id = 41,
            uid = "uid-alice",
            firstname = "Alice",
            nickname = "Ali",
            lastname = "Smith",
            fn = "Smith, Alice"
        )
        const val ALICE_NAME = "Alice \"Ali\" Smith"

        val bob = ContactSummary(id = 52, uid = "uid-bob", firstname = "Bob", lastname = "Jones")
    }
}
