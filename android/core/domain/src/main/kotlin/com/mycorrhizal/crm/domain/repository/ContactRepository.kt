package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.ApplyContactAddressSuggestionInput
import com.mycorrhizal.crm.model.network.ContactAddressSuggestion
import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactMarkdownDocument
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ContactTargetClosenessResponse
import com.mycorrhizal.crm.model.network.SyncInfo
import kotlinx.coroutines.flow.Flow

/** A page of contacts with its T17 cursor-pagination state. */
data class ContactsPage(
    val contacts: List<ContactSummary>,
    val nextCursor: String?,
    val limit: Int,
    val sync: SyncInfo?
)

/**
 * Contact data access. Implementations are online-first: they write through
 * to the server and keep a Room mirror for offline reads.
 */
interface ContactRepository {
    /**
     * Fetch a page from the server and refresh the local cache.
     * Returns the fetched page on success; on network failure falls back to
     * whatever is cached locally so the UI degrades gracefully offline.
     * [circle] filters by circle NAME (the backend's `?circle=` matches
     * `circles.name`); [includeArchived] widens the row set to archived
     * contacts when true; [favorites] narrows it to the caller's favorite
     * contacts when true (issue #212, web #173 — composes with the other
     * predicates).
     */
    suspend fun listContacts(
        cursor: String? = null,
        limit: Int = 50,
        search: String? = null,
        circle: String? = null,
        circleLegacy: String? = null,
        includeArchived: Boolean? = null,
        favorites: Boolean? = null,
        hasContactInfo: Boolean? = null,
        sort: String? = null,
        order: String? = null
    ): Result<ContactsPage>

    /**
     * Issue #3258 (web #3255): the quick-filter totals for the list's current
     * search/circle/archive scope. Online-only — callers render no numbers on
     * failure rather than falling back to a stale or local approximation.
     */
    suspend fun getContactCounts(
        search: String? = null,
        circle: String? = null,
        includeArchived: Boolean? = null,
        archived: Boolean? = null
    ): Result<ContactCounts>

    /**
     * T17 change-feed reconciliation (issue #959). Applies every server-side
     * change since the last sync to the Room mirror — including soft-delete
     * **tombstones**, which no browse/list response ever carries. A contact
     * deleted on another client stops being served offline after this runs.
     *
     * On the first sync (no cursor) it bootstraps from one page of the live
     * list: that page's `next_cursor` becomes the feed watermark when the list
     * is larger than a page, otherwise the response is the whole live set and
     * the mirror is reconciled against it (drop cached rows the server no
     * longer has). A `?since=` cursor older than the server's retention window
     * returns 410 and transparently falls back to this bootstrap.
     *
     * Best-effort by design: callers ignore the failure (offline, server down)
     * and keep serving the last-known mirror. Browsing ([listContacts]) is
     * unaffected by sync state.
     */
    suspend fun syncContacts(): Result<Unit>

    /**
     * M26: GET /contacts/circles?legacy=true — the distinct legacy free-text
     * circle strings still in the old flat `contacts.circles` JSON column, for
     * the circle/tag-triage tool.
     */
    suspend fun listLegacyCircles(): Result<List<String>>

    /** Fetch one contact from the server, falling back to the cached copy. */
    suspend fun getContact(id: Int): Result<ContactRecordResponse>

    /**
     * Batch-resolve Contact.VCardUIDs to display summaries via the server's
     * repeatable `?vcard_uid=` lookup (a display-only helper -- e.g. turning
     * a RelationshipEdge's raw source/target UID into a name -- not cached
     * locally). Empty input short-circuits without a network call. A UID
     * with no matching contact is simply absent from the result map.
     * Includes archived contacts (mirrors web's `getContactsByUid`, which
     * sends `include_archived: true`) so a reference to an archived contact
     * still resolves to a name/link instead of silently vanishing.
     */
    suspend fun resolveByUid(uids: List<String>): Result<Map<String, ContactSummary>>

    /** Create a contact on the server; returns the created record (writes online-first). */
    suspend fun createContact(input: ContactRecordInput): Result<ContactRecordResponse>

    /** Update a contact on the server; returns the updated record. */
    suspend fun updateContact(
        id: Int,
        input: ContactRecordInput,
        revision: Int?
    ): Result<ContactRecordResponse>

    // M24: top-level contact actions. Delete/archive/unarchive were repository-level gaps
    // (no client surface at all), not just missing UI; the backend endpoints pre-date the
    // Android client. All three are online-first: on success the local Room mirror is updated
    // so the list/detail degrade consistently offline.

    /**
     * Delete a contact (soft delete per `/CLAUDE.md`'s delete-semantics — the row survives
     * server-side for the audit undo). Removes the local cache row.
     */
    suspend fun deleteContact(id: Int, revision: Int?): Result<Unit>

    /** Archive a contact (backend also retires its reminders); flips the cached `archived` flag. */
    suspend fun archiveContact(id: Int): Result<Unit>

    /** Unarchive a contact; flips the cached `archived` flag back. */
    suspend fun unarchiveContact(id: Int): Result<Unit>

    // Issue #212 (web #173): the CRM-local favorite toggle. Same shape as
    // archive/unarchive — online-first, and on success the local Room mirror
    // is updated so the star stays consistent offline. The flag is never
    // exported or synced (it has no neutral-model home server-side).

    /** Mark a contact as a favorite; flips the cached `isFavorite` flag. */
    suspend fun favoriteContact(id: Int): Result<Unit>

    /** Clear a contact's favorite flag; flips the cached `isFavorite` flag back. */
    suspend fun unfavoriteContact(id: Int): Result<Unit>

    /**
     * Issue #1798 (ADR 0023 amendment): set the contact's target closeness tier
     * through its own route (the contact PUT ignores the field). Returns the
     * server response, which may carry a cadence-policy offer. The detail screen
     * reloads the record afterwards; there is no cache write here.
     */
    suspend fun setTargetCloseness(id: Int, tier: String): Result<ContactTargetClosenessResponse>

    /** Clear the contact's target closeness (idempotent). See [setTargetCloseness]. */
    suspend fun clearTargetCloseness(id: Int): Result<ContactTargetClosenessResponse>

    /**
     * Export a single contact as vCard 4.0 (or 3.0 when [version] == 3) — the raw file bytes
     * from `GET /export/vcf?vcard_uid=…`. Matches web's single-contact export (default field
     * selection: all sections, private/secret sensitivity excluded). Not cached.
     */
    suspend fun exportContactVcf(vcardUid: String, version: Int? = null): Result<ByteArray>

    /**
     * Issue #3358: one contact as a Markdown document (`GET /contacts/{id}/export.md`). Private
     * and secret rows are excluded unless [includeSensitive] is set, like the vCard exports.
     */
    suspend fun exportContactMarkdown(
        id: Int,
        includeSensitive: Boolean
    ): Result<ContactMarkdownDocument>

    /**
     * Upload a profile photo — a multipart `POST /contacts/{id}/profile_picture`
     * with form field `photo`, mirroring web's `uploadProfilePicture`. [bytes]
     * must be ≤ 10MB (the backend rejects larger with a 400); [mimeType] is
     * informational only (the server re-sniffs the format). The caller is
     * expected to refetch the contact afterwards so the new
     * `photoThumbnail`/`card.photoUri` shows immediately.
     */
    suspend fun uploadPhoto(id: Int, bytes: ByteArray, mimeType: String): Result<Unit>

    /** Cached contact list summaries as a reactive stream (list + offline). */
    fun observeContacts(): Flow<List<ContactSummary>>

    /**
     * Local phone-match for call/SMS tracking and the quick-capture overlay
     * (issue #963). Normalizes [phone] to the shared phone-key semantics
     * (digit-only, last 10; empty below 7 digits, which never matches) and
     * matches it against every number the cached contact stores — not just the
     * primary — so a number recorded internationally still finds a
     * locally-stored contact and vice versa. Returns null when the number maps
     * to no cached contact.
     */
    suspend fun findByPhone(phone: String): ContactSummary?

    /** Local email match (case-insensitive) for T57 dedup. */
    suspend fun findByEmail(email: String): ContactSummary?

    /** Records the device Contacts LOOKUP_KEY for a contact after T57 import. */
    suspend fun setDeviceLookupKey(id: Int, lookupKey: String)

    /** Reads a contact's cached device LOOKUP_KEY, if any (§7.5.4). */
    suspend fun getDeviceLookupKey(id: Int): String?

    /**
     * Local full-text search over the Room cache (Phase 2 item 13). Returns
     * cached rows matching [query] via the FTS mirror; empty query returns
     * the whole cached list. Used as the offline fallback when the server is
     * unreachable.
     */
    suspend fun searchLocal(query: String): List<ContactSummary>

    /** Cached contact detail as a reactive stream. */
    fun observeContact(id: Int): Flow<ContactRecordResponse?>

    /**
     * Issue #1122: ids of cached, non-deleted contacts that have a primary
     * phone but have never had a full detail fetch — so their offline
     * multi-number phone index only knows the primary number, and a call/SMS
     * from any other number they store can never match locally until one of
     * [getContact]/[createContact]/[updateContact] hydrates it. Ordered
     * stably so a bounded caller (see ContactPhoneIndexBackfillWorker) makes
     * steady progress rather than re-picking the same rows every run.
     */
    suspend fun getContactIdsMissingPhoneIndex(limit: Int): List<Int>

    /**
     * 167: scan for contact-address suggestions — the addresses a contact
     * probably shares because of a confirmed parent/child, spouse, or roommate
     * edge, or household membership. Read-only and idempotent; nothing is
     * written until [applyContactAddressSuggestion].
     */
    suspend fun suggestContactAddresses(): Result<List<ContactAddressSuggestion>>

    /**
     * 167: apply one address suggestion. The server re-derives the address
     * from the current graph (the relationship or household must still hold),
     * so the client only names the suggestion by identity.
     */
    suspend fun applyContactAddressSuggestion(
        input: ApplyContactAddressSuggestionInput
    ): Result<Unit>
}
