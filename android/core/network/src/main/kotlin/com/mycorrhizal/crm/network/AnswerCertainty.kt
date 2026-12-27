package com.mycorrhizal.crm.network

import java.net.ConnectException
import java.net.UnknownHostException

/** The host was not found or refused the connection, so nothing was sent. */
fun ApiError.neverSent(): Boolean =
    this is ApiError.Network && (cause is UnknownHostException || cause is ConnectException)

/**
 * Whether the server may have acted on a write that failed like this. A refusal, or no
 * connection at all, proves that it changed nothing; anything else does not.
 * Exhaustive on purpose: a new error type does not compile until someone decides.
 */
fun ApiError.mayHaveBeenApplied(): Boolean = when (this) {
    is ApiError.Client,
    is ApiError.ArchivedProfile,
    is ApiError.PreconditionFailed,
    is ApiError.AccountDeletionRequiresPromotion -> false

    is ApiError.Network,
    is ApiError.Unknown -> !neverSent()

    is ApiError.Timeout,
    is ApiError.Server,
    is ApiError.Parse -> true
}
