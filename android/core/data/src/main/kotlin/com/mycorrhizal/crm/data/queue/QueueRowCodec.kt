package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.domain.repository.OUTBOX_MAX_ATTEMPTS
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentKind
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiError
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.time.Instant
import javax.inject.Inject

/** How `pending_writes` stores a row's contacts and refusal, and how a row is shown. */
class QueueRowCodec @Inject constructor(moshi: Moshi) {
    private val noteAdapter = moshi.adapter(NoteInput::class.java)
    private val activityAdapter = moshi.adapter(ActivityInput::class.java)
    private val failureAdapter = moshi.adapter(StoredFailure::class.java)
    private val contactsAdapter = moshi.adapter<List<StoredContact>>(
        Types.newParameterizedType(List::class.java, StoredContact::class.java)
    )

    /** The exact bytes the item is sent with, serialized once. */
    fun body(input: NoteInput): String = noteAdapter.toJson(input)

    fun body(input: ActivityInput): String = activityAdapter.toJson(input)

    fun contacts(contacts: List<UnsentContact>): String =
        contactsAdapter.toJson(contacts.map { StoredContact(it.id, it.name) })

    fun contacts(json: String): List<UnsentContact> =
        runCatching { contactsAdapter.fromJson(json) }.getOrNull().orEmpty()
            .map { UnsentContact(it.id, it.name) }

    /** Whether [item] shows everything the row holds. */
    fun isReadable(row: PendingWrite): Boolean =
        item(row) != null && isContactList(row.contacts)

    fun isContactList(json: String): Boolean =
        runCatching { contactsAdapter.fromJson(json) }.getOrNull() != null

    /** A refusal as codes, never as the server's text (ADR 0038). */
    fun failure(error: ApiError): String {
        val stored = when (error) {
            is ApiError.Client -> StoredFailure(
                status = error.code,
                errorCode = error.errorCode,
                reason = error.reason?.code,
                params = error.reason?.params,
                fieldReasons = error.fieldReasons?.mapValues { (_, reason) ->
                    StoredReason(reason.code, reason.params)
                }
            )

            is ApiError.PreconditionFailed -> StoredFailure(
                status = HTTP_PRECONDITION_FAILED,
                reason = error.reason?.code,
                params = error.reason?.params
            )

            else -> StoredFailure()
        }
        return failureAdapter.toJson(stored)
    }

    fun failure(json: String?): ApiError? {
        val stored = json?.let { runCatching { failureAdapter.fromJson(it) }.getOrNull() }
            ?: return null
        val reason = stored.reason?.let { ErrorReason(it, stored.params.orEmpty()) }
        val status = stored.status ?: return ApiError.Unknown(
            IllegalStateException("A stored refusal without a status")
        )
        if (status == HTTP_PRECONDITION_FAILED) {
            return ApiError.PreconditionFailed(REFUSED, reason)
        }
        return ApiError.Client(
            status,
            REFUSED,
            reason = reason,
            fieldReasons = stored.fieldReasons?.mapValues { (_, field) ->
                ErrorReason(field.reason, field.params.orEmpty())
            },
            errorCode = stored.errorCode
        )
    }

    /** The row as shown, or null when this build cannot read it. */
    fun item(row: PendingWrite): UnsentItem? {
        val kind = when (row.kind) {
            QueueKind.NOTE -> UnsentKind.NOTE
            QueueKind.ACTIVITY -> UnsentKind.ACTIVITY
            else -> return null
        }
        val state = when (row.state) {
            PendingWriteState.PENDING, PendingWriteState.SENDING -> UnsentState.PENDING
            PendingWriteState.FAILED -> UnsentState.FAILED
            PendingWriteState.NEEDS_REVIEW -> UnsentState.NEEDS_REVIEW
            else -> return null
        }
        val input = runCatching {
            if (kind == UnsentKind.NOTE) {
                noteAdapter.fromJson(row.body)
            } else {
                activityAdapter.fromJson(row.body)
            }
        }.getOrNull() ?: return null
        val failure = failure(row.failure)
        return UnsentItem(
            localId = row.localId,
            kind = kind,
            contacts = contacts(row.contacts),
            note = input as? NoteInput,
            activity = input as? ActivityInput,
            entryDate = row.entryDate,
            createdAt = Instant.ofEpochMilli(row.createdAt),
            state = state,
            neverSent = row.firstSentAt == null,
            serverKeepsFailing = row.serverErrors >= OUTBOX_MAX_ATTEMPTS,
            failure = failure,
            canRetryFailure = state == UnsentState.FAILED &&
                (failure as? ApiError.Client)?.errorCode != KEY_REUSED
        )
    }

    private companion object {
        const val HTTP_PRECONDITION_FAILED = 412
        const val KEY_REUSED = "IDEMPOTENCY_KEY_REUSED"

        // Blank, so the UI words the refusal itself, in its own language.
        const val REFUSED = ""
    }
}

@JsonClass(generateAdapter = true)
internal data class StoredContact(val id: Int, val name: String? = null)

@JsonClass(generateAdapter = true)
internal data class StoredReason(val reason: String, val params: Map<String, Any?>? = null)

@JsonClass(generateAdapter = true)
internal data class StoredFailure(
    val status: Int? = null,
    val errorCode: String? = null,
    val reason: String? = null,
    val params: Map<String, Any?>? = null,
    val fieldReasons: Map<String, StoredReason>? = null
)
