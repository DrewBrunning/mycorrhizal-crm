package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.DropdownOption
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.LabelledDropdown
import com.mycorrhizal.crm.ui.components.SavedDataBanner
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.icons.MdiLinkIcons

/**
 * Issue #3876: Settings > Contacts & fields > Link types. The server registry can be read from
 * the offline mirror, in which case editing is disabled and the shared saved-data banner says so.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkTypesScreen(onBack: () -> Unit, viewModel: LinkTypesViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LinkTypesScreenContent(
        uiState = state,
        onBack = onBack,
        onRetry = viewModel::load,
        onAdd = viewModel::openAdd,
        onEdit = viewModel::openEdit,
        onDelete = viewModel::delete,
        onMove = viewModel::move,
        onDismissEditor = viewModel::closeEditor,
        onNameChange = viewModel::onNameChange,
        onProtocolChange = viewModel::onProtocolChange,
        onCategoryChange = viewModel::onCategoryChange,
        onIconChange = viewModel::onIconChange,
        onSave = viewModel::save,
        onErrorShown = viewModel::onErrorShown
    )
}

/** Stateless content, split out so the list and dialogs are testable and goldenable. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkTypesScreenContent(
    uiState: LinkTypesUiState,
    onBack: () -> Unit = {},
    onRetry: () -> Unit = {},
    onAdd: () -> Unit = {},
    onEdit: (LinkFieldType) -> Unit = {},
    onDelete: (String) -> Unit = {},
    onMove: (String, Int) -> Unit = { _, _ -> },
    onDismissEditor: () -> Unit = {},
    onNameChange: (String) -> Unit = {},
    onProtocolChange: (String) -> Unit = {},
    onCategoryChange: (String) -> Unit = {},
    onIconChange: (String) -> Unit = {},
    onSave: () -> Unit = {},
    onErrorShown: () -> Unit = {}
) {
    var deleteTarget by remember { mutableStateOf<LinkFieldType?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp).focusRing(shape = CircleShape)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.settings_link_types_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = onAdd, enabled = uiState.canEdit) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.settings_link_types_add)
                )
            }
        }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (uiState.showingSavedData) {
                SavedDataBanner(onRetry = onRetry)
            }
            val actionError = uiState.error?.takeIf { uiState.types.isNotEmpty() }
            if (actionError != null) {
                LinkTypesActionError(actionError, onRetry = onRetry, onDismiss = onErrorShown)
            }
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                val loadError = uiState.error
                when {
                    uiState.isLoading && uiState.types.isEmpty() -> LoadingIndicator()

                    uiState.types.isEmpty() && loadError != null ->
                        ErrorState(error = loadError, onRetry = onRetry)

                    uiState.types.isEmpty() -> EmptyState(
                        title = stringResource(R.string.settings_link_types_empty)
                    )

                    else -> LinkTypesList(
                        uiState = uiState,
                        onEdit = onEdit,
                        onDelete = { deleteTarget = it },
                        onMove = onMove
                    )
                }
            }
        }
    }

    uiState.editor?.let { editor ->
        LinkTypeEditorDialog(
            editor = editor,
            onDismiss = onDismissEditor,
            onNameChange = onNameChange,
            onProtocolChange = onProtocolChange,
            onCategoryChange = onCategoryChange,
            onIconChange = onIconChange,
            onSave = onSave
        )
    }

    deleteTarget?.let { target ->
        DeleteLinkTypeDialog(
            type = target,
            onDismiss = { deleteTarget = null },
            onConfirm = {
                deleteTarget = null
                onDelete(target.id)
            }
        )
    }
}

@Composable
private fun LoadingIndicator() {
    val label = stringResource(R.string.a11y_state_loading)
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            modifier = Modifier.semantics {
                contentDescription = label
                liveRegion = LiveRegionMode.Polite
            }
        )
    }
}

@Composable
private fun LinkTypesActionError(error: ApiError, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = error.localizedMessage(),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 8.dp)
                .semantics { liveRegion = LiveRegionMode.Assertive }
        )
        TextButton(onClick = onRetry, modifier = Modifier.buttonFocusRing()) {
            Text(stringResource(R.string.action_retry))
        }
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(48.dp).focusRing(shape = CircleShape)
        ) {
            Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.action_close))
        }
    }
}

@Composable
private fun LinkTypesList(
    uiState: LinkTypesUiState,
    onEdit: (LinkFieldType) -> Unit,
    onDelete: (LinkFieldType) -> Unit,
    onMove: (String, Int) -> Unit
) {
    val groups = groupedLinkTypes(uiState.types)
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = FabListContentPadding
    ) {
        groups.forEach { (category, rows) ->
            item(key = "category-$category") {
                Text(
                    text = categoryLabel(category),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)
                        .semantics { heading() }
                )
            }
            rows.forEachIndexed { index, type ->
                item(key = type.id) {
                    LinkTypeRow(
                        type = type,
                        enabled = uiState.canEdit,
                        canMoveUp = index > 0 && !uiState.isReordering,
                        canMoveDown = index < rows.lastIndex && !uiState.isReordering,
                        canDelete = !uiState.isReordering,
                        onMoveUp = { onMove(type.id, -1) },
                        onMoveDown = { onMove(type.id, 1) },
                        onEdit = { onEdit(type) },
                        onDelete = { onDelete(type) }
                    )
                }
            }
        }
    }
}

@Composable
private fun categoryLabel(category: String): String = when (category) {
    "messaging" -> stringResource(R.string.settings_link_types_category_messaging)
    "social" -> stringResource(R.string.settings_link_types_category_social)
    "other" -> stringResource(R.string.settings_link_types_category_other)
    else -> category
}

@Composable
private fun LinkTypeRow(
    type: LinkFieldType,
    enabled: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    canDelete: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = MdiLinkIcons.vectorFor(type.icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp).size(24.dp)
        )
        Column(modifier = Modifier.padding(start = 12.dp).weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = type.name,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (type.isDefault) {
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        shape = RoundedCornerShape(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_link_types_default),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Text(
                text = type.protocol.takeIf { it.isNotBlank() }
                    ?: stringResource(R.string.settings_link_types_no_template),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onMoveUp,
                    enabled = enabled && canMoveUp,
                    modifier = Modifier.size(48.dp).focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.Outlined.ArrowUpward,
                        contentDescription = stringResource(
                            R.string.settings_link_types_move_up,
                            type.name
                        )
                    )
                }
                IconButton(
                    onClick = onMoveDown,
                    enabled = enabled && canMoveDown,
                    modifier = Modifier.size(48.dp).focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.Outlined.ArrowDownward,
                        contentDescription = stringResource(
                            R.string.settings_link_types_move_down,
                            type.name
                        )
                    )
                }
                IconButton(
                    onClick = onEdit,
                    enabled = enabled,
                    modifier = Modifier.size(48.dp).focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.Outlined.Edit,
                        contentDescription = stringResource(
                            R.string.settings_link_types_edit,
                            type.name
                        )
                    )
                }
                IconButton(
                    onClick = onDelete,
                    enabled = enabled && canDelete,
                    modifier = Modifier.size(48.dp).focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.Outlined.Delete,
                        contentDescription = stringResource(
                            R.string.settings_link_types_delete,
                            type.name
                        ),
                        tint = if (enabled && canDelete) {
                            MaterialTheme.colorScheme.error
                        } else {
                            LocalContentColor.current
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkTypeEditorDialog(
    editor: LinkTypeEditorState,
    onDismiss: () -> Unit,
    onNameChange: (String) -> Unit,
    onProtocolChange: (String) -> Unit,
    onCategoryChange: (String) -> Unit,
    onIconChange: (String) -> Unit,
    onSave: () -> Unit
) {
    val defaultIconLabel = stringResource(R.string.settings_link_types_icon_default)
    val legacyIcon = editor.icon.takeIf { it.isNotEmpty() && !MdiLinkIcons.isKnown(it) }
    val iconValueText = when {
        editor.icon.isEmpty() -> defaultIconLabel
        MdiLinkIcons.isKnown(editor.icon) -> editor.icon
        else -> stringResource(R.string.settings_link_types_icon_legacy, editor.icon)
    }
    val iconOptions = buildList {
        legacyIcon?.let { legacy ->
            add(
                DropdownOption(
                    value = legacy,
                    label = stringResource(R.string.settings_link_types_icon_legacy, legacy),
                    leadingIcon = MdiLinkIcons.vectorFor(legacy)
                )
            )
        }
        add(
            DropdownOption(
                value = "",
                label = defaultIconLabel,
                leadingIcon = MdiLinkIcons.vectorFor(null)
            )
        )
        MdiLinkIcons.names.forEach { name ->
            add(
                DropdownOption(
                    value = name,
                    label = name,
                    leadingIcon = MdiLinkIcons.vectorFor(name)
                )
            )
        }
    }
    val categoryOptions = listOf(
        DropdownOption(
            "messaging",
            stringResource(R.string.settings_link_types_category_messaging)
        ),
        DropdownOption("social", stringResource(R.string.settings_link_types_category_social)),
        DropdownOption("other", stringResource(R.string.settings_link_types_category_other))
    )
    val categoryValueText = categoryOptions
        .firstOrNull { it.value == editor.category }
        ?.label
        ?: editor.category
    val templateErrorText = when (editor.templateError) {
        LinkTemplateError.MISSING_PLACEHOLDER ->
            stringResource(R.string.settings_link_types_error_missing_placeholder)

        LinkTemplateError.UNSAFE -> stringResource(R.string.settings_link_types_error_unsafe)

        null -> null
    }
    val templateHelper = stringResource(R.string.settings_link_types_protocol_help)

    AlertDialog(
        onDismissRequest = { if (!editor.isSaving) onDismiss() },
        title = {
            Text(
                stringResource(
                    if (editor.isEditing) {
                        R.string.settings_link_types_edit_title
                    } else {
                        R.string.settings_link_types_add
                    }
                )
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                editor.saveError?.let { error ->
                    val message = error.localizedMessage()
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }
                ThemedOutlinedTextField(
                    value = editor.name,
                    onValueChange = onNameChange,
                    label = { Text(stringResource(R.string.settings_link_types_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ThemedOutlinedTextField(
                    value = editor.protocol,
                    onValueChange = onProtocolChange,
                    label = { Text(stringResource(R.string.settings_link_types_protocol)) },
                    supportingText = { Text(templateErrorText ?: templateHelper) },
                    isError = editor.templateError != null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                LabelledDropdown(
                    label = stringResource(R.string.settings_link_types_category),
                    valueText = categoryValueText,
                    options = categoryOptions,
                    onSelect = onCategoryChange
                )
                LabelledDropdown(
                    label = stringResource(R.string.settings_link_types_icon),
                    valueText = iconValueText,
                    options = iconOptions,
                    onSelect = onIconChange
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onSave,
                enabled = editor.name.isNotBlank() && !editor.isSaving,
                modifier = Modifier.buttonFocusRing()
            ) {
                if (editor.isSaving) {
                    val savingLabel = stringResource(R.string.a11y_state_saving)
                    CircularProgressIndicator(
                        modifier = Modifier
                            .size(18.dp)
                            .semantics { contentDescription = savingLabel },
                        strokeWidth = 2.dp
                    )
                } else {
                    Text(stringResource(R.string.action_save))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !editor.isSaving,
                modifier = Modifier.buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun DeleteLinkTypeDialog(
    type: LinkFieldType,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_link_types_delete_title)) },
        text = {
            Text(stringResource(R.string.settings_link_types_delete_message, type.name))
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.action_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
