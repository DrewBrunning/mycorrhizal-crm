package com.mycorrhizal.crm.feature.tracking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mycorrhizal.crm.domain.repository.FormKey
import com.mycorrhizal.crm.domain.repository.SaveOutcome
import com.mycorrhizal.crm.domain.repository.UnsentContact
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.model.network.ActivityInput
import com.mycorrhizal.crm.network.ApiError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * M5 §6.5 (issue #151): the in-overlay quick-capture form's editable state,
 * kept OUTSIDE the composable so the save path is unit-testable without
 * Compose (the overlay window has no ViewModelStoreOwner, so a ViewModel is
 * unavailable). The sheet binds its fields to this; the Save button calls
 * [save], which saves the interaction through the offline queue (ADR 0052) so
 * it can be logged without leaving the call screen, connected or not.
 *
 * [onFirstInteraction] is #201 (WCAG 2.2.1 Timing Adjustable): the overlay
 * auto-dismisses after [QuickCaptureAutoDismiss]'s window so an ignored sheet
 * does not sit on screen forever, but once the user has engaged the form the
 * limit must not keep ticking. The callback is invoked exactly once, on the
 * first field edit, and lets the owner cancel that timer. The sheet
 * additionally fires it on the first focus event, so a TalkBack or
 * switch-access user who navigates to a field without typing also engages.
 */
class QuickCaptureFormState(
    private val unsentRepository: UnsentRepository,
    private val scope: CoroutineScope,
    val prefill: QuickCapturePrefill,
    private val blankTitleMessage: String = "Title is required",
    private val onFirstInteraction: () -> Unit = {}
) {
    var title by mutableStateOf(prefill.title)
        private set
    var type by mutableStateOf(prefill.type)
        private set
    var description by mutableStateOf("")
        private set
    var isSaving by mutableStateOf(false)
        private set
    var saved by mutableStateOf(false)
        private set
    var error by mutableStateOf<ApiError?>(null)
        private set

    /** The save is on this phone only, so far (ADR 0052). */
    var queued by mutableStateOf(false)
        private set

    /** Nothing was saved: too many items are waiting on this phone. */
    var queueFull by mutableStateOf(false)
        private set

    /** The localized "title is required" message; a validation error, not a request failure. */
    var titleError by mutableStateOf<String?>(null)
        private set

    val hasError: Boolean get() = error != null || titleError != null || queueFull
    private var interactionNotified = false
    private val formKey = FormKey()

    fun onTitleChange(value: String) {
        title = value
        clearErrors()
        notifyFirstInteraction()
    }

    fun onTypeChange(value: String) {
        type = value
        clearErrors()
        notifyFirstInteraction()
    }

    fun onDescriptionChange(value: String) {
        description = value
        clearErrors()
        notifyFirstInteraction()
    }

    private fun notifyFirstInteraction() {
        if (interactionNotified) return
        interactionNotified = true
        onFirstInteraction()
    }

    fun save() {
        if (isSaving || saved) return
        val trimmedTitle = title.trim()
        if (trimmedTitle.isBlank()) {
            clearErrors()
            titleError = blankTitleMessage
            return
        }
        isSaving = true
        clearErrors()
        val input = ActivityInput(
            title = trimmedTitle,
            type = type.trim().ifBlank { prefill.type },
            date = prefill.date,
            description = description.trim().ifBlank { null },
            contactIds = prefill.participants.map { it.id }.ifEmpty { null }
        )
        val contacts = prefill.participants.map { participant ->
            UnsentContact(participant.id, participant.displayName.takeUnless { it.isBlank() })
        }
        // Undispatched: the write reaches the repository before the sheet can be dismissed.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val key = formKey.forInput(input)
            when (val outcome = unsentRepository.createActivity(contacts, input, key)) {
                is SaveOutcome.Saved -> saved = true

                is SaveOutcome.Queued -> {
                    queued = true
                    saved = true
                }

                is SaveOutcome.Refused -> {
                    error = outcome.error
                    isSaving = false
                }

                SaveOutcome.QueueFull -> {
                    queueFull = true
                    isSaving = false
                }
            }
        }
    }

    private fun clearErrors() {
        error = null
        titleError = null
        queueFull = false
    }
}
