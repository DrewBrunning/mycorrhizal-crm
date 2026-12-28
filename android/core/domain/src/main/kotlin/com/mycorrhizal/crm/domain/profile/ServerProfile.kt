package com.mycorrhizal.crm.domain.profile

import com.mycorrhizal.crm.model.LeftBehind

/**
 * ADR 0028 Decision 1: the app talks to exactly one *server profile* at a time.
 * A profile is either a [Remote] server (today's only shipping kind, identified
 * by its URL) or a [Local] on-device store (the embedded backend, issue #1262 —
 * modelled now so switching and storage are built around the distinction, but
 * not offered in the UI until that host lands).
 */
sealed interface ServerProfileKind {
    /** A profile backed by a remote Mycorrhizal server at [url]. */
    data class Remote(val url: String) : ServerProfileKind

    /**
     * A profile backed by the on-device embedded server (ADR 0028 Decision 2).
     * It has no user-entered URL: its transport is the app-private Unix socket.
     */
    data object Local : ServerProfileKind
}

/**
 * One configured server the user can switch to. [id] is a stable UUID generated
 * at creation; credentials are keyed by it (see `TokenStorage` and siblings), so
 * the ID must never be reused or change.
 */
data class ServerProfile(
    val id: String,
    val kind: ServerProfileKind,
    val label: String,
    /**
     * ADR 0028 Decision 3: a `Local` profile whose data was moved to a server is
     * a read-only archive — browsable, every write blocked — until the user
     * deletes it. Always false for a Remote profile.
     */
    val archived: Boolean = false,
    /**
     * Issue #3453: the numeric id of the user last signed in on this profile.
     * Non-secret; kept across a session EXPIRY so the unsynced outbox can be
     * tagged with its owner even after a process restart, and dropped on an
     * explicit sign-out.
     */
    val lastUserId: Int? = null,
    /**
     * Issue #4339: what the move of this `Local` profile could not take along and
     * therefore exists only here. Null when it was never moved, or was moved by an
     * app version that did not record it.
     */
    val leftBehind: LeftBehind? = null,
    /**
     * ADR 0052, issue #4318: how many hours this server keeps an idempotency key,
     * as its last successful `/health` said. 0 = never purged; null = it does not
     * advertise it, or was never asked at this address.
     */
    val idempotencyRetentionHours: Int? = null,
    /**
     * ADR 0052, issue #4321: a sign-in stored its token without saying which user it
     * is, so [lastUserId] may still name the previous one. It owns nothing until then.
     */
    val awaitingUser: Boolean = false,
    /** Issue #4327: the user answered "Not the same" since signing in on this profile. */
    val heldQuestionDismissed: Boolean = false
) {
    /** The remote origin, or null for a [ServerProfileKind.Local] profile. */
    val remoteUrl: String? get() = (kind as? ServerProfileKind.Remote)?.url
}

/*
 * The label a profile gets when one is created implicitly — a migrated legacy
 * install, or a login typed straight into the Auth screen. Deliberately derived
 * from the host (readable and recognisable in a list) rather than the raw URL.
 */

/**
 * The label the single [ServerProfileKind.Local] profile is created with. The
 * Servers list localizes its display separately (the label is non-secret
 * metadata); this is only the stored fallback.
 */
const val LOCAL_PROFILE_LABEL = "On this device"

fun defaultProfileLabel(url: String): String {
    val host = url
        .substringAfter("://", url)
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
    return host.ifBlank { url }.ifBlank { "Server" }
}
