package com.mycorrhizal.crm.feature.occasions

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.model.network.OccasionObligation
import com.mycorrhizal.crm.model.network.OccasionObligationKinds
import com.mycorrhizal.crm.model.registry.OccasionSensitivity
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.DropdownOption
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.FormScaffold
import com.mycorrhizal.crm.ui.components.LabelledDropdown
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ScreenTitle
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import java.time.LocalDate
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * A contact's standing occasion obligations (docs/adrs/0024-occasions.md, issue #2521): the
 * recurring card/gift/invite rules that create their own reminders. Reached from the contact
 * page's "Occasions" drill-down, like preferences and gifts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactOccasionsScreen(
    onBack: () -> Unit,
    viewModel: ContactOccasionsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var showForm by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<OccasionObligation?>(null) }
    val editing = editingId?.let { id -> state.items.firstOrNull { it.id == id } }
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnErrorShown = rememberUpdatedState(viewModel::onErrorShown)
    // A rejected anchor date is shown on its own Month/Day field (inside the form), not as a toast.
    val anchorError = state.error?.takeIf { it.anchorDateField() != null }
    val loadError = state.loadError
    val errorMessage = state.errorRes?.let { stringResource(it) }
        ?: state.error?.takeIf { anchorError == null }?.localizedMessage()

    // A successful save returns to the list; a rejected one keeps the form open with its input.
    LaunchedEffect(state.saved) {
        if (state.saved) {
            showForm = false
            editingId = null
            viewModel.onSavedHandled()
        }
    }
    // #2943: while the form is open a save error is inline text in the form (kept until an edit
    // or the next Create); only list-level errors (a failed delete) use the snackbar.
    if (!showForm) {
        errorMessage?.let { message ->
            LaunchedEffect(message) {
                snackbarHostState.showErrorSnackbar(message)
                currentOnErrorShown.value()
            }
        }
    }

    // Issue #2612: the form is state on this screen, not a nav destination, so system back would
    // otherwise leave the whole screen. Registered before the form so the form's own
    // unsaved-changes guard (FormScaffold's BackHandler, enabled only when dirty) takes priority.
    BackHandler(enabled = showForm) {
        showForm = false
        editingId = null
    }

    if (showForm) {
        OccasionObligationForm(
            initial = editing,
            isSaving = state.isSaving,
            snackbarHostState = snackbarHostState,
            serverAnchorError = anchorError,
            saveError = errorMessage,
            onAnchorEdited = viewModel::onErrorShown,
            onSave = { form -> viewModel.save(editing, form) },
            onBack = {
                showForm = false
                editingId = null
            }
        )
        return
    }

    Scaffold(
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
                title = { ScreenTitle(text = stringResource(R.string.contact_occasions)) },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = { showForm = true }) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.occasion_ob_add)
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        RefreshableContent(
            isRefreshing = state.isLoading && state.items.isNotEmpty(),
            onRefresh = viewModel::load,
            modifier = Modifier.fillMaxSize().padding(padding)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("occasion-ob-list"),
                contentPadding = FabListContentPadding
            ) {
                when {
                    state.isLoading && state.items.isEmpty() -> item { LoadingSkeleton() }

                    // Issue #2629: a failed contact fetch is the real error with Retry.
                    loadError != null -> item {
                        ErrorState(error = loadError, onRetry = viewModel::load)
                    }

                    state.items.isEmpty() && errorMessage == null -> item {
                        EmptyState(
                            title = stringResource(R.string.occasion_ob_empty),
                            body = stringResource(R.string.occasion_ob_empty_body),
                            actionLabel = stringResource(R.string.occasion_ob_add),
                            onAction = { showForm = true }
                        )
                    }

                    else -> items(state.items, key = { it.id }) { obligation ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRing(placement = FocusRingPlacement.Inside)
                                .clickable {
                                    editingId = obligation.id
                                    showForm = true
                                }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OccasionObligationRow(
                                obligation,
                                modifier = Modifier.weight(1f)
                            )
                            AccessibleIconButton(
                                onClick = {
                                    editingId = obligation.id
                                    showForm = true
                                }
                            ) {
                                Icon(
                                    Icons.Outlined.Edit,
                                    contentDescription = stringResource(
                                        R.string.entities_edit_named,
                                        obligation.label
                                    )
                                )
                            }
                            AccessibleIconButton(
                                onClick = { pendingDelete = obligation },
                                enabled = state.deletingId != obligation.id
                            ) {
                                Icon(
                                    Icons.Outlined.Delete,
                                    contentDescription = stringResource(
                                        R.string.entities_delete_named,
                                        obligation.label
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.occasion_ob_delete_title)) },
            text = { Text(stringResource(R.string.occasions_delete_confirm, target.label)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.delete(target.id)
                        pendingDelete = null
                    },
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDelete = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

/**
 * One obligation: kind chip, annual date and lead time on the first line, then the label and any
 * notes — web's `OccasionObligationList` row. `internal` so tests can drive it directly.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OccasionObligationRow(obligation: OccasionObligation, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        FlowRow(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = obligationKindText(obligation.kind),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            // A row saved before dates were required has none, so it can never remind.
            Text(
                anchorText(obligation, LocalConfiguration.current.locales[0])
                    ?: stringResource(R.string.occasion_ob_no_date),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (obligation.leadTimeDays > 0) {
                Text(
                    pluralStringResource(
                        R.plurals.occasion_ob_lead_time_display,
                        obligation.leadTimeDays,
                        obligation.leadTimeDays
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (!obligation.active) {
                Badge(stringResource(R.string.occasion_ob_inactive))
            }
            if (obligation.sensitivity != OccasionSensitivity.NORMAL) {
                Badge(stringResource(sensitivityLabelRes(obligation.sensitivity)))
            }
        }
        Text(text = obligation.label, style = MaterialTheme.typography.bodyLarge)
        obligation.notes?.takeIf { it.isNotBlank() }?.let { notes ->
            Text(
                text = notes,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun Badge(text: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(4.dp)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

/**
 * The anchor date with the month spelled out, ordered and punctuated by the
 * locale ("December 25", "25 de diciembre", "25 décembre"); null without an
 * anchor. Issue #2920, Android parity with the web's #2914 fix: this used to
 * hardcode the English "<month> <day>" order in every language.
 */
internal fun anchorText(obligation: OccasionObligation, locale: Locale): String? {
    val month = obligation.anchorMonth
    val day = obligation.anchorDay
    if (month == null || day == null) return null
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMMd")
    // 2000 is a leap year, so a Feb 29 anchor formats too.
    return DateTimeFormatter.ofPattern(pattern, locale).format(LocalDate.of(2000, month, day))
}

internal fun monthName(month: Int): String =
    Month.of(month).getDisplayName(TextStyle.FULL_STANDALONE, Locale.getDefault())

@Composable
private fun obligationKindText(kind: String): String = when (kind) {
    OccasionObligationKinds.CARD -> stringResource(R.string.occasion_ob_kind_card)
    OccasionObligationKinds.GIFT -> stringResource(R.string.occasion_ob_kind_gift)
    OccasionObligationKinds.INVITE -> stringResource(R.string.occasion_ob_kind_invite)
    else -> kind
}

/** The token for [input] when it is a known kind's [labels] entry; otherwise [input] verbatim. */
internal fun kindFromInput(input: String, labels: Map<String, String>): String =
    labels.entries.firstOrNull { it.value == input }?.key ?: input

@androidx.annotation.StringRes
private fun sensitivityLabelRes(sensitivity: String): Int = when (sensitivity) {
    OccasionSensitivity.PRIVATE -> R.string.occasions_sensitivity_private
    OccasionSensitivity.SECRET -> R.string.occasions_sensitivity_secret
    else -> R.string.occasions_sensitivity_normal
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OccasionObligationForm(
    initial: OccasionObligation?,
    isSaving: Boolean,
    snackbarHostState: SnackbarHostState,
    serverAnchorError: ApiError?,
    saveError: String?,
    onAnchorEdited: () -> Unit,
    onSave: (OccasionObligationFormData) -> Unit,
    onBack: () -> Unit
) {
    val isEditing = initial != null
    var kind by rememberSaveable(initial?.id) {
        mutableStateOf(initial?.kind ?: OccasionObligationKinds.CARD)
    }
    var label by rememberSaveable(initial?.id) { mutableStateOf(initial?.label ?: "") }
    var month by rememberSaveable(initial?.id) { mutableStateOf(initial?.anchorMonth) }
    var day by rememberSaveable(initial?.id) { mutableStateOf(initial?.anchorDay) }
    var leadTime by rememberSaveable(initial?.id) {
        mutableStateOf((initial?.leadTimeDays ?: 0).toString())
    }
    var active by rememberSaveable(initial?.id) { mutableStateOf(initial?.active ?: true) }
    var sensitivity by rememberSaveable(initial?.id) {
        mutableStateOf(initial?.sensitivity ?: OccasionSensitivity.NORMAL)
    }
    var notes by rememberSaveable(initial?.id) { mutableStateOf(initial?.notes ?: "") }
    // Issue #2648: nothing is flagged until the user has left the label empty or tried to submit.
    var attempted by rememberSaveable(initial?.id) { mutableStateOf(false) }
    var labelTouched by rememberSaveable(initial?.id) { mutableStateOf(false) }
    var labelFocused by remember { mutableStateOf(false) }
    // The month whose length cleared the chosen day, so the Day field can say why it is empty.
    var dayClearedFor by rememberSaveable(initial?.id) { mutableStateOf<Int?>(null) }
    val formData = OccasionObligationFormData(
        kind = kind,
        label = label,
        anchorMonth = month,
        anchorDay = day,
        leadTimeText = leadTime,
        active = active,
        sensitivity = sensitivity,
        notes = notes
    )
    val errors = validateOccasionForm(formData, initial)
    // #2943: a save error stays until the user edits the form (or presses Create again).
    val dataAtError = remember(saveError) { formData }
    val currentOnEdited = rememberUpdatedState(onAnchorEdited)
    LaunchedEffect(formData) {
        if (saveError != null && formData != dataAtError) currentOnEdited.value()
    }
    val serverField = serverAnchorError?.anchorDateField()
    val serverText = serverAnchorError?.localizedMessage()
    val labelError = errors.label?.takeIf { attempted || labelTouched }
        ?.let { stringResource(it) }
    val monthError = errors.month?.takeIf { attempted }?.let { stringResource(it) }
        ?: serverText.takeIf { serverField == AnchorField.MONTH }
    val dayError = errors.day?.takeIf { attempted }?.let { stringResource(it) }
        ?: serverText.takeIf { serverField == AnchorField.DAY }
        ?: "".takeIf { (attempted && errors.dayFlagged) || serverField == AnchorField.MONTH }
    val leadTimeError = errors.leadTime?.takeIf { attempted }?.let { stringResource(it) }
    val isDirty = kind != (initial?.kind ?: OccasionObligationKinds.CARD) ||
        label != (initial?.label ?: "") ||
        month != initial?.anchorMonth ||
        day != initial?.anchorDay ||
        leadTime != (initial?.leadTimeDays ?: 0).toString() ||
        active != (initial?.active ?: true) ||
        sensitivity != (initial?.sensitivity ?: OccasionSensitivity.NORMAL) ||
        notes != (initial?.notes ?: "")

    FormScaffold(
        title = stringResource(
            if (isEditing) R.string.occasion_ob_edit_title else R.string.occasion_ob_create_title
        ),
        onBack = onBack,
        saveLabel = stringResource(if (isEditing) R.string.action_save else R.string.action_create),
        isSaving = isSaving,
        onSave = {
            attempted = true
            if (!errors.any) onSave(formData)
        },
        snackbarHostState = snackbarHostState,
        isDirty = isDirty,
        entityLabel = stringResource(R.string.entity_occasion)
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.occasion_ob_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // The stored token ("gift") is shown as its label; typing a label maps back to the
            // token, and any other text is a custom kind kept verbatim (issue #2626).
            val kindLabels = OccasionObligationKinds.ALL.associateWith { obligationKindText(it) }
            ThemedOutlinedTextField(
                value = kindLabels[kind] ?: kind,
                onValueChange = { kind = kindFromInput(it, kindLabels) },
                label = { Text(stringResource(R.string.occasion_ob_kind)) },
                supportingText = { Text(stringResource(R.string.occasion_ob_kind_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("occasion-ob-kind")
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OccasionObligationKinds.ALL.forEach { suggestion ->
                    SuggestionChip(
                        onClick = { kind = suggestion },
                        label = { Text(obligationKindText(suggestion)) },
                        modifier = Modifier.focusRing()
                    )
                }
            }
            ThemedOutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text(stringResource(R.string.occasion_ob_label)) },
                supportingText = {
                    Text(
                        labelError ?: stringResource(R.string.occasion_ob_label_hint)
                    )
                },
                isError = labelError != null,
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged {
                        if (labelFocused && !it.isFocused) labelTouched = true
                        labelFocused = it.isFocused
                    }
                    .testTag("occasion-ob-label")
            )
            val unset = stringResource(R.string.occasion_ob_anchor_unset)
            LabelledDropdown(
                label = stringResource(R.string.occasion_ob_anchor_month),
                valueText = month?.let { monthName(it) } ?: unset,
                options = listOf(DropdownOption<Int?>(null, unset)) +
                    (1..Month.entries.size).map { DropdownOption<Int?>(it, monthName(it)) },
                onSelect = { picked ->
                    month = picked
                    onAnchorEdited()
                    // The Day list follows the month: a day it no longer has is cleared, with
                    // a note on the Day field, rather than kept as an impossible date.
                    val chosen = day
                    if (chosen != null && chosen > daysInMonth(picked)) {
                        day = null
                        dayClearedFor = picked
                    } else {
                        dayClearedFor = null
                    }
                },
                errorText = monthError,
                modifier = Modifier.testTag("occasion-ob-month")
            )
            LabelledDropdown(
                label = stringResource(R.string.occasion_ob_anchor_day),
                valueText = day?.toString() ?: unset,
                // A stored day past the month's length (saved before the server checked) stays
                // listed so the field can show it and the user sees what to fix.
                options = listOf(DropdownOption<Int?>(null, unset)) +
                    (1..maxOf(daysInMonth(month), day ?: 0))
                        .map { DropdownOption<Int?>(it, it.toString()) },
                onSelect = {
                    day = it
                    dayClearedFor = null
                    onAnchorEdited()
                },
                errorText = dayError,
                helperText = dayClearedFor?.let {
                    pluralStringResource(
                        R.plurals.occasion_ob_day_cleared,
                        daysInMonth(it),
                        monthName(it),
                        daysInMonth(it)
                    )
                },
                modifier = Modifier.testTag("occasion-ob-day")
            )
            ThemedOutlinedTextField(
                value = leadTime,
                onValueChange = { leadTime = it },
                label = { Text(stringResource(R.string.occasion_ob_lead_time)) },
                supportingText = {
                    Text(leadTimeError ?: stringResource(R.string.occasion_ob_lead_time_hint))
                },
                isError = leadTimeError != null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth().testTag("occasion-ob-lead-time")
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // toggleable (not clickable + role) so TalkBack announces on/off.
                    .focusRing()
                    .toggleable(
                        value = active,
                        role = Role.Switch,
                        onValueChange = { active = it }
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.occasion_ob_active))
                Switch(
                    checked = active,
                    onCheckedChange = null,
                    modifier = Modifier.focusRing(shape = CircleShape)
                )
            }
            LabelledDropdown(
                label = stringResource(R.string.occasions_sensitivity),
                valueText = stringResource(sensitivityLabelRes(sensitivity)),
                options = OccasionSensitivity.ALL.map {
                    DropdownOption(it, stringResource(sensitivityLabelRes(it)))
                },
                onSelect = { sensitivity = it },
                modifier = Modifier.testTag("occasion-ob-sensitivity")
            )
            ThemedOutlinedTextField(
                value = notes,
                onValueChange = { notes = it },
                label = { Text(stringResource(R.string.occasions_notes)) },
                modifier = Modifier.fillMaxWidth().testTag("occasion-ob-notes")
            )
            saveError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.testTag("occasion-ob-save-error")
                        .semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
        }
    }
}
