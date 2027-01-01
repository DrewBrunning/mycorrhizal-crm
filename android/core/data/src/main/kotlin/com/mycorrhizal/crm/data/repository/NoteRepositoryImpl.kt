package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheScopes
import com.mycorrhizal.crm.data.local.CacheSessionGuard
import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheWriteOrder
import com.mycorrhizal.crm.data.local.CachedNote
import com.mycorrhizal.crm.data.local.CachedNoteDao
import com.mycorrhizal.crm.domain.repository.ContactNotesPage
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.NotesScope
import com.mycorrhizal.crm.domain.repository.UnfiledNotesPage
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.network.ApiClient
import com.mycorrhizal.crm.network.canServeSavedData
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import java.text.Normalizer
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * The Notes list (issue #2616, backend #2744) and a contact's notes (issue #2797, backend #2813)
 * order by the note's own date. Their cursors are sort-specific, so every page of a list must send
 * this same value.
 */
private const val NOTES_SORT_DATE = "date"
private const val SECONDS_PER_DAY = 86_400L

/**
 * Online-first note access. Writes go to the server; successful responses are
 * mirrored into the Room cache. ADR 0048: a connectivity-class failure on a
 * first-page read serves the saved notes (flagged `servedFromCache`) with the
 * last-sync timestamp; 404/403/validation errors never fall back.
 *
 * The screens page incrementally, so deleted-elsewhere rows are only removed once an unfiltered
 * pass has reached its last page; until then pages only add to the mirror.
 */
class NoteRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedNoteDao,
    private val clock: Clock,
    private val guard: CacheSessionGuard
) : NoteRepository {

    /**
     * One unfiltered pass over a list, from its first page. [nextCursor] is the only page that may
     * continue it; a new first page replaces it, so a late page of a superseded pass is ignored.
     * A pass belongs to the session [epoch] it started in.
     */
    private class Pass(val epoch: Long, val ticket: Long) {
        var nextCursor: String? = null
        val cursors: MutableSet<String> = mutableSetOf()
        val seen: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    }

    private val passes = ConcurrentHashMap<String, Pass>()
    private val order = CacheWriteOrder<Int>()

    /** Test/simple construction with the system clock. */
    constructor(apiClient: ApiClient, dao: CachedNoteDao) : this(
        apiClient,
        dao,
        Clock.systemUTC(),
        CacheSessionGuard()
    )

    override suspend fun listForContact(
        contactId: Int,
        cursor: String?,
        limit: Int?,
        search: String?,
        fromDate: String?,
        toDate: String?
    ): Result<ContactNotesPage> {
        val scope = CacheScopes.contact(contactId)
        val unfiltered = search.isNullOrBlank() &&
            fromDate.isNullOrBlank() &&
            toDate.isNullOrBlank()
        val epoch = guard.epoch()
        val ticket = order.ticket()
        val pass = if (unfiltered) passFor(scope, cursor, epoch, ticket) else null
        val result = apiClient.listContactNotes(
            contactId,
            cursor,
            limit,
            search,
            fromDate,
            toDate,
            NOTES_SORT_DATE
        )
        val response = result.getOrNull()
        if (response != null) {
            guard.writeIfCurrent(epoch) {
                if (unfiltered && !order.claimList(scope, ticket)) return@writeIfCurrent
                upsertListed(
                    response.notes.map { it.toCached(defaultContactId = contactId) },
                    ticket
                )
                advance(scope, pass, response.notes, response.nextCursor) { seen ->
                    dao.retainForContact(contactId, seen)
                }
            }
            return Result.success(
                ContactNotesPage(
                    notes = response.notes,
                    nextCursor = response.nextCursor
                )
            )
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (cursor == null && error.canServeSavedData()) {
            val saved = guard.writeIfCurrent(epoch) {
                savedContactNotes(contactId, scope, search, fromDate, toDate)
            }
            if (saved != null) return Result.success(saved)
        }
        guard.writeIfCurrent(epoch) { recordAttempt(scope, "error") }
        return Result.failure(error)
    }

    private suspend fun savedContactNotes(
        contactId: Int,
        scope: String,
        search: String?,
        fromDate: String?,
        toDate: String?
    ): ContactNotesPage? {
        val saved = dao.getForContact(contactId)
        if (saved.isEmpty()) return null
        recordAttempt(scope, "cached")
        // An empty filtered view of a non-empty mirror is a real "no match".
        return ContactNotesPage(
            notes = saved.filtered(search, fromDate, toDate)
                .newestFirst()
                .map { it.toNote(servedFromCache = true) },
            nextCursor = null,
            servedFromCache = true,
            lastSyncedAt = dao.lastSyncedAt(CacheSurfaces.NOTES, scope, CacheScopes.ALL)
        )
    }

    override suspend fun listNotes(
        scope: NotesScope,
        cursor: String?,
        limit: Int?
    ): Result<UnfiledNotesPage> {
        val cacheScope = when (scope) {
            NotesScope.ALL -> CacheScopes.ALL
            NotesScope.UNFILED -> CacheScopes.UNFILED
        }
        val epoch = guard.epoch()
        val ticket = order.ticket()
        val pass = passFor(cacheScope, cursor, epoch, ticket)
        val result = when (scope) {
            NotesScope.ALL -> apiClient.listNotes(cursor, limit, "all", true, NOTES_SORT_DATE)

            NotesScope.UNFILED -> apiClient.listNotes(
                cursor,
                limit,
                "unfiled",
                false,
                NOTES_SORT_DATE
            )
        }
        val page = result.getOrNull()
        if (page != null) {
            guard.writeIfCurrent(epoch) {
                if (!order.claimList(cacheScope, ticket)) return@writeIfCurrent
                upsertListed(page.notes.map { it.toCached() }, ticket)
                advance(cacheScope, pass, page.notes, page.nextCursor) { seen ->
                    when (scope) {
                        NotesScope.ALL -> dao.retainAll(seen)
                        NotesScope.UNFILED -> dao.retainUnassigned(seen)
                    }
                }
            }
            return Result.success(
                UnfiledNotesPage(
                    notes = page.notes,
                    nextCursor = page.nextCursor,
                    total = page.total
                )
            )
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (cursor == null && error.canServeSavedData()) {
            val saved = guard.writeIfCurrent(epoch) { savedNotes(scope, cacheScope) }
            if (saved != null) return Result.success(saved)
        }
        guard.writeIfCurrent(epoch) { recordAttempt(cacheScope, "error") }
        return Result.failure(error)
    }

    private suspend fun savedNotes(scope: NotesScope, cacheScope: String): UnfiledNotesPage? {
        val saved = when (scope) {
            NotesScope.ALL -> dao.getAll()
            NotesScope.UNFILED -> dao.getUnassigned()
        }
        if (saved.isEmpty()) return null
        recordAttempt(cacheScope, "cached")
        return UnfiledNotesPage(
            notes = saved.newestFirst().map { it.toNote(servedFromCache = true) },
            nextCursor = null,
            total = saved.size,
            servedFromCache = true,
            lastSyncedAt = dao.lastSyncedAt(CacheSurfaces.NOTES, cacheScope, CacheScopes.ALL)
        )
    }

    /** The pass a request belongs to: a first page starts one, a later page must continue it. */
    private fun passFor(scope: String, cursor: String?, epoch: Long, ticket: Long): Pass? = if (
        cursor == null
    ) {
        Pass(epoch, ticket).also { passes[scope] = it }
    } else {
        passes[scope]?.takeIf { it.epoch == epoch && it.nextCursor == cursor }
    }

    /** Record one fetched page; on the last one, prune with [prune] and stamp the scope. */
    private suspend fun advance(
        scope: String,
        pass: Pass?,
        notes: List<Note>,
        nextCursor: String?,
        prune: suspend (Set<Int>) -> List<Int>
    ) {
        if (pass == null || passes[scope] !== pass) return
        pass.seen.addAll(notes.map { it.id })
        when {
            nextCursor.isNullOrEmpty() -> {
                passes.remove(scope, pass)
                // Rows written since the pass began stay; removed ones must not come back.
                prune(pass.seen + order.newerThan(pass.ticket)).forEach(order::wrote)
                dao.recordSuccess(
                    CacheSurfaces.NOTES,
                    scope,
                    Instant.now(clock),
                    dao.count(),
                    dao.approxBytes()
                )
            }

            // A cursor that comes round again would never finish: give up without pruning.
            !pass.cursors.add(nextCursor) -> passes.remove(scope, pass)

            else -> pass.nextCursor = nextCursor
        }
    }

    /** Write a list page's rows, except those something newer than the request holds. */
    private suspend fun upsertListed(notes: List<CachedNote>, ticket: Long) {
        val newer = order.newerThan(ticket)
        val current = notes.filterNot { it.id in newer }
        order.listed(current.map { it.id }, ticket)
        dao.upsertAll(current)
    }

    /** Mirror one record; running passes must not prune a note written after their first page. */
    private suspend fun mirror(note: CachedNote, epoch: Long) {
        guard.writeIfCurrent(epoch) {
            passes.values.forEach { it.seen.add(note.id) }
            order.wrote(note.id)
            dao.upsert(note)
        }
    }

    override suspend fun get(id: Int): Result<Note> {
        val epoch = guard.epoch()
        val result = apiClient.getNote(id)
        result.getOrNull()?.let {
            mirror(it.toCached(), epoch)
            return Result.success(it)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = guard.writeIfCurrent(epoch) {
                dao.getById(id)?.takeUnless { it.deleted }
                    ?.also { recordAttempt(CacheScopes.ALL, "cached") }
            }
            if (saved != null) return Result.success(saved.toNote(servedFromCache = true))
        }
        return Result.failure(error)
    }

    override suspend fun create(
        contactId: Int,
        input: NoteInput,
        idempotencyKey: String?
    ): Result<Note> {
        val epoch = guard.epoch()
        val result = apiClient.createNote(contactId, input, idempotencyKey)
        result.getOrNull()?.let { mirrorCreated(it, contactId, epoch) }
        return result
    }

    override suspend fun createUnassigned(input: NoteInput, idempotencyKey: String?): Result<Note> {
        val epoch = guard.epoch()
        val result = apiClient.createUnassignedNote(input, idempotencyKey)
        result.getOrNull()?.let { mirrorCreated(it, null, epoch) }
        return result
    }

    override suspend fun mirrorCreated(note: Note, contactId: Int?, epoch: Long) {
        mirror(note.toCached(defaultContactId = contactId), epoch)
    }

    override suspend fun update(id: Int, input: NoteInput, revision: Int?): Result<Note> {
        val epoch = guard.epoch()
        val result = apiClient.updateNote(id, input, revision)
        result.getOrNull()?.let { mirror(it.toCached(), epoch) }
        return result
    }

    override suspend fun delete(id: Int, revision: Int?): Result<Unit> {
        val epoch = guard.epoch()
        val result = apiClient.deleteNote(id, revision)
        if (result.isSuccess) {
            guard.writeIfCurrent(epoch) {
                order.wrote(id)
                dao.deleteById(id)
            }
        }
        return result
    }

    override suspend fun listImages(noteId: Int): Result<List<NoteImage>> =
        apiClient.listNoteImages(noteId).map { it.images }

    override suspend fun uploadImage(
        noteId: Int,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<NoteImage> = apiClient.uploadNoteImage(noteId, fileName, mimeType, bytes)

    override suspend fun deleteImage(noteId: Int, imageId: Int): Result<Unit> =
        apiClient.deleteNoteImage(noteId, imageId)

    override suspend fun setImageSensitivity(
        noteId: Int,
        imageId: Int,
        sensitivity: String
    ): Result<NoteImage> = apiClient.patchNoteImageSensitivity(noteId, imageId, sensitivity)

    private suspend fun recordAttempt(scope: String, result: String) {
        dao.recordAttempt(
            CacheSurfaces.NOTES,
            scope,
            result,
            Instant.now(clock),
            dao.count(),
            dao.approxBytes()
        )
    }

    /** The server's `sort=date` order: the note's own date, then id, both descending. */
    private fun List<CachedNote>.newestFirst(): List<CachedNote> = sortedWith(
        compareByDescending<CachedNote> { instantOrNull(it.date) ?: Instant.MIN }
            .thenByDescending { it.id }
    )

    /** The server's `search`/`fromDate`/`toDate` filters, applied to saved rows. */
    private fun List<CachedNote>.filtered(
        search: String?,
        fromDate: String?,
        toDate: String?
    ): List<CachedNote> {
        val pattern = search?.trim()?.takeIf { it.isNotEmpty() }?.let { likePattern(it) }
        val from = dayStart(fromDate)
        val until = dayStart(toDate)?.plusSeconds(SECONDS_PER_DAY)
        return filter { note ->
            val date = instantOrNull(note.date)
            val matchesText = pattern == null || pattern.containsMatchIn(
                nfc(note.content.orEmpty())
            )
            val afterFrom = from == null || (date != null && date >= from)
            val beforeUntil = until == null || (date != null && date < until)
            matchesText && afterFrom && beforeUntil
        }
    }

    /** SQL `LIKE %term%`, case-insensitive: `%` and `_` in the term are wildcards there too. */
    private fun likePattern(term: String): Regex = Regex(
        nfc(term).map { char ->
            when (char) {
                '%' -> ".*"
                '_' -> "."
                else -> Regex.escape(char.toString())
            }
        }.joinToString(""),
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private fun nfc(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFC)

    private fun dayStart(value: String?): Instant? = value?.let {
        try {
            LocalDate.parse(it).atStartOfDay(ZoneOffset.UTC).toInstant()
        } catch (_: DateTimeParseException) {
            // The server ignores an unreadable bound.
            null
        }
    }

    private fun Note.toCached(defaultContactId: Int? = null): CachedNote = CachedNote(
        id = id,
        uuid = uuid,
        content = content,
        date = date,
        contactId = contactId ?: defaultContactId,
        revision = revision,
        updatedAt = updatedAt ?: createdAt,
        deleted = deleted
    )

    private fun CachedNote.toNote(servedFromCache: Boolean = false): Note = Note(
        id = id,
        createdAt = updatedAt,
        updatedAt = updatedAt,
        uuid = uuid,
        content = content,
        date = date,
        contactId = contactId,
        revision = revision,
        deleted = deleted,
        servedFromCache = servedFromCache
    )
}
