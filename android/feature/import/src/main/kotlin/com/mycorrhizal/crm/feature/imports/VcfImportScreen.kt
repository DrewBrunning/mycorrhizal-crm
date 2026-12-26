package com.mycorrhizal.crm.feature.imports

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.ImportDiagnostic
import com.mycorrhizal.crm.model.network.ImportRowEdit
import com.mycorrhizal.crm.model.network.ImportRowPreview
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.importStepSemantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * M9 item 4: VCF-file import — pick a `.vcf` file, review the preview rows (each editable
 * skip/add/update, forced to skip when it has validation errors), confirm. Mirrors the VCF branch
 * of web's `ImportContactsDialog.tsx`, condensed (no column-mapping step — VCF skips that there
 * too). Overrides the M8 sign-off's CSV/VCF-file-import exclusion for the VCF-only path, per an
 * explicit decision on this ticket (CSV file import remains excluded).
 */
@Composable
fun VcfImportScreen(
    onBack: () -> Unit,
    onDone: () -> Unit,
    viewModel: VcfImportViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val customFieldActions = remember(viewModel) { object : CustomFieldActions by viewModel {} }
    VcfImportScreenContent(
        uiState = state,
        onBack = onBack,
        onDone = onDone,
        onFilePicked = viewModel::onFilePicked,
        onFileTooLarge = viewModel::onFileTooLarge,
        onRowActionChange = viewModel::setRowAction,
        onResolveAll = viewModel::resolveAll,
        customFieldActions = customFieldActions,
        onRowEditSave = viewModel::saveRowEdit,
        onConfirm = viewModel::confirm,
        onErrorShown = viewModel::onErrorShown
    )
}

/**
 * Stateless screen content, split out from [VcfImportScreen] so it's directly testable without a
 * Hilt-backed ViewModel (mirrors `ContactListScreenContent`'s split in `ContactListScreen.kt`).
 * File picking itself ([onFilePicked] takes the already-read bytes) stays in [VcfImportScreen]
 * since it needs a real `ContentResolver`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VcfImportScreenContent(
    uiState: VcfImportUiState,
    modifier: Modifier = Modifier,
    onBack: () -> Unit = {},
    onDone: () -> Unit = {},
    onFilePicked: (String, ByteArray) -> Unit = { _, _ -> },
    onFileTooLarge: () -> Unit = {},
    onRowActionChange: (Int, String) -> Unit = { _, _ -> },
    onResolveAll: () -> Unit = {},
    customFieldActions: CustomFieldActions = NoCustomFieldActions,
    onRowEditSave: (ImportRowEdit) -> Unit = {},
    onConfirm: () -> Unit = {},
    onErrorShown: () -> Unit = {}
) {
    val errorMessage = uiState.errorRes?.let {
        stringResource(
            it
        )
    } ?: uiState.error?.localizedMessage()
    val stepOrder = if (uiState.customFieldCandidates.isEmpty()) {
        listOf(VcfImportStep.PICK, VcfImportStep.PREVIEW, VcfImportStep.RESULT)
    } else {
        VcfImportStep.entries
    }
    val stepIndex = stepOrder.indexOf(uiState.step).coerceAtLeast(0)
    val inlinePickError = uiState.step == VcfImportStep.PICK && uiState.preview == null
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)
    val scope = rememberCoroutineScope()

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val resolver = context.contentResolver
            // Probe the provider's declared size BEFORE reading anything. The picker is
            // launched with "*/*" (vCard MIME types are unreliable across providers), so the
            // user can pick a multi-gigabyte video — reading that into a ByteArray to then
            // reject it on size would OOM the app before the guard ever ran. Providers may
            // report no size at all, so VcfImportViewModel keeps its own post-read check as
            // the backstop for that case.
            val meta = withContext(Dispatchers.IO) { queryFileMeta(resolver, uri) }
            if (meta.size != null && meta.size > VcfImportViewModel.MAX_VCF_SIZE_BYTES) {
                onFileTooLarge()
                return@launch
            }
            val bytes = withContext(Dispatchers.IO) { readPickedBytes(resolver, uri) }
            onFilePicked(meta.name, bytes)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.focusRing(shape = CircleShape)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.import_vcf_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .importStepSemantics(stepIndex, stepOrder.size)
                .testTag("import-step-progress")
        ) {
            when {
                uiState.isLoading -> LoadingSkeleton(
                    modifier = Modifier.testTag("vcf-import-loading")
                )

                uiState.step == VcfImportStep.PICK -> PickStep(
                    onPick = { filePicker.launch("*/*") },
                    error = errorMessage
                )

                uiState.step == VcfImportStep.CUSTOM_FIELDS -> CustomFieldsStep(
                    candidates = uiState.customFieldCandidates,
                    definitions = uiState.fieldDefinitions,
                    mappings = uiState.fieldMappings,
                    canContinue = uiState.canContinueFromCustomFields,
                    actions = customFieldActions
                )

                uiState.step == VcfImportStep.PREVIEW && uiState.preview != null ->
                    PreviewStep(
                        rows = uiState.preview.rows,
                        rowActions = uiState.rowActions,
                        rowEdits = uiState.rowEdits,
                        onRowActionChange = onRowActionChange,
                        onResolveAll = onResolveAll,
                        onRowEditSave = onRowEditSave,
                        onConfirm = onConfirm,
                        fileDiagnostics = uiState.preview.fileDiagnostics
                    )

                uiState.step == VcfImportStep.RESULT && uiState.result != null ->
                    ImportResultReport(result = uiState.result, onDone = onDone)

                else -> EmptyState(title = stringResource(R.string.import_vcf_error_invalid_file))
            }
        }
    }

    // #2943: on the pick step a rejected file stays under the picker (until another file is
    // picked, which clears it) instead of a 4-second snackbar; elsewhere it stays a snackbar.
    if (errorMessage != null && !inlinePickError) {
        LaunchedEffect(errorMessage) {
            snackbarHostState.showErrorSnackbar(errorMessage)
            currentOnErrorShown.value()
        }
    }
}

@Composable
private fun PickStep(onPick: () -> Unit, error: String?) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxSize().padding(24.dp)
    ) {
        Icon(
            Icons.Outlined.CloudUpload,
            contentDescription = null,
            modifier = Modifier.padding(top = 48.dp)
        )
        Text(
            text = stringResource(R.string.import_vcf_pick_hint),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(vertical = 16.dp)
        )
        Button(onClick = onPick, modifier = Modifier.buttonFocusRing()) {
            Text(stringResource(R.string.import_vcf_pick))
        }
        PickError(error)
    }
}

@Composable
private fun PreviewStep(
    rows: List<ImportRowPreview>,
    rowActions: Map<Int, String>,
    rowEdits: Map<Int, ImportRowEdit>,
    onRowActionChange: (Int, String) -> Unit,
    onResolveAll: () -> Unit,
    onRowEditSave: (ImportRowEdit) -> Unit,
    onConfirm: () -> Unit,
    fileDiagnostics: List<ImportDiagnostic>
) {
    ImportReviewStep(
        rows = rows,
        rowActions = rowActions,
        onRowActionChange = onRowActionChange,
        onResolveAll = onResolveAll,
        onConfirm = onConfirm,
        rowEdits = rowEdits,
        onRowEditSave = onRowEditSave,
        fileDiagnostics = fileDiagnostics
    )
}

internal data class PickedFileMeta(val name: String, val size: Long?)

/**
 * Cheap metadata probe — reads only the provider's cursor, never the file contents, so an
 * oversized pick can be rejected without allocating it. `size` is null when the provider omits
 * the column or reports it as null, which some do.
 */
internal fun queryFileMeta(
    resolver: ContentResolver,
    uri: Uri,
    defaultName: String = "import.vcf"
): PickedFileMeta {
    var name = defaultName
    var size: Long? = null
    resolver.query(uri, null, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIndex >= 0) cursor.getString(nameIndex)?.let { name = it }
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
        }
    }
    return PickedFileMeta(name, size)
}

/** Reads the picked file's bytes off the main thread. Only called once the size probe passes. */
internal fun readPickedBytes(resolver: ContentResolver, uri: Uri): ByteArray =
    resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)

/** The inert default for previews and tests that do not drive the custom fields step. */
internal object NoCustomFieldActions : CustomFieldActions {
    override fun setFieldMappingAction(propertyName: String, action: String) = Unit

    override fun setFieldMappingDefinition(propertyName: String, definitionId: String) = Unit

    override fun setFieldMappingLabel(propertyName: String, label: String) = Unit

    override fun setFieldMappingType(propertyName: String, type: String) = Unit

    override fun continueFromCustomFields() = Unit
}
