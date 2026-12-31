package com.mycorrhizal.crm.feature.timeline

import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.data.share.ShareDraftHolder
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.EditOutcome
import com.mycorrhizal.crm.domain.repository.FormKey
import com.mycorrhizal.crm.domain.repository.LostContent
import com.mycorrhizal.crm.domain.repository.NoteRepository
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.Note
import com.mycorrhizal.crm.model.network.NoteImage
import com.mycorrhizal.crm.model.network.NoteInput
import com.mycorrhizal.crm.model.util.DateFieldValue
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One picked image awaiting the note id (create mode). */
data class PendingNoteImage(val fileName: String, val mimeType: String, val bytes: ByteArray)

/**
 * Editable form state for a note. `content` and `date` are required by the
 * backend; the date uses the same loose ISO-8601 check as activities.
 *
 * M19 contact reassignment: [targetContactId] is the note's contact — the
 * route's contact in create mode, the loaded note's contact in edit mode —
 * and may be changed to any contact (or cleared to "unfiled") via
 * [NoteFormViewModel.searchContacts]/[NoteFormViewModel.selectContact].
 */
data class NoteFormState(
    val contactId: Int = 0,
    val noteId: Int? = null,
    /** ADR 0052: the unsent item being edited; photos are not offered. */
    val queuedId: String? = null,
    /** ADR 0052: prefilled from a lost entry the server may already hold. */
    val mayDuplicate: Boolean = false,
    /** The loaded note's stable uuid (edit mode); what a standing share is keyed by. */
    val uuid: String? = null,
    val content: String = "",
    val date: String = "",
    /** Currently selected target contact; null means an unassigned note. */
    val targetContactId: Int? = null,
    /** Display name of [targetContactId], for the selected-contact chip. */
    val targetContactName: String? = null,
    val contactSearchQuery: String = "",
    val contactSearchResults: List<ContactSummary> = emptyList(),
    val contactSearchLoading: Boolean = false,
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    @StringRes val errorRes: Int? = null,
    val error: ApiError? = null,
    /** ADR 0052: a create with photos found no connection; they cannot wait on the phone. */
    val photosNeedConnection: Boolean = false,
    /** ADR 0008: the `revision` the record had when this edit began; sent as `If-Match` on save. */
    val revision: Int? = null,
    /** ADR 0008: the save was rejected with 412 — the record changed elsewhere since it loaded. */
    val conflict: Boolean = false,
    /** ADR 0040: the note's server-side images (edit mode). */
    val images: List<NoteImage> = emptyList(),
    /** Picked in create mode; uploaded after the note exists. */
    val pendingImages: List<PendingNoteImage> = emptyList(),
    /**
     * Create mode: the note exists but not all of its photos uploaded. While set, [pendingImages]
     * is what is left, save() only uploads them, and the other fields are locked.
     */
    val createdId: Int? = null,
    val imagesLoading: Boolean = false,
    val imagesBusy: Boolean = false,
    /** #2369: the image whose last sensitivity change failed; its viewer shows the error. */
    val sensitivityFailedImageId: Int? = null,
    /** Issue #1751: the editable state the form opened with, for [isDirty]. */
    val baseline: NoteFormState? = null
) {
    val isEdit: Boolean get() = noteId != null

    /** A save without photos is on its way to the queue, which cannot take any. */
    val queuedSaveRunning: Boolean
        get() = isSaving && !isEdit && createdId == null && pendingImages.isEmpty()

    /** Something that already exists, on the server or on this phone, is being changed. */
    val isExisting: Boolean get() = isEdit || queuedId != null
    val hasContent: Boolean get() = content.isNotBlank()

    val isDirty: Boolean get() = baseline != null && editableSnapshot() != baseline

    private fun editableSnapshot(): NoteFormState = copy(
        targetContactName = null,
        contactSearchQuery = "",
        contactSearchResults = emptyList(),
        contactSearchLoading = false,
        isLoading = false,
        isSaving = false,
        errorRes = null,
        error = null,
        photosNeedConnection = false,
        conflict = false,
        images = emptyList(),
        pendingImages = emptyList(),
        imagesLoading = false,
        imagesBusy = false,
        sensitivityFailedImageId = null,
        baseline = null
    )

    fun snapshotForBaseline(): NoteFormState = editableSnapshot()

    /**
     * An image-only note (ADR 0040 decision 11): no text, photos queued in
     * create mode. The server accepts the empty note for a one-hour window
     * while the photos upload.
     */
    val isImageOnlyCreate: Boolean get() = !isEdit && !hasContent && pendingImages.isNotEmpty()

    fun toInput(): NoteInput = NoteInput(
        content = content.trim(),
        date = DateFieldValue.normalizeCalendarDayInstant(date),
        contactId = targetContactId,
        awaitingImages = if (isImageOnlyCreate) true else null
    )

    fun validate(): Int? = when {
        // Edit mode lets the server decide: it accepts empty text only while the
        // note holds a live image (note_requires_content_or_image).
        !hasContent && !isImageOnlyCreate && !isEdit -> R.string.note_error_content

        date.isBlank() -> R.string.note_error_date_required

        // DateField only emits a backend-accepted shape, so no format check.
        else -> null
    }
}

sealed interface NoteFormEvent {
    data object Saved : NoteFormEvent

    /** Kept on the phone; it is sent when the server can be reached. */
    data object Queued : NoteFormEvent

    /** The unsent item left the queue before its form could open. */
    data object Gone : NoteFormEvent
}

@HiltViewModel
class NoteFormViewModel @Inject constructor(
    private val noteRepository: NoteRepository,
    private val contactRepository: ContactRepository,
    private val shareDrafts: ShareDraftHolder,
    private val unsentRepository: UnsentRepository,
    private val recoveryRepository: RecoveryRepository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val contactId: Int = run {
        val raw: Any? = savedStateHandle["contactId"]
        (raw as? Int) ?: (raw as? String)?.toIntOrNull() ?: 0
    }

    private val noteId: Int? = run {
        val raw: Any? = savedStateHandle["noteId"]
        (raw as? Int) ?: (raw as? String)?.toIntOrNull()
    }

    private val queuedId: String? = savedStateHandle["queuedId"]

    private val recoveryId: String? = savedStateHandle["recoveryId"]

    // ADR 0029 §6 (issue #1271): text shared into the app prefills a *new* note once. The
    // route carries only an opaque key; the text itself was stashed in-memory by the intake
    // and is consumed here, so a second read (recreate, back-stack replay) gets nothing.
    // Edit mode never reads it — a stray key must not overwrite an existing note.
    private val prefill: String? = if (noteId == null) {
        (savedStateHandle.get<String>("prefill"))?.let(shareDrafts::take)
    } else {
        null
    }

    private val _uiState = MutableStateFlow(
        NoteFormState(
            contactId = contactId,
            noteId = noteId,
            queuedId = queuedId,
            content = prefill.orEmpty(),
            targetContactId = contactId.takeIf { it != 0 }
        ).let { it.copy(baseline = it.snapshotForBaseline()) }
    )
    val uiState: StateFlow<NoteFormState> = _uiState.asStateFlow()

    private val _events = MutableStateFlow<NoteFormEvent?>(null)
    val events: StateFlow<NoteFormEvent?> = _events

    private var searchJob: Job? = null

    private val formKey = FormKey()

    init {
        if (noteId != null) {
            loadExisting()
        } else if (queuedId != null) {
            loadQueued(queuedId)
        } else if (recoveryId != null) {
            loadRecovery(recoveryId)
        } else {
            resolveRouteContact()
        }
    }

    /**
     * Create mode: resolve the route contact's name so the reassignment chip
     * shows who the note will be attached to. Best-effort — a failure falls
     * back to a bare "#id" label.
     */
    private fun resolveRouteContact() {
        if (contactId == 0) return
        resolveContactName(contactId)
    }

    /**
     * Best-effort name resolution for a contact id. The note API never
     * populates a note's nested `contact` (no Preload in GetNote/UpdateNote/
     * CreateNote — it serializes a zero-valued struct), so a note's assigned
     * contact name can't be read off the note itself; it must be resolved
     * here, the same way create mode resolves the route contact. A failure
     * falls back to a bare "#id" chip, which still carries the correct
     * targetContactId for saving.
     */
    private fun resolveContactName(id: Int) {
        viewModelScope.launch {
            contactRepository.getContact(id).fold(
                onSuccess = { record ->
                    val name = record.card?.displayName?.takeIf { it.isNotBlank() } ?: "#$id"
                    _uiState.update { it.copy(targetContactName = name) }
                },
                onFailure = { _uiState.update { it.copy(targetContactName = "#$id") } }
            )
        }
    }

    fun loadExisting() {
        val id = noteId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorRes = null, error = null) }
            noteRepository.get(id).foldApiError(
                onSuccess = { note ->
                    _uiState.update { state ->
                        val loaded = state.toFormState(note).copy(isLoading = false)
                        loaded.copy(baseline = loaded.snapshotForBaseline())
                    }
                    note.contactId?.let { contactId -> resolveContactName(contactId) }
                    loadImages()
                },
                onError = { error ->
                    _uiState.update { it.copy(isLoading = false, error = error) }
                }
            )
        }
    }

    /** ADR 0052: fills the form from an unsent item, which stays held until the form closes. */
    private fun loadQueued(localId: String) {
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val item = unsentRepository.beginEdit(localId)
            val note = item?.note
            if (note == null) {
                _events.value = NoteFormEvent.Gone
                return@launch
            }
            val contact = item.contacts.firstOrNull()
            _uiState.update { state ->
                val loaded = state.copy(
                    content = note.content.orEmpty(),
                    date = note.date.orEmpty(),
                    targetContactId = contact?.id,
                    targetContactName = contact?.name,
                    isLoading = false
                )
                loaded.copy(baseline = loaded.snapshotForBaseline())
            }
            if (contact != null && contact.name == null) resolveContactName(contact.id)
        }
    }

    /** ADR 0052 "Save again": a create form holding a lost note. The entry stays. */
    private fun loadRecovery(id: String) {
        _uiState.update { it.copy(isLoading = true) }
        viewModelScope.launch {
            val lost = recoveryRepository.get(id)
            val note = (lost?.content as? LostContent.Note)?.input
            if (note == null) {
                _uiState.update { it.copy(isLoading = false) }
                resolveRouteContact()
                return@launch
            }
            val contact = lost.contacts.firstOrNull()
            _uiState.update { state ->
                val loaded = state.copy(
                    content = note.content.orEmpty(),
                    date = note.date.orEmpty(),
                    targetContactId = contact?.id,
                    targetContactName = contact?.name,
                    mayDuplicate = lost.mayHaveBeenSent,
                    isLoading = false
                )
                loaded.copy(baseline = loaded.snapshotForBaseline())
            }
            if (contact != null && contact.name == null) resolveContactName(contact.id)
        }
    }

    override fun onCleared() {
        queuedId?.let(unsentRepository::endEdit)
    }

    fun onContentChange(value: String) = _uiState.update { it.copy(content = value) }
    fun onDateChange(value: String) = _uiState.update { it.copy(date = value) }
    fun onErrorShown() = _uiState.update {
        it.copy(errorRes = null, error = null, photosNeedConnection = false)
    }

    /** Conflict dialog "Keep editing": leave the form as typed (nothing was saved). */
    fun onConflictKeepEditing() = _uiState.update { it.copy(conflict = false) }

    /** Conflict dialog "Load latest version": discard the edit and refetch the server's copy. */
    fun onConflictLoadLatest() {
        _uiState.update { it.copy(conflict = false) }
        loadExisting()
    }

    /**
     * Debounced contact search for the reassignment picker — same
     * cancel-and-relaunch shape as RelationshipsViewModel.searchContacts.
     */
    fun searchContacts(query: String) {
        _uiState.update { it.copy(contactSearchQuery = query) }
        searchJob?.cancel()
        if (query.isBlank()) {
            _uiState.update {
                it.copy(
                    contactSearchResults = emptyList(),
                    contactSearchLoading = false
                )
            }
            return
        }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            _uiState.update { it.copy(contactSearchLoading = true) }
            contactRepository.listContacts(search = query, limit = 25).fold(
                onSuccess = { page ->
                    _uiState.update {
                        it.copy(contactSearchResults = page.contacts, contactSearchLoading = false)
                    }
                },
                onFailure = {
                    _uiState.update { it.copy(contactSearchLoading = false) }
                }
            )
        }
    }

    /** Reassign the note to [contact] (matching web's EditTimelineItemDialog). */
    fun selectContact(contact: ContactSummary) {
        _uiState.update {
            it.copy(
                targetContactId = contact.id,
                targetContactName = contact.displayName,
                contactSearchQuery = "",
                contactSearchResults = emptyList(),
                contactSearchLoading = false
            )
        }
    }

    /** Clear the assignment, moving the note back to the unfiled inbox. */
    fun clearContact() {
        _uiState.update { it.copy(targetContactId = null, targetContactName = null) }
    }

    /**
     * Queue picked images. An edit uploads immediately (the note id exists);
     * a create keeps them pending until [save] creates the note.
     */
    fun addImages(picked: List<PendingNoteImage>) {
        if (picked.isEmpty()) return
        val id = noteId
        if (id == null) {
            if (_uiState.value.queuedSaveRunning) return
            _uiState.update { it.copy(pendingImages = it.pendingImages + picked) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(imagesBusy = true, error = null) }
            var failed: ApiError? = null
            for (image in picked) {
                noteRepository.uploadImage(id, image.fileName, image.mimeType, image.bytes)
                    .onFailure { failed = it.toApiError() }
            }
            _uiState.update { it.copy(imagesBusy = false, error = failed) }
            loadImages()
        }
    }

    /**
     * #2369: set a server-side image's sensitivity (edit mode). Like a delete it
     * applies at once, not on save; the row is replaced with the server's copy.
     */
    fun setImageSensitivity(imageId: Int, sensitivity: String) {
        val id = noteId ?: return
        val current = _uiState.value.images.firstOrNull { it.id == imageId } ?: return
        if (current.sensitivity.orEmpty().ifEmpty { SENSITIVITY_NORMAL } == sensitivity) return
        viewModelScope.launch {
            _uiState.update { it.copy(imagesBusy = true, sensitivityFailedImageId = null) }
            noteRepository.setImageSensitivity(id, imageId, sensitivity).fold(
                onSuccess = { updated ->
                    _uiState.update { state ->
                        state.copy(
                            images = state.images.map { if (it.id == imageId) updated else it }
                        )
                    }
                },
                onFailure = {
                    _uiState.update { it.copy(sensitivityFailedImageId = imageId) }
                }
            )
            _uiState.update { it.copy(imagesBusy = false) }
        }
    }

    /** Remove a server-side image (edit mode). */
    fun deleteImage(imageId: Int) {
        val id = noteId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(imagesBusy = true, error = null) }
            noteRepository.deleteImage(id, imageId).fold(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(images = state.images.filterNot { it.id == imageId })
                    }
                },
                onFailure = { error ->
                    _uiState.update { it.copy(error = error as? ApiError) }
                }
            )
            _uiState.update { it.copy(imagesBusy = false) }
        }
    }

    private fun loadImages() {
        val id = noteId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(imagesLoading = true) }
            val loaded = loadOwnerImages { noteRepository.listImages(id) }
            _uiState.update {
                it.copy(
                    images = loaded.images ?: it.images,
                    imagesLoading = false,
                    error = loaded.error ?: it.error
                )
            }
        }
    }

    fun save() {
        val state = _uiState.value
        if (state.isSaving) return

        // A retry after a partial save: the note exists, so only its photos are left.
        state.createdId?.let { id ->
            _uiState.update { it.copy(isSaving = true, errorRes = null, error = null) }
            viewModelScope.launch { uploadPendingImages(id) }
            return
        }

        val problem = state.validate()
        if (problem != null) {
            _uiState.update { it.copy(errorRes = problem, error = null) }
            return
        }

        val input = state.toInput()
        _uiState.update {
            it.copy(isSaving = true, errorRes = null, error = null, photosNeedConnection = false)
        }
        if (queuedId != null) {
            saveQueued(queuedId, state, input)
            return
        }
        val id = state.noteId
        if (id != null) {
            viewModelScope.launch { update(id, input, state.revision) }
            return
        }
        // Undispatched: the write reaches the repository before the screen can be left.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            val key = formKey.forInput(input)
            if (state.pendingImages.isEmpty()) {
                createThroughQueue(state.contactToQueue(), input, key)
            } else {
                createWithPhotos(state.targetContactId, input, key)
            }
        }
    }

    private suspend fun update(id: Int, input: NoteInput, revision: Int?) {
        noteRepository.update(id, input, revision).foldApiError(
            onSuccess = {
                _uiState.update { it.copy(isSaving = false) }
                _events.value = NoteFormEvent.Saved
            },
            onError = { error ->
                _uiState.update {
                    if (error is ApiError.PreconditionFailed) {
                        it.copy(isSaving = false, conflict = true)
                    } else {
                        it.copy(isSaving = false, error = error)
                    }
                }
            }
        )
    }

    private suspend fun createThroughQueue(contact: UnsentContact?, input: NoteInput, key: String) {
        val outcome = unsentRepository.createNote(contact, input, key)
        _uiState.update {
            when (outcome) {
                is SaveOutcome.Refused -> it.copy(isSaving = false, error = outcome.error)

                SaveOutcome.QueueFull ->
                    it.copy(isSaving = false, errorRes = R.string.unsent_queue_full)

                else -> it.copy(isSaving = false)
            }
        }
        when (outcome) {
            is SaveOutcome.Saved -> _events.value = NoteFormEvent.Saved
            is SaveOutcome.Queued -> _events.value = NoteFormEvent.Queued
            else -> Unit
        }
    }

    /** Photos need the note's id, so the note goes straight to the server (ADR 0052). */
    private suspend fun createWithPhotos(contactId: Int?, input: NoteInput, key: String) {
        val result = if (contactId != null) {
            noteRepository.create(contactId, input, key)
        } else {
            noteRepository.createUnassigned(input, key)
        }
        var createdId: Int? = null
        result.foldApiError(
            onSuccess = { saved ->
                createdId = saved.id
                _uiState.update { it.copy(createdId = saved.id) }
            },
            onError = { error ->
                _uiState.update {
                    it.copy(
                        isSaving = false,
                        error = error,
                        photosNeedConnection = error is ApiError.Network
                    )
                }
            }
        )
        createdId?.let { uploadPendingImages(it) }
    }

    /** The contact as the queue labels it; the "#id" stand-in is not a name. */
    private fun NoteFormState.contactToQueue(): UnsentContact? = targetContactId?.let { id ->
        UnsentContact(id, targetContactName?.takeUnless { it == "#$id" })
    }

    private fun saveQueued(localId: String, state: NoteFormState, input: NoteInput) {
        val contact = state.contactToQueue()
        viewModelScope.launch {
            val outcome =
                unsentRepository.saveEdit(localId, listOfNotNull(contact), input, null)
            if (outcome != EditOutcome.SAVED) {
                val error = if (outcome == EditOutcome.FAILED) {
                    R.string.error_reason_common_database_error
                } else {
                    R.string.unsent_sent_while_editing
                }
                _uiState.update { it.copy(isSaving = false, errorRes = error) }
                return@launch
            }
            val refusal = unsentRepository.refusalOf(localId)
            _uiState.update { it.copy(isSaving = false, error = refusal) }
            if (refusal == null) _events.value = NoteFormEvent.Saved
        }
    }

    /**
     * Upload the queued photos of the just-created note one after the other, dropping each as it
     * succeeds. Saved is emitted only once none is left; a failed one stays queued for a retry.
     */
    private suspend fun uploadPendingImages(id: Int) {
        val failed = mutableListOf<PendingNoteImage>()
        var error: ApiError? = null
        while (true) {
            // Re-read each time: photos can be added while an upload is in flight.
            val image = _uiState.value.pendingImages
                .firstOrNull { pending -> failed.none { it === pending } } ?: break
            noteRepository.uploadImage(id, image.fileName, image.mimeType, image.bytes).fold(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(pendingImages = state.pendingImages.filterNot { it === image })
                    }
                },
                onFailure = {
                    failed += image
                    error = it.toApiError()
                }
            )
        }
        _uiState.update { it.copy(isSaving = false, error = error) }
        if (failed.isEmpty()) _events.value = NoteFormEvent.Saved
    }

    fun onSaveShown() {
        _events.value = null
    }

    private fun NoteFormState.toFormState(note: Note): NoteFormState = copy(
        uuid = note.uuid,
        content = note.content.orEmpty(),
        date = note.date.orEmpty(),
        targetContactId = note.contactId,
        revision = note.revision,
        // Deliberately NOT read from note.contact — the note API never
        // populates it (zero-valued struct); the name is resolved via
        // ContactRepository by [loadExisting] instead.
        targetContactName = null
    )

    private companion object {
        const val SEARCH_DEBOUNCE_MS = 300L
    }
}
