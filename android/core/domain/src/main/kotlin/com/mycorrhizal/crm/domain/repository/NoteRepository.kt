package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.model.network.NoteInput

/** Which notes the Notes screen lists (issue #2224); mirrors `GET /notes?scope=`. */
enum class NotesScope { ALL, UNFILED }

/** A page of `GET /notes`, with its T17 cursor-pagination state and the total for the scope. */
data class UnfiledNotesPage(
    val notes: List<Note>,
    val nextCursor: String?,
    val total: Int,
    /** ADR 0048: rows came from the offline mirror after a connectivity failure. */
    val servedFromCache: Boolean = false,
    /** ISO-8601 instant of the last successful sync, when [servedFromCache]. */
    val lastSyncedAt: String? = null
)

/** A page of one contact's notes (M19), with its T17 cursor-pagination state. */
data class ContactNotesPage(
    val notes: List<Note>,
    val nextCursor: String?,
    /** ADR 0048: rows came from the offline mirror after a connectivity failure. */
    val servedFromCache: Boolean = false,
    /** ISO-8601 instant of the last successful sync, when [servedFromCache]. */
    val lastSyncedAt: String? = null
)

/**
 * Note data access. Online-first: writes go to the server and the returned
 * record is mirrored into the local cache.
 */
@JvmDefaultWithoutCompatibility
interface NoteRepository {
    /**
     * A page of a contact's notes (M19: search/date-filtered, cursor-paginated).
     * [search] is free-text on content; [fromDate]/[toDate] are `YYYY-MM-DD`
     * bounds on the note date, both inclusive.
     */
    suspend fun listForContact(
        contactId: Int,
        cursor: String? = null,
        limit: Int? = null,
        search: String? = null,
        fromDate: String? = null,
        toDate: String? = null
    ): Result<ContactNotesPage>

    /**
     * The Notes drawer entry — `GET /notes`, not a contact's history. [NotesScope.ALL] lists every
     * note with its contact filled in; [NotesScope.UNFILED] is the N4 inbox (no contact).
     */
    suspend fun listNotes(
        scope: NotesScope,
        cursor: String? = null,
        limit: Int? = null
    ): Result<UnfiledNotesPage>

    /** A single note. */
    suspend fun get(id: Int): Result<Note>

    /** Create a note on a contact; returns the created note. */
    suspend fun create(
        contactId: Int,
        input: NoteInput,
        idempotencyKey: String? = null
    ): Result<Note>

    /** Create an unassigned note (`POST /notes`); returns the created note. */
    suspend fun createUnassigned(input: NoteInput, idempotencyKey: String? = null): Result<Note>

    /**
     * Adds a note the server has just created to the saved copy, so that a list pass already
     * running does not remove it. [contactId] is used when the note does not name one. [epoch] is
     * the session epoch from before the request: nothing is written if the session ended since.
     */
    suspend fun mirrorCreated(note: Note, contactId: Int?, epoch: Long)

    /** Update a note; returns the updated note. */
    suspend fun update(id: Int, input: NoteInput, revision: Int?): Result<Note>

    /** Delete a note (soft delete server-side; removes the local cache row). */
    suspend fun delete(id: Int, revision: Int?): Result<Unit>

    /** The note's images, newest first (ADR 0040 slice b). */
    suspend fun listImages(noteId: Int): Result<List<NoteImage>>

    /** Upload one image; the server re-encodes, stores and returns its metadata. */
    suspend fun uploadImage(
        noteId: Int,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): Result<NoteImage>

    /** Delete one image (soft delete server-side; files are removed after commit). */
    suspend fun deleteImage(noteId: Int, imageId: Int): Result<Unit>

    /** Set one image's sensitivity (`normal|private|secret`); returns the updated row (#2369). */
    suspend fun setImageSensitivity(
        noteId: Int,
        imageId: Int,
        sensitivity: String
    ): Result<NoteImage>
}
