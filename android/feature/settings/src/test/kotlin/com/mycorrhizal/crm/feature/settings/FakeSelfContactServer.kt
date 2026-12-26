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
 * successful `updateSelfContact` also moves the pointer in the session, `refreshProfile` brings the
 * server's answer into the session, and `resolveByUid` leaves out a contact it does not find.
 *
 * Every other repository call fails the test. Servers before the fix for #3987 (up to v1.9.2)
 * answer GET /users/me for an account without a self contact by creating a new one
 * (`EnsureSelfContact` in backend/services/user_service.go), so the reads are counted.
 *
 * With [profileRead] false the session is a restored one whose profile has not been read yet.
 */
internal class FakeSelfContactServer(
    selfUid: String?,
    vararg contacts: ContactSummary,
    profileRead: Boolean = true
) {

    var contacts: List<ContactSummary> = contacts.toList()

    /** The pointer the server holds, which the session may not have caught up with. */
    var serverUid: String? = selfUid

    val session = MutableStateFlow(
        if (profileRead) {
            SessionState(username = USERNAME, selfContactVCardUid = selfUid)
        } else {
            SessionState()
        }
    )

    /** How often the profile was read. */
    var profileReads = 0

    var profileError: ApiError? = null

    /** The server applies an update but the answer never arrives. */
    var loseUpdateResponse = false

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
        coEvery { refreshProfile() } coAnswers { readProfile() }
    }

    val contactRepository = mockk<ContactRepository> {
        coEvery { resolveByUid(any()) } coAnswers { resolve(firstArg()) }
    }

    fun viewModel() = SelfContactViewModel(authRepository, contactRepository)

    /** The pointer changes somewhere else, for example on the contact's own page. */
    fun mark(uid: String?) {
        serverUid = uid
        session.update { it.copy(selfContactVCardUid = uid) }
    }

    /** The restored session's profile is read, for example by the app's own retry. */
    fun profileArrives() = session.update {
        it.copy(username = USERNAME, selfContactVCardUid = serverUid)
    }

    private fun readProfile(): Result<Boolean> {
        profileReads++
        profileError?.let { return Result.failure(it) }
        profileArrives()
        return Result.success(true)
    }

    private suspend fun update(uid: String?): Result<Unit> {
        updates += uid
        updateGate?.await()
        updateError?.let { return Result.failure(it) }
        if (loseUpdateResponse) {
            serverUid = uid
            return Result.failure(noConnection())
        }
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

        private const val USERNAME = "me"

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
