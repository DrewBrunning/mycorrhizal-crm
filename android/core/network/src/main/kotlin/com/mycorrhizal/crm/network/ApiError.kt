package com.mycorrhizal.crm.network

import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.UserDirectoryEntry
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Wraps every known backend failure in a single sealed hierarchy (ticket
 * §2.4). Extends [Exception] so failures can travel through `Result.failure`
 * and the repository `Result<T>` API. The UI layer maps [displayMessage] to
 * a user-facing string.
 *
 * Subclasses are plain (non-data) classes: they carry an exception's
 * stack-trace machinery and the base constructor receives the message/cause,
 * which Kotlin's data-class rules don't allow.
 */
sealed class ApiError(message: String, cause: Throwable? = null) : Exception(message, cause) {

    val displayMessage: String
        get() = when (this) {
            is Network -> "Couldn't reach the server"

            is Timeout -> "Request timed out"

            // 507 is the server's deliberate, operator-actionable capacity refusal
            // (issue #1313: an account bundle over the import size cap) — its
            // message names the limit and the remedy, so show it instead of the
            // generic text. Other 5xx bodies stay hidden (may carry internals).
            is Server -> when {
                code == INSUFFICIENT_STORAGE && body.isNotBlank() -> body

                // The backend's ErrExternal: a fixed, user-actionable string about a configured
                // outbound integration ("Could not reach GeoPulse. Is the instance up?"), never
                // internals. Gated on the error code, not the status, so INTERNAL_ERROR /
                // DATABASE_ERROR bodies (also 5xx) stay hidden.
                errorCode == EXTERNAL_SERVICE_ERROR && body.isNotBlank() -> body

                else -> "Server error ($code)"
            }

            is Client -> when (code) {
                401 -> "Session expired — please log in again"
                403 -> "You don't have permission"
                404 -> "Not found"
                409 -> message ?: "Conflict"
                else -> message ?: "Request failed"
            }

            is PreconditionFailed -> "Changed elsewhere — load the latest version"

            is Parse -> "Unexpected server response"

            is ArchivedProfile -> "This profile is a read-only archive — switch to your server to make changes"

            is AccountDeletionRequiresPromotion ->
                "You are the only admin; choose another user to promote to admin before deleting your account"

            is Unknown -> "Something went wrong"
        }

    class Network(cause: IOException) : ApiError("Network error", cause)
    class Timeout(cause: SocketTimeoutException) : ApiError("Timeout", cause)

    /**
     * [reason] and [requestId] come from the error envelope (ADR 0038); both are null when absent.
     * [fieldReasons] and [details] carry the per-field VALIDATION_ERROR payload (issue #2105).
     */
    class Server(
        val code: Int,
        val body: String,
        val errorCode: String? = null,
        val reason: ErrorReason? = null,
        val requestId: String? = null,
        val fieldReasons: Map<String, ErrorReason>? = null,
        val details: Map<String, Any?>? = null
    ) : ApiError(body)
    class Client(
        val code: Int,
        val body: String,
        val reason: ErrorReason? = null,
        val requestId: String? = null,
        val fieldReasons: Map<String, ErrorReason>? = null,
        val details: Map<String, Any?>? = null,
        val errorCode: String? = null
    ) : ApiError(body)

    /**
     * 412 `PRECONDITION_FAILED` (ADR 0008): the `If-Match` revision was stale — the record was
     * changed elsewhere since this client read it. Nothing was written; per ADR 0009 the client
     * never auto-merges, it offers to reload the server's version.
     */
    class PreconditionFailed(
        val body: String,
        val reason: ErrorReason? = null,
        val requestId: String? = null
    ) : ApiError(body)

    class Parse(body: String) : ApiError(body)

    /** A write was refused because the active profile is a read-only archive (ADR 0028 Decision 3). */
    class ArchivedProfile(cause: ArchivedProfileWriteException) :
        ApiError(
            "Archived profile is read-only",
            cause
        )

    /**
     * DELETE /account's 409 (ADR 0020, issue #3898): the caller is the only admin and other users
     * exist, so one of [candidates] must be promoted before the retry.
     */
    class AccountDeletionRequiresPromotion(val candidates: List<UserDirectoryEntry>) :
        ApiError("Choose another user to promote to admin before deleting your account")

    class Unknown(cause: Throwable) : ApiError("Unknown error", cause)
}

/**
 * Issue #2629: whether a failed read may be answered from the offline mirror. Only
 * connectivity-class failures qualify (a 404 means the record is gone server-side, a 401/403 is
 * an auth problem; neither should be papered over with stale rows). The one rule every
 * repository with a saved copy shares.
 */
fun ApiError.canServeSavedData(): Boolean = this is ApiError.Network ||
    this is ApiError.Timeout ||
    this is ApiError.Unknown ||
    this is ApiError.Server

/**
 * Maps any thrown exception to an [ApiError]. Callers that already produced
 * an [ApiError] pass through unchanged.
 */
fun Throwable.toApiError(): ApiError = when (this) {
    is ApiError -> this

    is ArchivedProfileWriteException -> ApiError.ArchivedProfile(this)

    is UnknownHostException, is ConnectException -> ApiError.Network(this)

    is SocketTimeoutException -> ApiError.Timeout(this)

    // A TLS failure means the server answered; "can't reach" would misdirect the user.
    is SSLException -> ApiError.Unknown(this)

    // Every other IO failure (no route, aborted connection, call timeout, truncated stream) is the
    // server being unreachable, not an unexplained error (issue #2629).
    is IOException -> ApiError.Network(this)

    is com.squareup.moshi.JsonDataException -> ApiError.Parse(this.message ?: "Parse error")

    else -> ApiError.Unknown(this)
}

/** [toApiError] for a [Result.exceptionOrNull] that may be absent. */
fun Throwable?.toApiErrorOrUnknown(): ApiError =
    (this ?: IllegalStateException("Unknown error")).toApiError()

/** Folds a [Result] onto success/error callbacks, converting failures to [ApiError]. */
fun <T> Result<T>.foldApiError(onSuccess: (T) -> Unit, onError: (ApiError) -> Unit) {
    fold(
        onSuccess = onSuccess,
        onFailure = { e -> onError(e.toApiError()) }
    )
}

/**
 * Body of the client-built 401 for a two-factor step with no pending login. It stays an
 * [ApiError.Client] 401 so callers treating a 401 as "challenge expired" keep working;
 * the UI recognises the body to word it specifically.
 */
const val NO_PENDING_TWO_FACTOR_BODY = "No pending two-factor login found. Please sign in again."

private const val INSUFFICIENT_STORAGE = 507

/** Mirrors backend `errors.ErrCodeExternal` — keep in sync by hand. */
private const val EXTERNAL_SERVICE_ERROR = "EXTERNAL_SERVICE_ERROR"
