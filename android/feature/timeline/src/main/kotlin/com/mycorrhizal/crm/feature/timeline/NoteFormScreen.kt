package com.mycorrhizal.crm.feature.timeline

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.util.DateFieldMode
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DateField
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.WriteConflictDialog
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported

/**
 * Reads the picked URIs into upload payloads. Extracted from the composable so
 * the byte/type mapping is testable without the system photo picker.
 */
internal fun readPickedNoteImages(
    resolver: ContentResolver,
    uris: List<Uri>
): List<PendingNoteImage> = uris.mapNotNull { uri ->
    val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
    if (bytes == null) {
        null
    } else {
        PendingNoteImage(
            fileName = "photo.jpg",
            mimeType = resolver.getType(uri) ?: "image/jpeg",
            bytes = bytes
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteFormScreen(
    onSaved: () -> Unit,
    onBack: () -> Unit,
    // Issue #2518: opens the standing-share screen for the saved note (given its uuid).
    onShare: ((String) -> Unit)? = null,
    viewModel: NoteFormViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnSaved = rememberUpdatedState(onSaved)
    val currentOnBack = rememberUpdatedState(onBack)
    val context = LocalContext.current
    val pickImageRequest =
        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(10)
    ) { uris -> viewModel.addImages(readPickedNoteImages(context.contentResolver, uris)) }

    LaunchedEffect(events) {
        when (events) {
            NoteFormEvent.Saved -> {
                viewModel.onSaveShown()
                currentOnSaved.value()
            }

            NoteFormEvent.Queued -> {
                viewModel.onSaveShown()
                // The application context: the toast outlives the closing form.
                Toast.makeText(
                    context.applicationContext,
                    R.string.unsent_saved_on_phone,
                    Toast.LENGTH_LONG
                ).show()
                currentOnSaved.value()
            }

            NoteFormEvent.Gone -> {
                viewModel.onSaveShown()
                currentOnBack.value()
            }

            null -> Unit
        }
    }

    FormScaffold(
        title = if (state.isExisting) {
            stringResource(
                R.string.note_edit
            )
        } else {
            stringResource(R.string.note_new)
        },
        // After a partial save the note exists, so leaving goes the saved way (the list
        // reloads) and only the photos still queued are lost.
        onBack = if (state.createdId != null) onSaved else onBack,
        saveLabel = if (state.isExisting) {
            stringResource(
                R.string.note_save
            )
        } else {
            stringResource(R.string.note_create)
        },
        isSaving = state.isSaving,
        onSave = viewModel::save,
        snackbarHostState = snackbarHostState,
        isDirty = state.createdId != null || state.isDirty,
        entityLabel = stringResource(R.string.entity_note),
        discardMessage = state.createdId?.let { stringResource(R.string.note_discard_photos_body) },
        showSaveBar = !state.isLoading
    ) { padding ->
        when {
            state.isLoading -> LoadingSkeleton(modifier = Modifier.padding(padding))

            else -> NoteFormContent(
                state = state,
                onContentChange = viewModel::onContentChange,
                onDateChange = viewModel::onDateChange,
                onContactSearchChange = viewModel::searchContacts,
                onPickContact = viewModel::selectContact,
                onClearContact = viewModel::clearContact,
                onAddImages = { imagePicker.launch(pickImageRequest) },
                onDeleteImage = viewModel::deleteImage,
                onSetImageSensitivity = viewModel::setImageSensitivity,
                onShare = onShare,
                modifier = Modifier.padding(padding)
            )
        }
    }

    if (state.conflict) {
        WriteConflictDialog(
            onLoadLatest = viewModel::onConflictLoadLatest,
            onKeep = viewModel::onConflictKeepEditing
        )
    }

    val requestError = state.errorRes?.let { stringResource(it) } ?: state.error?.localizedMessage()
    val photosHint = stringResource(R.string.unsent_photos_need_connection)
    val errorMessage = requestError?.let {
        if (state.photosNeedConnection) "$it $photosHint" else it
    }
    errorMessage?.let { message ->
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

@Composable
fun NoteFormContent(
    state: NoteFormState,
    onContentChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onContactSearchChange: (String) -> Unit,
    onPickContact: (com.mycorrhizal.crm.model.network.ContactSummary) -> Unit,
    onClearContact: () -> Unit,
    modifier: Modifier = Modifier,
    onAddImages: () -> Unit = {},
    onDeleteImage: (Int) -> Unit = {},
    onSetImageSensitivity: (Int, String) -> Unit = { _, _ -> },
    onShare: ((String) -> Unit)? = null
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (state.mayDuplicate) DuplicateWarning()
        // A retry only uploads photos, so after a partial save nothing else can be changed.
        val editable = state.createdId == null
        if (!editable) {
            Text(
                text = stringResource(R.string.note_photos_not_uploaded),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        ThemedOutlinedTextField(
            value = state.content,
            onValueChange = onContentChange,
            label = { Text(stringResource(R.string.note_content)) },
            minLines = 6,
            enabled = editable,
            modifier = Modifier.fillMaxWidth()
        )
        DateField(
            value = state.date,
            onValueChange = onDateChange,
            label = stringResource(R.string.note_date),
            mode = DateFieldMode.DATE_TIME,
            testTag = "note-date",
            enabled = editable,
            modifier = Modifier.fillMaxWidth()
        )

        // M19: contact reassignment (web's EditTimelineItemDialog) — the
        // currently assigned contact as a removable chip, plus a debounced
        // search to move the note to any contact (or clear it back to unfiled).
        HorizontalDivider()
        Text(
            text = stringResource(R.string.note_assign_contact),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Issue #1773: with a contact already assigned, the search stays hidden until
        // "Change" is tapped -- an empty "Search contacts" box under the assigned
        // contact read as a second, unfilled field.
        var changing by remember(state.targetContactName != null) { mutableStateOf(false) }
        if (state.targetContactName != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = state.targetContactName,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f)
                )
                if (!changing) {
                    TextButton(
                        onClick = { changing = true },
                        enabled = editable,
                        modifier = Modifier.buttonFocusRing()
                    ) {
                        Text(stringResource(R.string.note_change_contact))
                    }
                }
                TextButton(
                    onClick = onClearContact,
                    enabled = editable,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.note_clear_contact))
                }
            }
        }
        if (state.targetContactName == null || changing) {
            ContactSearchField(
                query = state.contactSearchQuery,
                results = state.contactSearchResults,
                loading = state.contactSearchLoading,
                onQueryChange = onContactSearchChange,
                onPick = {
                    changing = false
                    onPickContact(it)
                },
                labelRes = R.string.note_search_contact,
                enabled = editable
            )
        }

        // ADR 0052: an unsent note takes no photos.
        if (state.queuedId == null) {
            HorizontalDivider()
            Text(
                text = stringResource(R.string.note_images_add),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            NoteImageSection(
                images = state.images,
                pendingCount = state.pendingImages.size,
                loading = state.imagesLoading,
                busy = state.imagesBusy || state.queuedSaveRunning,
                onAdd = onAddImages,
                onDelete = onDeleteImage,
                onSetSensitivity = onSetImageSensitivity,
                sensitivityFailedImageId = state.sensitivityFailedImageId
            )
        }

        // Issue #2518: a standing, read-only share of this note (ADR 0042).
        val uuid = state.uuid
        // Issue #2527: standing shares need a v1.7.0 server.
        if (uuid != null && onShare != null && isServerFeatureSupported(
                ServerFeature.SHARE_GRANTS
            )
        ) {
            HorizontalDivider()
            OutlinedButton(
                onClick = { onShare(uuid) },
                modifier = Modifier.fillMaxWidth().buttonFocusRing()
            ) {
                Text(stringResource(R.string.shares_standing_action_note))
            }
        }
    }
}
