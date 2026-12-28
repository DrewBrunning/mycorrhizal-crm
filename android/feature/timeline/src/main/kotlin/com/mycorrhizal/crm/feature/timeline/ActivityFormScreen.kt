package com.mycorrhizal.crm.feature.timeline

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.util.ActivityDateRange
import com.mycorrhizal.crm.model.util.DateFieldMode
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DateField
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.WriteConflictDialog
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityFormScreen(
    onSaved: () -> Unit,
    onBack: () -> Unit,
    // Issue #2518: opens the standing-share screen for the saved activity (given its uuid).
    onShare: ((String) -> Unit)? = null,
    viewModel: ActivityFormViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnSaved = rememberUpdatedState(onSaved)
    val currentOnBack = rememberUpdatedState(onBack)
    val context = LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(10)
    ) { uris ->
        val picked = uris.mapNotNull { uri ->
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            if (bytes == null) {
                null
            } else {
                PendingActivityImage(
                    fileName = "photo.jpg",
                    mimeType = context.contentResolver.getType(uri) ?: "image/jpeg",
                    bytes = bytes
                )
            }
        }
        viewModel.addImages(picked)
    }

    LaunchedEffect(events) {
        when (events) {
            ActivityFormEvent.Saved -> {
                viewModel.onSaveShown()
                currentOnSaved.value()
            }

            ActivityFormEvent.Queued -> {
                viewModel.onSaveShown()
                // The application context: the toast outlives the closing form.
                Toast.makeText(
                    context.applicationContext,
                    R.string.unsent_saved_on_phone,
                    Toast.LENGTH_LONG
                ).show()
                currentOnSaved.value()
            }

            ActivityFormEvent.Gone -> {
                viewModel.onSaveShown()
                currentOnBack.value()
            }

            null -> Unit
        }
    }

    FormScaffold(
        title = if (state.isExisting) {
            stringResource(
                R.string.activity_edit_screen_title
            )
        } else {
            stringResource(R.string.activity_new_screen_title)
        },
        // After a partial save the activity exists, so leaving goes the saved way (the list
        // reloads) and only the photos still queued are lost.
        onBack = if (state.createdId != null) onSaved else onBack,
        saveLabel = if (state.isExisting) {
            stringResource(
                R.string.activity_save
            )
        } else {
            stringResource(R.string.activity_create)
        },
        isSaving = state.isSaving,
        onSave = viewModel::save,
        snackbarHostState = snackbarHostState,
        isDirty = state.createdId != null || state.isDirty,
        entityLabel = stringResource(R.string.entity_activity),
        discardMessage = state.createdId?.let {
            stringResource(
                R.string.activity_discard_photos_body
            )
        },
        showSaveBar = true
    ) { padding ->
        ActivityFormContent(
            state = state,
            onTitleChange = viewModel::onTitleChange,
            onTypeChange = viewModel::onTypeChange,
            onDateChange = viewModel::onDateChange,
            onEndDateChange = viewModel::onEndDateChange,
            onDescriptionChange = viewModel::onDescriptionChange,
            onLocationChange = viewModel::onLocationChange,
            onContactSearchChange = viewModel::searchContacts,
            onAddParticipant = viewModel::onAddParticipant,
            onRemoveParticipant = viewModel::onRemoveParticipant,
            onAddImages = {
                imagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onDeleteImage = viewModel::deleteImage,
            onSetImageSensitivity = viewModel::setImageSensitivity,
            onShare = onShare,
            modifier = Modifier.padding(padding)
        )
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
fun ActivityFormContent(
    state: ActivityFormState,
    onTitleChange: (String) -> Unit,
    onTypeChange: (String) -> Unit,
    onDateChange: (String) -> Unit,
    onEndDateChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onLocationChange: (String) -> Unit,
    onContactSearchChange: (String) -> Unit,
    onAddParticipant: (ContactSummary) -> Unit,
    onRemoveParticipant: (Int) -> Unit,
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
                text = stringResource(R.string.activity_photos_not_uploaded),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        ThemedOutlinedTextField(
            value = state.title,
            onValueChange = onTitleChange,
            label = { Text(stringResource(R.string.activity_title)) },
            enabled = editable,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = state.type,
            onValueChange = onTypeChange,
            label = { Text(stringResource(R.string.activity_type)) },
            enabled = editable,
            placeholder = { Text(stringResource(R.string.activity_type_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        DateField(
            value = state.date,
            onValueChange = onDateChange,
            label = stringResource(R.string.activity_date),
            mode = DateFieldMode.DATE_TIME,
            testTag = "activity-date",
            enabled = editable,
            modifier = Modifier.fillMaxWidth()
        )
        // Issue #2006: optional last day of a multi-day activity. A calendar day (no time), its
        // minimum is the start day, and clearing it makes the activity single-day again.
        DateField(
            value = state.endDate,
            onValueChange = onEndDateChange,
            label = stringResource(R.string.activity_end_date),
            mode = DateFieldMode.DATE_UTC_MIDNIGHT,
            allowClear = true,
            selectableFrom = ActivityDateRange.startDay(state.date),
            errorText = if (state.endDateError) {
                stringResource(R.string.activity_end_before_start)
            } else {
                null
            },
            testTag = "activity-end-date",
            enabled = editable,
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = state.location,
            onValueChange = onLocationChange,
            label = { Text(stringResource(R.string.activity_location)) },
            enabled = editable,
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        ThemedOutlinedTextField(
            value = state.description,
            onValueChange = onDescriptionChange,
            label = { Text(stringResource(R.string.activity_description)) },
            enabled = editable,
            minLines = 3,
            modifier = Modifier.fillMaxWidth()
        )

        // M19: multi-contact picker. An activity may span several contacts;
        // the participants are chips (removable), and the debounced search
        // adds more. This is what fixes "silently can't have more than one
        // participant".
        HorizontalDivider()
        Text(
            text = stringResource(R.string.activity_participants),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            state.participants.forEach { participant ->
                InputChip(
                    selected = false,
                    onClick = { onRemoveParticipant(participant.id) },
                    enabled = editable,
                    label = { Text(participant.displayName) },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(
                                R.string.activity_remove_participant
                            ),
                            modifier = Modifier.size(InputChipDefaults.IconSize)
                        )
                    },
                    modifier = Modifier.focusRing()
                )
            }
        }
        ContactSearchField(
            query = state.contactSearchQuery,
            results = state.contactSearchResults,
            loading = state.contactSearchLoading,
            onQueryChange = onContactSearchChange,
            onPick = onAddParticipant,
            labelRes = R.string.activity_search_contact,
            enabled = editable
        )

        // ADR 0052: an unsent activity takes no photos.
        if (state.queuedId == null) {
            HorizontalDivider()
            Text(
                text = stringResource(R.string.activity_images_add),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            ActivityImageSection(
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

        // Issue #2518: a standing, read-only share of this activity (ADR 0042).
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
                Text(stringResource(R.string.shares_standing_title_activity))
            }
        }
    }
}
