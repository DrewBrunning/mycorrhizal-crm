package com.mycorrhizal.crm.data.repository

import com.mycorrhizal.crm.data.local.CacheSurfaces
import com.mycorrhizal.crm.data.local.CacheSyncState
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
import java.time.Clock
import java.time.Instant
import javax.inject.Inject

/**
 * The Notes list (issue #2616, backend #2744) and a contact's notes (issue #2797, backend #2813)
 * order by the note's own date. Their cursors are sort-specific, so every page of a list must send
 * this same value.
 */
private const val NOTES_SORT_DATE = "date"

/**
 * Online-first note access. Writes go to the server; successful responses are
 * mirrored into the Room cache. ADR 0048: a connectivity-class failure on a
 * first-page read serves the saved notes (flagged `servedFromCache`) with the
 * last-sync timestamp; 404/403/validation errors never fall back.
 */
class NoteRepositoryImpl @Inject constructor(
    private val apiClient: ApiClient,
    private val dao: CachedNoteDao,
    private val clock: Clock
) : NoteRepository {

    /** Test/simple construction with the system clock. */
    constructor(apiClient: ApiClient, dao: CachedNoteDao) : this(
        apiClient,
        dao,
        Clock.systemUTC()
    )

    override suspend fun listForContact(
        contactId: Int,
        cursor: String?,
        limit: Int?,
        search: String?,
        fromDate: String?,
        toDate: String?
    ): Result<ContactNotesPage> {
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
            val cached = response.notes.map { it.toCached(defaultContactId = contactId) }
            val unfilteredComplete = cursor == null &&
                search.isNullOrBlank() &&
                fromDate.isNullOrBlank() &&
                toDate.isNullOrBlank() &&
                response.nextCursor.isNullOrEmpty()
            if (unfilteredComplete) {
                dao.replaceForContact(contactId, cached)
            } else {
                dao.upsertAll(cached)
            }
            recordSuccess()
            return Result.success(
                ContactNotesPage(
                    notes = response.notes,
                    nextCursor = response.nextCursor
                )
            )
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (cursor == null && error.canServeSavedData()) {
            val saved = dao.getForContact(contactId)
            if (saved.isNotEmpty()) {
                val sync = recordAttempt("cached")
                return Result.success(
                    ContactNotesPage(
                        notes = saved.map { it.toNote(servedFromCache = true) },
                        nextCursor = null,
                        servedFromCache = true,
                        lastSyncedAt = sync?.lastSyncedAt
                    )
                )
            }
        }
        recordAttempt("error")
        return Result.failure(error)
    }

    override suspend fun listNotes(
        scope: NotesScope,
        cursor: String?,
        limit: Int?
    ): Result<UnfiledNotesPage> {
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
            val cached = page.notes.map { it.toCached() }
            if (cursor == null && page.nextCursor.isNullOrEmpty()) {
                // A complete first page is the whole set for the selected scope.
                if (scope == NotesScope.ALL) {
                    dao.replaceAll(cached)
                } else {
                    dao.replaceUnassigned(cached)
                }
            } else {
                dao.upsertAll(cached)
            }
            recordSuccess()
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
            val saved = when (scope) {
                NotesScope.ALL -> dao.getAll()
                NotesScope.UNFILED -> dao.getUnassigned()
            }
            if (saved.isNotEmpty()) {
                val sync = recordAttempt("cached")
                return Result.success(
                    UnfiledNotesPage(
                        notes = saved.map { it.toNote(servedFromCache = true) },
                        nextCursor = null,
                        total = saved.size,
                        servedFromCache = true,
                        lastSyncedAt = sync?.lastSyncedAt
                    )
                )
            }
        }
        recordAttempt("error")
        return Result.failure(error)
    }

    override suspend fun get(id: Int): Result<Note> {
        val result = apiClient.getNote(id)
        result.getOrNull()?.let {
            dao.upsert(it.toCached())
            return Result.success(it)
        }
        val error = result.exceptionOrNull().toApiErrorOrUnknown()
        if (error.canServeSavedData()) {
            val saved = dao.getById(id)
            if (saved != null && !saved.deleted) {
                recordAttempt("cached")
                return Result.success(saved.toNote(servedFromCache = true))
            }
        }
        return Result.failure(error)
    }

    override suspend fun create(contactId: Int, input: NoteInput): Result<Note> {
        val result = apiClient.createNote(contactId, input)
        result.getOrNull()?.let { dao.upsert(it.toCached(defaultContactId = contactId)) }
        return result
    }

    override suspend fun createUnassigned(input: NoteInput): Result<Note> {
        val result = apiClient.createUnassignedNote(input)
        result.getOrNull()?.let { dao.upsert(it.toCached()) }
        return result
    }

    override suspend fun update(id: Int, input: NoteInput, revision: Int?): Result<Note> {
        val result = apiClient.updateNote(id, input, revision)
        result.getOrNull()?.let { dao.upsert(it.toCached()) }
        return result
    }

    override suspend fun delete(id: Int, revision: Int?): Result<Unit> {
        val result = apiClient.deleteNote(id, revision)
        if (result.isSuccess) dao.deleteById(id)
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

    private suspend fun recordSuccess() {
        val now = Instant.now(clock).toString()
        val existing = dao.getSyncState(CacheSurfaces.NOTES)
        dao.upsertSyncState(
            (existing ?: CacheSyncState(surface = CacheSurfaces.NOTES)).copy(
                lastSyncedAt = now,
                lastAttemptAt = now,
                lastResult = "success",
                rowCount = dao.count(),
                approxBytes = dao.approxBytes()
            )
        )
    }

    private suspend fun recordAttempt(result: String): CacheSyncState? {
        val existing = dao.getSyncState(CacheSurfaces.NOTES)
        val updated = (existing ?: CacheSyncState(surface = CacheSurfaces.NOTES)).copy(
            lastAttemptAt = Instant.now(clock).toString(),
            lastResult = result,
            rowCount = dao.count(),
            approxBytes = dao.approxBytes()
        )
        dao.upsertSyncState(updated)
        return existing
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
