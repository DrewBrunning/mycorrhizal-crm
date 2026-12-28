package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.NoteInput
import java.time.Instant
import kotlinx.coroutines.flow.Flow

enum class LostKind { NOTE, ACTIVITY, CALL, MESSAGE, OTHER }

enum class LossReason { DISCARDED, EVICTED, UNREADABLE }

/** What a lost entry still holds. */
sealed interface LostContent {
    data class Note(val input: NoteInput) : LostContent

    data class Activity(val input: ActivityInput) : LostContent

    /**
     * A detected call or text. [saveAs] is what "Save again" prefills: the activity the outbox
     * would have created, without its `external_ref`.
     */
    data class Interaction(
        val phoneNumber: String?,
        val missed: Boolean,
        val saveAs: ActivityInput
    ) : LostContent

    /** The stored text as it is: this build cannot read it. */
    data class Raw(val text: String) : LostContent
}

/**
 * ADR 0052: something captured on this phone that left a queue without the server being known to
 * have it. `toString()` includes the content: never log one.
 */
data class LostItem(
    val id: String,
    val kind: LostKind,
    val reason: LossReason,
    val contacts: List<UnsentContact>,
    val content: LostContent,
    val lostAt: Instant,
    val mayHaveBeenSent: Boolean,
    val seen: Boolean
)

/** The signed-in user's losses, newest first, and how many old calls and texts were dropped. */
data class Losses(val entries: List<LostItem> = emptyList(), val dropped: Int = 0)

/** What the Data destination shows about the phone's queue. */
data class UnsentSummary(
    val unsent: Int = 0,
    val losses: Int = 0,
    val unseenLosses: Int = 0,
    val dropped: Int = 0,
    val available: Boolean = true
) {
    val hasSomethingToList: Boolean get() = unsent > 0 || losses > 0 || dropped > 0

    /** The number on the Data destination. */
    val badge: Int get() = unsent + unseenLosses
}

/** The Possible losses list (ADR 0052). Every call is scoped to the signed-in user. */
interface RecoveryRepository {
    /** Null when there is no queue to speak of: a Local profile, or nobody signed in. */
    fun observeSummary(): Flow<UnsentSummary?>

    fun observeLosses(): Flow<Losses>

    suspend fun get(id: String): LostItem?

    suspend fun markSeen()

    suspend fun remove(id: String)

    /** Removes every entry and forgets the dropped count. */
    suspend fun removeAll()

    /** Tries to open the unsent items again. */
    suspend fun retryOpen()

    /** Permanently deletes unsent items that cannot be opened. Readable ones are left alone. */
    suspend fun deleteUnreadable()
}
