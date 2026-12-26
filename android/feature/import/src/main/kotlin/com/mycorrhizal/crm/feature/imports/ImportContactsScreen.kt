package com.mycorrhizal.crm.feature.imports

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.importStepSemantics

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportContactsScreen(
    modifier: Modifier = Modifier,
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    onImported: () -> Unit = {},
    onImportVcf: () -> Unit = {},
    // Issue #834: CSV-file import + import history, sibling entry points to onImportVcf.
    onImportCsv: () -> Unit = {},
    onImportHistory: () -> Unit = {},
    // Issue #2013: connect to a running Meerkat over its API.
    onImportMeerkat: () -> Unit = {},
    // Issue #2525: connect to a Monica account over its API.
    onImportMonica: () -> Unit = {},
    viewModel: ImportContactsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val context = LocalContext.current

    fun hasContactsPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    // Issue #1750: nothing reads device contacts until READ_CONTACTS is held.
    var granted by remember { mutableStateOf(hasContactsPermission()) }
    // Set once the user has refused the system dialog and it will not show again.
    // Saveable so a rotation or a trip to the VCF/CSV screens does not flip the
    // button back to a Grant access that the OS would silently refuse.
    var permanentlyDenied by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        granted = isGranted
        if (isGranted) {
            permanentlyDenied = false
            viewModel.load()
        } else {
            permanentlyDenied = isPermanentlyDenied(
                shouldShowRationale = (context as? Activity)
                    ?.shouldShowRequestPermissionRationale(
                        Manifest.permission.READ_CONTACTS
                    ) == true
            )
        }
    }

    // Re-check the permission on every resume, so a grant in system settings
    // (the Open settings route) is reflected on return and loads the list. A
    // revoke there kills the process, so it arrives as a fresh screen. Only
    // load when nothing has loaded yet (or the last read was refused):
    // reloading on every resume would wipe the user's selection each time the
    // app is backgrounded or the screen is locked.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = hasContactsPermission()
                if (granted) {
                    permanentlyDenied = false
                    if (shouldLoadOnResume(viewModel.uiState.value)) viewModel.load()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val needsPermission = !granted || state.permissionRequired
    val stepOrder = ImportStep.entries
    val stepIndex = stepOrder.indexOf(state.step).coerceAtLeast(0)

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    onMenuClick?.let { onMenu ->
                        AccessibleIconButton(onClick = onMenu) {
                            Icon(
                                Icons.Outlined.Menu,
                                contentDescription = stringResource(R.string.cd_menu)
                            )
                        }
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.import_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    // Issue #834: web parity for the persisted import-run history (issue #651).
                    AccessibleIconButton(onClick = onImportHistory) {
                        Icon(
                            Icons.Outlined.History,
                            contentDescription = stringResource(R.string.import_history_entry)
                        )
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .importStepSemantics(stepIndex, stepOrder.size)
                .testTag("import-step-progress")
        ) {
            val preview = state.preview
            val result = state.result
            val showFileEntries = state.step == ImportStep.LIST && preview == null
            if (showFileEntries) {
                // M9 item 4 / issue #834: file-based imports. Issue #1750: always
                // reachable, independent of the contacts permission or whether the
                // device has any contacts to list.
                TextButton(
                    onClick = onImportVcf,
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = 16.dp,
                        vertical = 4.dp
                    ).buttonFocusRing()
                ) {
                    Icon(
                        Icons.Outlined.FileUpload,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Text(stringResource(R.string.import_vcf_entry))
                }
                TextButton(
                    onClick = onImportCsv,
                    modifier = Modifier.fillMaxWidth().padding(
                        horizontal = 16.dp,
                        vertical = 4.dp
                    ).buttonFocusRing()
                ) {
                    Icon(
                        Icons.Outlined.FileUpload,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Text(stringResource(R.string.import_csv_entry))
                }
                TextButton(
                    onClick = onImportMeerkat,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("import-meerkat-entry").buttonFocusRing()
                ) {
                    Icon(
                        Icons.Outlined.FileUpload,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Text(stringResource(R.string.meerkat_import_entry))
                }
                TextButton(
                    onClick = onImportMonica,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .testTag("import-monica-entry").buttonFocusRing()
                ) {
                    Icon(
                        Icons.Outlined.FileUpload,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Text(stringResource(R.string.monica_import_entry))
                }
            }
            when {
                state.step == ImportStep.LIST && needsPermission ->
                    ContactsPermissionRationale(
                        permanentlyDenied = permanentlyDenied,
                        onGrant = { permissionLauncher.launch(Manifest.permission.READ_CONTACTS) },
                        onOpenSettings = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    )

                state.isLoading -> LoadingSkeleton()

                state.step == ImportStep.REVIEW && preview != null ->
                    ImportReviewStep(
                        rows = preview.rows,
                        rowActions = state.rowActions,
                        onRowActionChange = viewModel::setRowAction,
                        onResolveAll = viewModel::resolveAll,
                        onConfirm = viewModel::confirmImport,
                        rowEdits = state.rowEdits,
                        onRowEditSave = viewModel::saveRowEdit,
                        fileDiagnostics = preview.fileDiagnostics
                    )

                state.step == ImportStep.RESULT && result != null ->
                    ImportResultReport(
                        result = result,
                        onDone = {
                            viewModel.startOver()
                            onImported()
                        }
                    )

                state.contacts.isEmpty() && state.error == null ->
                    EmptyState(title = stringResource(R.string.import_empty))

                state.contacts.isEmpty() && state.error != null -> {
                    Text(
                        text = state.error?.localizedMessage().orEmpty(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(24.dp)
                            .semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }

                else -> {
                    LazyColumn(modifier = Modifier.weight(1f)) {
                        items(state.contacts, key = { it.device.contactId }) { candidate ->
                            DeviceContactRow(
                                candidate = candidate,
                                checked = candidate.device.contactId in state.selected,
                                onToggle = { viewModel.toggle(candidate.device.contactId) }
                            )
                        }
                    }
                    Button(
                        onClick = { viewModel.submitSelected() },
                        enabled = state.selected.isNotEmpty() && !state.isImporting,
                        modifier = Modifier.fillMaxWidth().padding(16.dp).buttonFocusRing()
                    ) {
                        Text(
                            if (state.selected.isEmpty()) {
                                stringResource(R.string.import_button_none)
                            } else {
                                pluralStringResource(
                                    R.plurals.import_button,
                                    state.selected.size,
                                    state.selected.size,
                                    state.contacts.count { it.duplicateOf != null }
                                )
                            }
                        )
                    }
                }
            }
        }
    }

    state.error?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }
}

/** Issue #1750: with READ_CONTACTS held, a resume loads the device list only
 *  if it has never loaded or the last read was refused. */
internal fun shouldLoadOnResume(state: ImportUiState): Boolean =
    state.step == ImportStep.LIST && !state.isLoading && (!state.loaded || state.permissionRequired)

/** After a refused request, the OS will not show the dialog again exactly when
 *  it also says no rationale should be shown (the user ticked "don't ask again"). */
internal fun isPermanentlyDenied(shouldShowRationale: Boolean): Boolean = !shouldShowRationale

@Composable
private fun ContactsPermissionRationale(
    permanentlyDenied: Boolean,
    onGrant: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth().padding(24.dp)
    ) {
        Text(
            text = stringResource(R.string.import_permission_rationale),
            style = MaterialTheme.typography.bodyLarge
        )
        if (permanentlyDenied) {
            Button(
                onClick = onOpenSettings,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.import_permission_open_settings)) }
        } else {
            Button(
                onClick = onGrant,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.import_permission_grant)) }
        }
    }
}

@Composable
private fun DeviceContactRow(
    candidate: DeviceContactCandidate,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        // #214: a bare Checkbox has no text/contentDescription of its own —
        // it's independently screen-reader-focusable (nested clickable), so
        // it never picks up the row's Text on merge, and announced with no
        // name. Modifier.toggleable on the row merges the display name into
        // the checkbox's accessible name (the standard Material3
        // labeled-checkbox pattern); the inner Checkbox becomes decorative.
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .toggleable(value = checked, onValueChange = { onToggle() }, role = Role.Checkbox)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.focusRing())
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = candidate.device.displayName ?: stringResource(R.string.import_unnamed),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (candidate.duplicateOf != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(end = 4.dp)
                    )
                    Text(
                        text = stringResource(
                            R.string.import_duplicate,
                            candidate.duplicateOf.displayName
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
