package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CachedContact
import com.mycorrhizal.crm.data.local.CachedContactDao
import com.mycorrhizal.crm.data.local.PhoneKey
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ContactsPage
import com.mycorrhizal.crm.model.network.ApplyContactAddressSuggestionInput
import com.mycorrhizal.crm.model.network.ContactAddressSuggestion
import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactMarkdownDocument
import com.mycorrhizal.crm.model.network.ContactRecordInput
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.ContactTargetClosenessResponse
import com.mycorrhizal.crm.model.network.ContactsPage as NetworkContactsPage
import com.mycorrhizal.crm.model.network.withoutProjectedEntries
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.canServeSavedData
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Online-first contact access. Fetches pages from the server and mirrors them
 * into Room; on network failure, falls back to the cached rows so the list
 * and detail screens degrade gracefully offline.
 */
class ContactRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedContactDao,
    private val guard: CacheSessionGuard
) : ContactRepository {

    /**
     * Serializes [syncContacts] so two triggers landing together can't both
     * advance (or bootstrap) the feed watermark and skip a range.
     */
    private val syncMutex = Mutex()

    /**
     * The T17 `?since=` watermark. Process-lifetime only — the mirror is a
     * rebuildable cache, so a cold start bootstraps a fresh one from a single
     * page (see [bootstrapSync]) rather than persisting sync state on disk.
     */
    private var feedCursor: String? = null

    /**
     * Issue #2065: the [CacheSessionGuard] epoch [feedCursor] belongs to. A
     * logout or profile switch advances the epoch, so the next account never
     * incremental-syncs from the previous account's watermark.
     */
    private var feedCursorEpoch: Long = guard.epoch()

    override suspend fun listContacts(
        cursor: String?,
        limit: Int,
        search: String?,
        circle: String?,
        circleLegacy: String?,
        includeArchived: Boolean?,
        favorites: Boolean?,
        hasContactInfo: Boolean?,
        sort: String?,
        order: String?
    ): Result<ContactsPage> {
        val epoch = guard.epoch()
        val result = apiClient.listContacts(
            cursor = cursor,
            limit = limit,
            search = search,
            includeArchived = includeArchived,
            circle = circle,
            circleLegacy = circleLegacy,
            favorites = favorites,
            hasContactInfo = hasContactInfo,
            sort = sort,
            order = order
        )
        val page = result.getOrElse { error ->
            // Network failure: serve whatever is cached for this search term.
            return Result.failure(error.toApiError())
        }
        guard.writeIfCurrent(epoch) {
            val rows = page.contacts.map { it.toCached() }.toMutableList()
            // A list row only carries the summary projection; preserve any cached
            // full detail (card/crm) so a list refresh doesn't wipe offline detail.
            mergePreservingDetail(rows)
            dao.upsertAll(rows)
        }
        return Result.success(
            ContactsPage(
                contacts = page.contacts,
                nextCursor = page.nextCursor,
                limit = page.limit,
                sync = page.sync
            )
        )
    }

    override suspend fun getContactCounts(
        search: String?,
        circle: String?,
        includeArchived: Boolean?,
        archived: Boolean?
    ): Result<ContactCounts> = apiClient.getContactCounts(
        search = search,
        circle = circle,
        includeArchived = includeArchived,
        archived = archived
    )

    override suspend fun listLegacyCircles(): Result<List<String>> = apiClient.listLegacyCircles()

    /**
     * T17 change-feed sync (issue #959). The old implementation read
     * `sync.incremental` — the static list of *collection names* the backend
     * embeds on every list response — and tried to parse each name as a contact
     * id, so the id list was always empty and no server-side delete ever
     * propagated to the mirror. The real tombstone mechanism is the `?since=`
     * change feed, which returns soft-deleted rows marked `deleted:true`; this
     * drains that feed and applies both the live rows (upsert) and the
     * tombstones (delete).
     */
    override suspend fun syncContacts(): Result<Unit> = syncMutex.withLock {
        val epoch = guard.epoch()
        if (feedCursorEpoch != epoch) {
            feedCursor = null
            feedCursorEpoch = epoch
        }
        val cursor = feedCursor
        if (cursor == null) bootstrapSync(epoch) else incrementalSync(cursor, epoch)
    }

    /** Drains the `?since=` feed from [cursor] to the head, applying each page. */
    private suspend fun incrementalSync(cursor: String, epoch: Long): Result<Unit> {
        var from = cursor
        while (true) {
            val page = apiClient.listContacts(since = from, limit = FEED_PAGE_SIZE)
                .getOrElse { error ->
                    if (error is ApiError.Client && error.code == 410) {
                        // The cursor predates the server's retention window, so
                        // the tombstones we would have replayed were purged and
                        // the feed can no longer converge (the backend says
                        // "full resync required"). Drop it and rebootstrap.
                        feedCursor = null
                        return bootstrapSync(epoch)
                    }
                    return Result.failure(error.toApiError())
                }
            applyChanges(page, epoch)
            val next = page.nextCursor?.takeIf { it.isNotEmpty() } ?: break
            feedCursor = next
            feedCursorEpoch = epoch
            from = next
        }
        return Result.success(Unit)
    }

    /**
     * Establishes the initial watermark and the complete live set. Fetches the
     * newest page of the whole live set (archived included, so a reconcile never
     * mistakes an archived cached row for a deleted one). When the server has
     * more, the trailing cursor is a valid feed watermark and the rest of the
     * set arrives through `?since=`; this drains it in the same run, collecting
     * every live id, and only then reconciles the mirror against the full set
     * (issue #3454). The watermark is recorded only once that succeeds: a run
     * that fails part-way leaves no cursor, so the next run bootstraps again
     * instead of resuming with ghosts (a contact deleted server-side while the
     * app was closed) still cached and no later chance to remove them.
     */
    private suspend fun bootstrapSync(epoch: Long): Result<Unit> {
        val first = apiClient.listContacts(limit = FEED_PAGE_SIZE, includeArchived = true)
            .getOrElse { error -> return Result.failure(error.toApiError()) }
        cachePage(first, epoch)
        val presentIds = first.contacts.filterNot { it.deleted }.mapTo(mutableSetOf()) { it.id }
        var watermark: String? = null
        var next = first.nextCursor?.takeIf { it.isNotEmpty() }
        while (next != null) {
            watermark = next
            val page = apiClient.listContacts(since = next, limit = FEED_PAGE_SIZE)
                .getOrElse { error -> return Result.failure(error.toApiError()) }
            applyChanges(page, epoch)
            for (contact in page.contacts) {
                if (contact.deleted) presentIds.remove(contact.id) else presentIds.add(contact.id)
            }
            next = page.nextCursor?.takeIf { it.isNotEmpty() }
        }
        reconcileAgainstSnapshot(presentIds, epoch)
        if (watermark != null) {
            feedCursor = watermark
            feedCursorEpoch = epoch
        }
        return Result.success(Unit)
    }

    /** Upserts a feed page's live rows and deletes its tombstones. */
    private suspend fun applyChanges(page: NetworkContactsPage, epoch: Long) {
        cachePage(page, epoch)
        val tombstones = page.contacts.filter { it.deleted }.map { it.id }
        if (tombstones.isNotEmpty()) guard.writeIfCurrent(epoch) { dao.deleteByIds(tombstones) }
    }

    /** Upserts live rows, preserving any cached full detail (summary-only rows). */
    private suspend fun cachePage(page: NetworkContactsPage, epoch: Long) {
        val live = page.contacts.filterNot { it.deleted }
        if (live.isEmpty()) return
        guard.writeIfCurrent(epoch) {
            val rows = live.map { it.toCached() }.toMutableList()
            mergePreservingDetail(rows)
            dao.upsertAll(rows)
        }
    }

    /** Drops cached rows (live or tombstoned) absent from a complete live snapshot. */
    private suspend fun reconcileAgainstSnapshot(presentIds: Set<Int>, epoch: Long) {
        guard.writeIfCurrent(epoch) {
            val cachedIds = dao.getAll().map { it.id } + dao.getDeleted().map { it.id }
            val stale = cachedIds.filterNot { it in presentIds }
            if (stale.isNotEmpty()) dao.deleteByIds(stale)
        }
    }

    private companion object {
        /** The backend caps `limit` at 100; one page minimizes requests. */
        const val FEED_PAGE_SIZE = 100
    }

    override suspend fun resolveByUid(uids: List<String>): Result<Map<String, ContactSummary>> {
        val distinctUids = uids.distinct()
        if (distinctUids.isEmpty()) return Result.success(emptyMap())
        // includeArchived: true matches web's getContactsByUid — a reference (an audit
        // event, a relationship edge) can point at an archived contact, and it must still
        // resolve to a name/link rather than silently vanishing (GetContacts excludes
        // archived by default, as does the ?vcard_uid= batch path).
        val result = apiClient.listContacts(vcardUids = distinctUids, includeArchived = true)
        return result.fold(
            onSuccess = { page ->
                Result.success(page.contacts.mapNotNull { c -> c.uid?.let { it to c } }.toMap())
            },
            onFailure = { error -> Result.failure(error.toApiError()) }
        )
    }

    override suspend fun getContact(id: Int): Result<ContactRecordResponse> {
        val epoch = guard.epoch()
        val result = apiClient.getContact(id)
        return result.fold(
            onSuccess = { record ->
                guard.writeIfCurrent(epoch) { dao.upsert(record.toCached()) }
                Result.success(record)
            },
            onFailure = { error ->
                // Only fall back to the cache for connectivity-class failures.
                // A 404 means the contact is gone server-side; serving stale
                // cached data for a deleted contact would be misleading.
                if (!error.toApiErrorOrUnknown().canServeSavedData()) {
                    return@fold Result.failure(error)
                }
                // Issue #4175: null after a session switch, so another profile's row
                // is never served.
                val cached = guard.writeIfCurrent(epoch) { dao.getById(id) }
                val fromCache = cached?.let { it.toRecord() }
                if (fromCache != null) {
                    // #2629: tell the screen this is saved data, not a fresh read.
                    Result.success(fromCache.copy(servedFromCache = true))
                } else {
                    Result.failure(error)
                }
            }
        )
    }

    override suspend fun createContact(input: ContactRecordInput): Result<ContactRecordResponse> {
        val epoch = guard.epoch()
        val result = apiClient.createContact(input)
        return result.fold(
            onSuccess = { record ->
                guard.writeIfCurrent(epoch) { dao.upsert(record.toCached()) }
                Result.success(record)
            },
            onFailure = { error -> Result.failure(error) }
        )
    }

    override suspend fun updateContact(
        id: Int,
        input: ContactRecordInput,
        revision: Int?
    ): Result<ContactRecordResponse> {
        val epoch = guard.epoch()
        val result = apiClient.updateContact(id, input, revision)
        return result.fold(
            onSuccess = { record ->
                guard.writeIfCurrent(epoch) { dao.upsert(record.toCached()) }
                Result.success(record)
            },
            onFailure = { error -> Result.failure(error) }
        )
    }

    override suspend fun deleteContact(id: Int, revision: Int?): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteContact(id, revision)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.deleteById(id) }
        return result
    }

    override suspend fun archiveContact(id: Int): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.archiveContact(id)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.setArchived(id, true) }
        return result
    }

    override suspend fun unarchiveContact(id: Int): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.unarchiveContact(id)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.setArchived(id, false) }
        return result
    }

    // Issue #212 (web #173): favorite/unfavorite — online-first like
    // archive/unarchive; on success the cached flag flips so the star stays
    // consistent offline.

    override suspend fun favoriteContact(id: Int): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.favoriteContact(id)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.setFavorite(id, true) }
        return result
    }

    override suspend fun unfavoriteContact(id: Int): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.unfavoriteContact(id)
        if (result.isSuccess) guard.writeIfCurrent(epoch) { dao.setFavorite(id, false) }
        return result
    }

    // Issue #1798: target closeness goes through its own routes; no cache
    // write — the detail screen reloads the record after a successful write.

    override suspend fun setTargetCloseness(
        id: Int,
        tier: String
    ): Result<ContactTargetClosenessResponse> = apiClient.setTargetCloseness(id, tier)

    override suspend fun clearTargetCloseness(id: Int): Result<ContactTargetClosenessResponse> =
        apiClient.clearTargetCloseness(id)

    override suspend fun exportContactVcf(vcardUid: String, version: Int?): Result<ByteArray> =
        apiClient.exportContactVcf(vcardUid, version)

    override suspend fun exportContactMarkdown(
        id: Int,
        includeSensitive: Boolean
    ): Result<ContactMarkdownDocument> = apiClient.exportContactMarkdown(id, includeSensitive)

    override suspend fun uploadPhoto(id: Int, bytes: ByteArray, mimeType: String): Result<Unit> =
        apiClient.uploadContactPhoto(id, bytes, mimeType)

    override fun observeContacts(): Flow<List<ContactSummary>> = flow {
        emit(dao.getAll().map { it.toSummary() })
    }

    override suspend fun findByPhone(phone: String): ContactSummary? {
        // Issue #963: match on the shared PhoneKey (whole digits, last-10), not
        // an ad-hoc digit strip, and against *every* number the contact stores
        // (the phonesNormalized token index) rather than only primaryPhone. A
        // <7-digit number keys to "" and can never match (short codes /
        // extensions); see PhoneKey.key.
        val key = PhoneKey.key(phone)
        if (key.isEmpty()) return null
        return dao.findByPhoneKey(key)?.toSummary()
    }

    override suspend fun findByEmail(email: String): ContactSummary? =
        dao.findByEmail(email)?.toSummary()

    override suspend fun setDeviceLookupKey(id: Int, lookupKey: String) {
        dao.setDeviceLookupKey(id, lookupKey)
    }

    override suspend fun getDeviceLookupKey(id: Int): String? = dao.getById(id)?.deviceLookupKey

    override suspend fun searchLocal(query: String): List<ContactSummary> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return dao.getAll().map { it.toSummary() }
        return try {
            // T76: a phone-shaped query (mostly digits) is matched against the normalized
            // digit/key tokens of phonesNormalized rather than the raw-tokenizer path, which
            // splits "(800) 555-1234" into three FTS tokens that "8005551234" never
            // prefix-matches. Mirrors backend ContactFTSMatch's phone-vs-plain choice.
            val phoneQuery = PhoneKey.queryTokens(trimmed)
            if (phoneQuery != null) {
                return dao.searchFtsMatch(phoneMatchExpr(phoneQuery)).map { it.toSummary() }
            }
            // Sanitize the query so a plain search term can never break the FTS
            // MATCH expression (unbalanced parens or a bare NEAR throw
            // "malformed MATCH expression" and crash the offline path).
            val safe = trimmed
                .replace("\"", " ")
                .replace(Regex("""[()*:\-]"""), " ")
                .replace(Regex("""\b(AND|OR|NOT|NEAR)\b""", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
            if (safe.isEmpty()) return dao.getAll().map { it.toSummary() }
            dao.searchFts(safe).map { it.toSummary() }
        } catch (_: Exception) {
            // FTS rejected the expression after all — fall back to the LIKE scan.
            dao.search(trimmed).map { it.toSummary() }
        }
    }

    /**
     * Builds the FTS4 MATCH expression for a phone-shaped query, mirroring backend
     * `phoneFTSMatch`: an OR of prefix-matches on the query's normalized digit string and its
     * [PhoneKey.key] (deduped when they coincide), restricted to the `phonesNormalized` column
     * so a phone-shaped query can't accidentally match an unrelated text column's digits.
     *
     * Deliberately unquoted, unlike the backend's version — quoting a phrase breaks FTS4's
     * `column:term*` filter syntax entirely (`column:"term"*` matches nothing; confirmed
     * empirically, not documented). Safe without it: [PhoneKey.digits]/[PhoneKey.key] are
     * always pure `0`-`9` by construction, so there is no FTS syntax character to escape.
     */
    private fun phoneMatchExpr(query: PhoneKey.Query): String {
        val tokens = mutableListOf("phonesNormalized:${query.digits}*")
        if (query.key.isNotEmpty() && query.key != query.digits) {
            tokens.add("phonesNormalized:${query.key}*")
        }
        return tokens.joinToString(" OR ")
    }

    override fun observeContact(id: Int): Flow<ContactRecordResponse?> = flow {
        emit(dao.getById(id)?.toRecord())
    }

    override suspend fun getContactIdsMissingPhoneIndex(limit: Int): List<Int> =
        dao.getIdsMissingPhoneIndex(limit)

    /**
     * A list page's rows are summaries with null `card`/`crm`. Before
     * upserting, carry over the cached full detail for rows we already hold,
     * so a plain list refresh never destroys offline-usable detail.
     */
    private suspend fun mergePreservingDetail(rows: MutableList<CachedContact>) {
        if (rows.isEmpty()) return
        val cachedById = dao.getByIds(rows.map { it.id })
            .associateBy { it.id }
        for (i in rows.indices) {
            val cached = cachedById[rows[i].id] ?: continue
            val row = rows[i]
            rows[i] = row.copy(
                card = row.card ?: cached.card,
                crm = row.crm ?: cached.crm,
                photoThumbnail = row.photoThumbnail ?: cached.photoThumbnail,
                // A list row only ever knows primaryPhone; preserve a richer multi-phone
                // index from a previously cached full detail fetch (cached.card != null,
                // same signal card/crm above key off) rather than downgrading it on every
                // plain list refresh.
                phonesNormalized = if (cached.card !=
                    null
                ) {
                    cached.phonesNormalized
                } else {
                    row.phonesNormalized
                }
            )
        }
    }

    private fun ContactSummary.toCached(): CachedContact = CachedContact(
        id = id,
        uid = uid,
        firstname = firstname,
        lastname = lastname,
        nickname = nickname,
        fn = fn,
        primaryEmail = primaryEmail,
        primaryPhone = primaryPhone,
        // A list row only ever knows the single primary phone; see phonesNormalized's
        // doc comment and mergePreservingDetail for how a richer index survives past it.
        phonesNormalized = primaryPhone?.let { PhoneKey.flatten(listOf(it)) },
        birthday = birthday,
        org = org,
        photoThumbnail = photoThumbnail,
        circles = circles,
        archived = archived,
        isFavorite = isFavorite,
        deleted = deleted,
        deviceLookupKey = deviceLookupKey
    )

    private fun ContactRecordResponse.toCached(): CachedContact =
        withoutProjectedEntries().toCachedOwn()

    // ADR 0043: only the contact's own values are cached (see [withoutProjectedEntries]).
    private fun ContactRecordResponse.toCachedOwn(): CachedContact = CachedContact(
        id = id,
        uid = vcardUid,
        firstname = card?.name?.components?.firstOrNull { it.kind == "given" }?.value,
        lastname = card?.name?.components?.firstOrNull { it.kind == "surname" }?.value,
        nickname = card?.nicknames?.firstOrNull()?.name,
        fn = card?.name?.full,
        primaryEmail = card?.emails?.firstOrNull()?.address,
        primaryPhone = card?.phones?.firstOrNull()?.number,
        phonesNormalized = PhoneKey.flatten(card?.phones.orEmpty().map { it.number }),
        org = card?.organizations?.firstOrNull()?.name,
        photoThumbnail = photoThumbnail,
        circles = crm?.circles,
        archived = archived,
        isFavorite = isFavorite,
        card = card,
        crm = crm
    )

    override suspend fun suggestContactAddresses(): Result<List<ContactAddressSuggestion>> =
        apiClient.suggestContactAddresses().map { it.suggestions }

    override suspend fun applyContactAddressSuggestion(
        input: ApplyContactAddressSuggestionInput
    ): Result<Unit> = apiClient.applyContactAddressSuggestion(input)

    private fun CachedContact.toSummary(): ContactSummary = ContactSummary(
        id = id,
        uid = uid,
        firstname = firstname,
        lastname = lastname,
        nickname = nickname,
        fn = fn,
        primaryEmail = primaryEmail,
        primaryPhone = primaryPhone,
        birthday = birthday,
        org = org,
        photoThumbnail = photoThumbnail,
        circles = circles,
        archived = archived,
        isFavorite = isFavorite,
        deleted = deleted,
        deviceLookupKey = deviceLookupKey
    )

    private fun CachedContact.toRecord(): ContactRecordResponse? {
        val c = card ?: return null
        return ContactRecordResponse(
            id = id,
            uid = uid,
            card = c,
            crm = crm,
            photoThumbnail = photoThumbnail,
            archived = archived,
            isFavorite = isFavorite
        )
    }
}
