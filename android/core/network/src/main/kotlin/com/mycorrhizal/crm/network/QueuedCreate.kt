package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.network.Activity
import com.mycorrhizal.crm.model.network.BackendError
import com.mycorrhizal.crm.model.network.CreateActivityResponse
import com.mycorrhizal.crm.model.network.CreateNoteResponse
import com.mycorrhizal.crm.model.network.Note
import com.squareup.moshi.Moshi
import okhttp3.Call
import okhttp3.EventListener

/** What a queued create makes. It decides which key of a 2xx body holds the saved record. */
enum class QueuedCreateKind { NOTE, ACTIVITY }

/**
 * What is known about one attempt to send a queued create (ADR 0052). The queue's safety depends
 * on telling "certainly never reached the server" from "maybe saved".
 */
sealed interface QueuedCreateOutcome {
    data class SavedNote(val note: Note) : QueuedCreateOutcome
    data class SavedActivity(val activity: Activity) : QueuedCreateOutcome

    /** No request left the device, so nothing was saved. */
    data object NotTransmitted : QueuedCreateOutcome

    /** The request left the device and nothing says what became of it. */
    data class Uncertain(val serverError: Boolean) : QueuedCreateOutcome

    /** The server is still running an earlier attempt with this key. */
    data object InProgress : QueuedCreateOutcome

    /** 429. */
    data object RetryLater : QueuedCreateOutcome

    /** 401. */
    data object Unauthorized : QueuedCreateOutcome

    /** An earlier attempt with this key finished and the server no longer holds its answer. */
    data object ResultUnavailable : QueuedCreateOutcome

    /** The server rejected the request and saved nothing. */
    data class Refused(val error: ApiError, val keyReused: Boolean) : QueuedCreateOutcome
}

/**
 * Records whether any attempt of one call started to write its request. The final exception cannot
 * tell: OkHttp can write the request, lose the connection, try another route and end with a
 * refused connection.
 */
internal class TransmissionListener : EventListener() {
    @Volatile
    var transmitted = false
        private set

    override fun requestHeadersStart(call: Call) {
        transmitted = true
    }
}

/**
 * What an HTTP answer to a queued create says. Only the API's own error envelope counts as the
 * server speaking: a proxy or a sign-in page can answer with any status. [parseError] builds the
 * error of a refusal.
 */
internal fun Moshi.queuedCreateOutcome(
    kind: QueuedCreateKind,
    status: Int,
    body: String,
    parseError: (Int, String) -> ApiError
): QueuedCreateOutcome {
    val uncertain = QueuedCreateOutcome.Uncertain(serverError = false)
    return when (status) {
        in 200..299 -> savedRecord(kind, body) ?: uncertain

        in 500..599 -> QueuedCreateOutcome.Uncertain(serverError = true)

        in 400..499 -> {
            val errorCode = runCatching {
                adapter(BackendError::class.java).fromJson(body)?.error?.code
            }.getOrNull()
            if (errorCode.isNullOrBlank()) {
                uncertain
            } else {
                refusalOutcome(status, errorCode) { parseError(status, body) }
            }
        }

        else -> uncertain
    }
}

private fun refusalOutcome(
    status: Int,
    errorCode: String,
    error: () -> ApiError
): QueuedCreateOutcome = when {
    status == HTTP_CONFLICT && errorCode == "IDEMPOTENCY_IN_PROGRESS" ->
        QueuedCreateOutcome.InProgress

    status == HTTP_CONFLICT && errorCode == "IDEMPOTENCY_RESULT_UNAVAILABLE" ->
        QueuedCreateOutcome.ResultUnavailable

    status == HTTP_UNAUTHORIZED -> QueuedCreateOutcome.Unauthorized

    status == HTTP_TOO_MANY_REQUESTS -> QueuedCreateOutcome.RetryLater

    else -> QueuedCreateOutcome.Refused(
        error(),
        keyReused = status == HTTP_UNPROCESSABLE && errorCode == "IDEMPOTENCY_KEY_REUSED"
    )
}

/** The saved record of a 2xx body, or null when the body is not the server's answer to a create. */
private fun Moshi.savedRecord(kind: QueuedCreateKind, body: String): QueuedCreateOutcome? =
    runCatching {
        when (kind) {
            QueuedCreateKind.NOTE -> adapter(CreateNoteResponse::class.java).fromJson(body)
                ?.note?.takeIf { it.id > 0 }?.let(QueuedCreateOutcome::SavedNote)

            QueuedCreateKind.ACTIVITY ->
                adapter(CreateActivityResponse::class.java).fromJson(body)
                    ?.activity?.takeIf { it.id > 0 }?.let(QueuedCreateOutcome::SavedActivity)
        }
    }.getOrNull()

private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_CONFLICT = 409
private const val HTTP_UNPROCESSABLE = 422
private const val HTTP_TOO_MANY_REQUESTS = 429
