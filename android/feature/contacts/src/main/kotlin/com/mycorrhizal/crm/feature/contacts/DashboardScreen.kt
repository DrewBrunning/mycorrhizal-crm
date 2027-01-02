package com.mycorrhizal.crm.feature.contacts

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.feature.timeline.groupRemindersBy
import com.mycorrhizal.crm.feature.timeline.isReminderOverdue
import com.mycorrhizal.crm.feature.timeline.localized
import com.mycorrhizal.crm.feature.timeline.relativeReminderDate
import com.mycorrhizal.crm.feature.tracking.QuickCaptureSheet
import com.mycorrhizal.crm.model.network.Birthday
import com.mycorrhizal.crm.model.network.DashboardContactRelationship
import com.mycorrhizal.crm.model.network.DashboardRandomContact
import com.mycorrhizal.crm.model.network.DashboardReminder
import com.mycorrhizal.crm.model.network.OccasionObligationKinds
import com.mycorrhizal.crm.model.network.OverdueCadence
import com.mycorrhizal.crm.model.network.OverdueDataDecayPolicy
import com.mycorrhizal.crm.model.network.PartialDate
import com.mycorrhizal.crm.model.network.ReachOutKind
import com.mycorrhizal.crm.model.network.ReachOutSuggestion
import com.mycorrhizal.crm.model.network.ReminderRecurrence
import com.mycorrhizal.crm.model.network.UpcomingOccasion
import com.mycorrhizal.crm.model.network.UpcomingOccasionSources
import com.mycorrhizal.crm.model.network.contactDisplayName
import com.mycorrhizal.crm.model.network.daysUntilOn
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.model.util.DateFormat.display
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.components.targetTierLabel
import com.mycorrhizal.crm.ui.currentToday
import com.mycorrhizal.crm.ui.theme.LocalWarningColors
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Dashboard (M10) — the M3 composite widgets rendered from one
 * `GET /dashboard` call: the favorites quick-access block (issue #212),
 * overdue cadences, upcoming birthdays, upcoming reminders (with
 * complete/skip actions), and random "stay in touch" contacts. Each widget
 * is a section that shows its empty text when its block is empty, mirroring
 * web's per-column empty cards; the overdue section is hidden entirely when
 * clear (web comment: "an all-clear dashboard stays clean").
 *
 * Every card is tappable through to the contact; reminder complete/skip is
 * optimistic (the row leaves the widget immediately and returns on failure).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    onOpenContact: (Int) -> Unit,
    modifier: Modifier = Modifier,
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    // Issue #1264: opens Settings → Data, where the account bundle is exported.
    onBackUp: () -> Unit = {},
    // Issue #1761: the quick-capture sheet's secondary entries (the activity
    // form itself is the existing QuickCaptureSheet).
    onCreateNote: () -> Unit = {},
    onCreateReminder: () -> Unit = {},
    onCreateActivity: () -> Unit = {},
    onAddActivity: (Int) -> Unit = {},
    viewModel: DashboardViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val quickCaptureScope = rememberCoroutineScope()
    var quickAction by remember { mutableStateOf(DashboardQuickAction.Closed) }
    val quickCaptureSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    // A failed complete/skip is a transient toast on top of the intact
    // dashboard — it must NOT blank the widgets the way a failed load does.
    val actionError = state.actionError
    if (actionError != null) {
        val actionMessage = actionError.localizedMessage()
        LaunchedEffect(actionMessage) {
            snackbarHostState.showErrorSnackbar(actionMessage)
            viewModel.onActionErrorShown()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    onMenuClick?.let { onMenu ->
                        // #214: Material3's default IconButton state-layer is
                        // 40dp — the semantics node it exposes to accessibility
                        // services is that 40dp box, below the 48dp minimum
                        // (WCAG 2.5.8), even though minimumInteractiveComponentSize()
                        // pads the pointer-input hit region. An explicit outer
                        // size constrains the inner default down to 48dp.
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
                        stringResource(R.string.nav_dashboard),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        // Issue #1761/#3831: the home screen's FAB opens a short menu of
        // quick actions (note, interaction, reminder, activity) instead of
        // jumping straight into one form.
        floatingActionButton = {
            BrandFab(
                onClick = { quickAction = DashboardQuickAction.Menu },
                modifier = Modifier.testTag("dashboard-quick-capture")
            ) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.cd_quick_capture)
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            RefreshableContent(
                isRefreshing = state.isLoading && state.hasContent,
                onRefresh = viewModel::load,
                modifier = Modifier.fillMaxSize()
            ) {
                when {
                    state.isLoading && !state.hasContent -> LoadingSkeleton()

                    state.error != null -> DashboardErrorState(
                        state.error!!.localizedMessage(),
                        onRetry = viewModel::load
                    )

                    else -> DashboardContent(
                        state = state,
                        dateFormat = state.dateFormat ?: DateFormat.EU,
                        onOpenContact = onOpenContact,
                        onCompleteReminder = viewModel::completeReminder,
                        onDismissReachOutSuggestion = viewModel::dismissReachOutSuggestion,
                        onVerifyDataDecay = viewModel::verifyDataDecay,
                        onBackUpNow = onBackUp,
                        onDismissBackupReminder = viewModel::dismissBackupReminder,
                        onCreateReminder = onCreateReminder,
                        onAddActivity = onAddActivity,
                        onOccasionsDaysChange = viewModel::setOccasionsDays
                    )
                }
            }
        }
    }

    if (quickAction != DashboardQuickAction.Closed) {
        ModalBottomSheet(
            onDismissRequest = { quickAction = DashboardQuickAction.Closed },
            sheetState = quickCaptureSheetState
        ) {
            when (quickAction) {
                DashboardQuickAction.Menu -> DashboardQuickActionMenu(
                    onNewNote = {
                        quickAction = DashboardQuickAction.Closed
                        onCreateNote()
                    },
                    onLogInteraction = { quickAction = DashboardQuickAction.Capture },
                    onNewReminder = {
                        quickAction = DashboardQuickAction.Closed
                        onCreateReminder()
                    },
                    onNewActivity = {
                        quickAction = DashboardQuickAction.Closed
                        onCreateActivity()
                    }
                )

                DashboardQuickAction.Capture -> {
                    // Issue #1761: reuse the call-overlay quick-capture form in-app.
                    val blankTitleMessage = stringResource(R.string.quick_capture_title_required)
                    val quickCaptureState = remember {
                        viewModel.newQuickCaptureState(quickCaptureScope, blankTitleMessage)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 16.dp)
                    ) {
                        QuickCaptureSheet(
                            state = quickCaptureState,
                            onDismiss = { quickAction = DashboardQuickAction.Closed }
                        )
                    }
                }

                DashboardQuickAction.Closed -> Unit
            }
        }
    }
}

/** Issue #3831: the dashboard FAB's two-step quick-action sheet. */
private enum class DashboardQuickAction { Closed, Menu, Capture }

@Composable
internal fun DashboardQuickActionMenu(
    onNewNote: () -> Unit,
    onLogInteraction: () -> Unit,
    onNewReminder: () -> Unit,
    onNewActivity: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 16.dp)
    ) {
        Text(
            text = stringResource(R.string.cd_quick_capture),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
        )
        DashboardQuickActionItem(
            label = stringResource(R.string.cd_new_note),
            icon = Icons.Outlined.EditNote,
            onClick = onNewNote
        )
        DashboardQuickActionItem(
            label = stringResource(R.string.quick_capture_sheet_title),
            icon = Icons.Outlined.Forum,
            onClick = onLogInteraction
        )
        DashboardQuickActionItem(
            label = stringResource(R.string.cd_new_reminder),
            icon = Icons.Outlined.Notifications,
            onClick = onNewReminder
        )
        DashboardQuickActionItem(
            label = stringResource(R.string.activity_new),
            icon = Icons.AutoMirrored.Outlined.EventNote,
            onClick = onNewActivity
        )
    }
}

@Composable
private fun DashboardQuickActionItem(label: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Inset from the sheet's edges, which would clip the sides of the ring.
            .padding(horizontal = 8.dp)
            .focusRing()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(icon, contentDescription = null)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/**
 * Issue #1776: at an Expanded-width single pane the dashboard splits into two
 * columns (matching the web dashboard's columns) instead of one 840dp-wide
 * stack. Medium width keeps one column; the split threshold is the content
 * max-width the host applies to a single pane.
 */
internal val DashboardTwoColumnMinWidth = 840.dp

/**
 * Issue #1761: the list reserves room below its last card for the
 * quick-capture FAB, so the FAB never covers the final row.
 */
internal val DashboardListBottomPadding = 88.dp

/**
 * The dashboard's widget sections, extracted from [DashboardScreen] so the
 * widget rendering (favorites block included — issue #212) can be tested
 * without Hilt. Pure render of a
 * [DashboardUiState] plus callbacks — the ViewModel's state machine and the
 * wire parse are pinned in DashboardViewModelTest / ApiClientTest.
 */
@Composable
internal fun DashboardContent(
    state: DashboardUiState,
    dateFormat: String,
    onOpenContact: (Int) -> Unit,
    onCompleteReminder: (id: Int, skip: Boolean) -> Unit,
    onDismissReachOutSuggestion: (id: String) -> Unit = {},
    onVerifyDataDecay: (id: String) -> Unit = {},
    onBackUpNow: () -> Unit = {},
    onDismissBackupReminder: () -> Unit = {},
    onCreateReminder: () -> Unit = {},
    onAddActivity: (Int) -> Unit = {},
    onOccasionsDaysChange: (Int) -> Unit = {}
) {
    var pendingSkip by remember { mutableStateOf<DashboardReminder?>(null) }
    val onSkipRequested: (DashboardReminder) -> Unit = { pendingSkip = it }
    // Issue #3269: grouping and relative labels share the same "today" the tests pin.
    val today = currentToday

    // The top block is column one at Expanded and the first half of the single
    // column otherwise. Extracted so both layouts render the identical widgets.
    fun LazyListScope.topSections() {
        // Issue #3257: non-interactive one-line summary under the title; it wraps
        // rather than truncates and is a single node so TalkBack reads one sentence.
        if (!state.summary.isEmpty) {
            item(key = dashboardKey("summary", "line")) {
                DashboardSummaryLine(state.summary)
            }
        }
        if (state.showBackupReminder) {
            item(key = dashboardKey("backup", "reminder")) {
                BackupReminderBanner(onBackUpNow = onBackUpNow, onDismiss = onDismissBackupReminder)
            }
        }
        // Issue #212: the favorites quick-access block, placed first like web's
        // Column 1. Empty state present, exactly like the other widgets.
        //
        // Every items() block below shares this one LazyColumn, so a key must
        // be unique across the whole list, not just within its own section --
        // a plain entity id collides the moment the same contact legitimately
        // shows up in two sections (e.g. a favorite that's also drawn into
        // "stay in touch"). dashboardKey() namespaces every section's key by a
        // section tag so a 6th section can't reintroduce this the way the
        // first five did: it fixed a real crash, "Key '<id>' was already
        // used", on login.
        item {
            DashboardSectionHeader(
                stringResource(R.string.dashboard_favorites),
                Icons.Outlined.Star
            )
        }
        if (state.favorites.isEmpty()) {
            item {
                EmptyState(
                    title = stringResource(R.string.dashboard_no_favorites),
                    body = stringResource(R.string.dashboard_no_favorites_body),
                    icon = Icons.Outlined.Star
                )
            }
        } else {
            items(state.favorites, key = { dashboardKey("favorite", it.id) }) { contact ->
                FavoriteContactRow(
                    contact,
                    onClick = { onOpenContact(contact.id) },
                    onAddActivity = { onAddActivity(contact.id) }
                )
            }
        }
        if (state.overdueCadences.isNotEmpty()) {
            item {
                DashboardSectionHeader(
                    stringResource(R.string.dashboard_overdue_cadences),
                    Icons.Outlined.Warning
                )
            }
            items(
                state.overdueCadences,
                key = { dashboardKey("cadence", it.sourceId) }
            ) { cadence ->
                OverdueRow(cadence, dateFormat, onClick = {
                    if (cadence.contactId > 0) onOpenContact(cadence.contactId.toInt())
                })
            }
            dashboardTruncationCaption("cadence", state.overdueCadences.size, state.totals.overdue)
        }
        // Issue #352: contacts whose info is due for re-verification. Same
        // "hidden entirely when clear" treatment as overdue cadences above.
        if (state.dataDecayOverdue.isNotEmpty()) {
            item {
                DashboardSectionHeader(
                    stringResource(R.string.dashboard_data_decay_overdue),
                    Icons.Outlined.Warning
                )
            }
            items(
                state.dataDecayOverdue,
                key = { dashboardKey("data-decay", it.dataDecaySourceId) }
            ) { overdue ->
                DataDecayRow(
                    overdue = overdue,
                    dateFormat = dateFormat,
                    isVerifying = state.verifyingDataDecayId == overdue.policy?.id,
                    onClick = {
                        if (overdue.contactId > 0) {
                            onOpenContact(
                                overdue.contactId.toInt()
                            )
                        }
                    },
                    onVerify = { overdue.policy?.id?.let(onVerifyDataDecay) }
                )
            }
            dashboardTruncationCaption(
                "data-decay",
                state.dataDecayOverdue.size,
                state.totals.dataDecayOverdue
            )
        }
        // Issue #177: event-driven reach-out suggestions — the change-driven
        // counterpart to overdue cadences above. Same "hidden entirely when
        // clear" treatment (web's OverdueCadenceList/ReachOutSuggestionsList
        // both skip rendering an empty-state card for this section).
        if (state.reachOutSuggestions.isNotEmpty()) {
            item {
                DashboardSectionHeader(
                    stringResource(R.string.dashboard_reach_out),
                    Icons.Outlined.Lightbulb
                )
            }
            items(
                state.reachOutSuggestions,
                key = { dashboardKey("reach-out", it.id) }
            ) { suggestion ->
                ReachOutRow(
                    suggestion = suggestion,
                    dateFormat = dateFormat,
                    onClick = {
                        if (suggestion.contactId > 0) {
                            onOpenContact(
                                suggestion.contactId.toInt()
                            )
                        }
                    },
                    onDismiss = { onDismissReachOutSuggestion(suggestion.id) }
                )
            }
            dashboardTruncationCaption(
                "reach-out",
                state.reachOutSuggestions.size,
                state.totals.reachOutSuggestions
            )
        }
    }

    fun LazyListScope.bottomSections() {
        item {
            DashboardSectionHeader(
                stringResource(R.string.dashboard_birthdays),
                Icons.Outlined.Cake
            )
        }
        if (state.birthdays.isEmpty()) {
            item {
                EmptyState(
                    title = stringResource(R.string.dashboard_no_birthdays),
                    body = stringResource(R.string.dashboard_no_birthdays_body),
                    icon = Icons.Outlined.Cake
                )
            }
        } else {
            items(state.birthdays, key = { dashboardKey("birthday", it.contactId) }) { birthday ->
                BirthdayRow(birthday, dateFormat, onClick = {
                    if (birthday.contactId > 0) onOpenContact(birthday.contactId.toInt())
                })
            }
            dashboardTruncationCaption("birthday", state.birthdays.size, state.totals.birthdays)
        }
        item {
            DashboardSectionHeader(
                stringResource(R.string.dashboard_reminders),
                Icons.Outlined.Notifications
            )
        }
        if (state.upcomingReminders.isEmpty()) {
            // Issue #1761: the empty reminders card is an action, not a dead
            // end — the shared EmptyState (#1760) carries the create button.
            item {
                EmptyState(
                    title = stringResource(R.string.dashboard_no_reminders),
                    body = stringResource(R.string.dashboard_no_reminders_body),
                    icon = Icons.Outlined.Notifications,
                    actionLabel = stringResource(R.string.dashboard_add_reminder),
                    onAction = onCreateReminder
                )
            }
        } else {
            // Issue #3269: split the same list web and the contact reminders
            // screen split; an empty group emits no heading.
            val groups = groupRemindersBy(
                state.upcomingReminders,
                today,
                remindAt = { it.remindAt }
            )
            dashboardReminderGroup(
                headerKey = dashboardKey("reminder-group", "overdue"),
                heading = R.string.reminders_group_overdue,
                reminders = groups.overdue,
                today = today,
                dateFormat = dateFormat,
                state = state,
                onCompleteReminder = onCompleteReminder,
                onSkipRequested = onSkipRequested,
                onOpenContact = onOpenContact
            )
            dashboardReminderGroup(
                headerKey = dashboardKey("reminder-group", "upcoming"),
                heading = R.string.reminders_group_upcoming,
                reminders = groups.upcoming,
                today = today,
                dateFormat = dateFormat,
                state = state,
                onCompleteReminder = onCompleteReminder,
                onSkipRequested = onSkipRequested,
                onOpenContact = onOpenContact
            )
            dashboardTruncationCaption(
                "reminder",
                state.upcomingReminders.size,
                state.totals.upcomingReminders
            )
        }
        item {
            DashboardSectionHeader(
                stringResource(R.string.dashboard_random_contacts),
                Icons.Outlined.Shuffle
            )
        }
        if (state.randomContacts.isEmpty()) {
            item { DashboardEmptyRow(stringResource(R.string.dashboard_no_contacts)) }
        } else {
            items(state.randomContacts, key = { dashboardKey("random", it.id) }) { contact ->
                RandomContactRow(
                    contact,
                    onClick = { onOpenContact(contact.id) },
                    onAddActivity = { onAddActivity(contact.id) }
                )
            }
        }
        // ADR 0024 part 3 (issue #2521): birthdays, anniversaries, life events and active
        // obligations in the next 30 or 90 days, like web's UpcomingOccasionsWidget.
        item {
            DashboardSectionHeader(
                stringResource(R.string.occasion_widget_title),
                Icons.Outlined.Celebration
            )
        }
        item(key = "occasions-window") {
            OccasionWindowChips(state.occasionsDays, onOccasionsDaysChange)
        }
        val occasionsError = state.occasionsError
        when {
            occasionsError != null -> item(key = "occasions-error") {
                Text(
                    occasionsError.localizedMessage(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }

            state.occasions.isEmpty() -> item(key = "occasions-empty") {
                DashboardEmptyRow(stringResource(R.string.occasion_widget_empty))
            }

            else -> itemsIndexed(
                state.occasions,
                // contact_id repeats across sources, so the position is part of the key.
                key = { index, o -> dashboardKey("occasion", "$index-${o.source}-${o.contactId}") }
            ) { _, occasion ->
                UpcomingOccasionRow(occasion, onClick = {
                    if (occasion.contactId > 0) onOpenContact(occasion.contactId)
                })
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        if (maxWidth >= DashboardTwoColumnMinWidth) {
            Row(Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxHeight().testTag("dashboard-column-one"),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        top = 16.dp,
                        end = 8.dp,
                        bottom = DashboardListBottomPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    topSections()
                }
                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxHeight().testTag("dashboard-column-two"),
                    contentPadding = PaddingValues(
                        start = 8.dp,
                        top = 16.dp,
                        end = 16.dp,
                        bottom = DashboardListBottomPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    bottomSections()
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("dashboard-list"),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    top = 16.dp,
                    end = 16.dp,
                    bottom = DashboardListBottomPadding
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                topSections()
                bottomSections()
            }
        }
    }

    pendingSkip?.let { reminder ->
        AlertDialog(
            onDismissRequest = { pendingSkip = null },
            title = { Text(stringResource(R.string.cd_skip_reminder)) },
            text = { Text(stringResource(R.string.reminder_skip_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onCompleteReminder(reminder.id, true)
                        pendingSkip = null
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.reminder_skip))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSkip = null }, modifier = Modifier.buttonFocusRing()) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

/**
 * Issue #1824: the server caps each list block at 25 rows and reports the
 * pre-cap size as `*_total`. When the block shows fewer rows than that total,
 * say so ("Showing 25 of 60") so the user doesn't assume the list is complete.
 * Hidden when [total] is null (an older server) or nothing is truncated.
 *
 * Caption only, not a link: Android has no cross-contact reminders list and
 * no overdue filter on the contacts list for any capped block to point at.
 */
private fun LazyListScope.dashboardTruncationCaption(section: String, shown: Int, total: Int?) {
    if (total == null || !isDashboardTruncated(shown, total)) return
    item(key = dashboardKey("truncated", section)) {
        Text(
            text = pluralStringResource(R.plurals.dashboard_showing_of_total, total, shown, total),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("dashboard-truncated-$section")
        )
    }
}

/** True when a block shows fewer rows than the server's pre-cap [total]; false when [total] is absent. */
internal fun isDashboardTruncated(shown: Int, total: Int?): Boolean = total != null && total > shown

/**
 * Every DashboardContent section shares one LazyColumn, so a bare entity id
 * is not a safe key on its own -- the same contact can legitimately appear in
 * two sections at once (e.g. favorited *and* drawn into "stay in touch"),
 * and a LazyColumn key must be unique across the whole list, not just within
 * its own items() block. Routing every section's key through this one
 * function (rather than each section hand-rolling its own "$section-$id"
 * literal) means a section added later can't reintroduce the crash this was
 * built to fix just by forgetting to prefix it.
 */
private fun dashboardKey(section: String, id: Any): String = "$section-$id"

/** [OverdueCadence] has no id of its own when [OverdueCadence.policy] is null -- falls back to the contact. */
private val OverdueCadence.sourceId: String
    get() = policy?.id ?: "contact-$contactId"

/** Mirrors [OverdueCadence.sourceId] for [OverdueDataDecayPolicy] (issue #352). */
private val OverdueDataDecayPolicy.dataDecaySourceId: String
    get() = policy?.id ?: "contact-$contactId"

/* Full-screen load failure with retry — replaces the widgets, never shows alongside them. */

/** Issue #1264: the dismissible "back up your local data" nudge for `Local` profiles. */
@Composable
private fun BackupReminderBanner(onBackUpNow: () -> Unit, onDismiss: () -> Unit) {
    AppCard(
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth().testTag("backup-reminder-banner")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.dashboard_backup_reminder_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Text(
                text = stringResource(R.string.dashboard_backup_reminder_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = onBackUpNow,
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.dashboard_backup_reminder_action)) }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.dashboard_backup_reminder_dismiss)) }
            }
        }
    }
}

@Composable
private fun DashboardErrorState(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Button(onClick = onRetry, modifier = Modifier.padding(top = 16.dp).buttonFocusRing()) {
            Text(stringResource(R.string.action_retry))
        }
    }
}

@Composable
private fun DashboardSummaryLine(summary: DashboardSummary) {
    val contacts = summary.contacts ?: 0
    val favorites = summary.favorites ?: 0
    val dueWeek = summary.remindersDueWeek ?: 0
    val parts = buildList {
        if (summary.showContacts) {
            add(pluralStringResource(R.plurals.dashboard_summary_people, contacts, contacts))
        }
        if (summary.showFavorites) {
            add(pluralStringResource(R.plurals.dashboard_summary_favorites, favorites, favorites))
        }
        if (summary.showRemindersDueWeek) {
            add(pluralStringResource(R.plurals.dashboard_summary_due_week, dueWeek, dueWeek))
        }
    }
    Text(
        text = parts.joinToString(" · "),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().testTag("dashboard-summary")
    )
}

@Composable
private fun DashboardSectionHeader(text: String, icon: ImageVector) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp)
        )
        // #208: section titles carried no heading semantics, so TalkBack's
        // heading navigation found nothing on the dashboard. One fix here
        // covers every section header (favorites — issue #212 — birthdays,
        // reminders, random contacts, and the conditional overdue-cadences
        // header).
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() }
        )
    }
}

@Composable
private fun DashboardEmptyRow(text: String) {
    AppCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun OverdueRow(cadence: OverdueCadence, dateFormat: String, onClick: () -> Unit) {
    val name = cadence.contactName.ifBlank { stringResource(R.string.dashboard_unknown_contact) }
    val nextDue = DateFormat.formatTimestamp(cadence.health?.nextDue, dateFormat)
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        borderColor = LocalWarningColors.current.foreground
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ContactAvatar(
                photoUri = cadence.photoThumbnail,
                contentDescription = null,
                size = 40.dp,
                seed = cadence.contactId.toString(),
                name = name
            )
            // Issue #1761: the status chip lives under the name, not beside it.
            // Sharing the width with a fixed chip squeezed the name/date column
            // to a few characters at font scale 2.0, breaking words mid-word.
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(name, style = MaterialTheme.typography.bodyLarge)
                if (nextDue.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.cadence_next_due, nextDue),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // #200: white-on-amber was 2.25:1; bark on the amber container is 6.5:1.
                DashboardChip(
                    text = pluralStringResource(
                        R.plurals.cadence_overdue_by,
                        cadence.health?.overdueBy ?: 0,
                        cadence.health?.overdueBy ?: 0
                    ),
                    leadingIcon = Icons.Outlined.Warning,
                    containerColor = LocalWarningColors.current.container,
                    contentColor = LocalWarningColors.current.onContainer
                )
            }
        }
    }
}

// Issue #352: the data-decay row. Mirrors OverdueRow's tappable warning-
// bordered card, plus a "confirm still current" action since (unlike an
// overdue cadence, a pure fact) this is something the user can resolve
// directly from the dashboard, the same way ReachOutRow's dismiss is.
@Composable
private fun DataDecayRow(
    overdue: OverdueDataDecayPolicy,
    dateFormat: String,
    isVerifying: Boolean,
    onClick: () -> Unit,
    onVerify: () -> Unit
) {
    val name = overdue.contactName.ifBlank { stringResource(R.string.dashboard_unknown_contact) }
    val nextDue = DateFormat.formatTimestamp(overdue.health?.nextDue, dateFormat)
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        borderColor = LocalWarningColors.current.foreground
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ContactAvatar(
                photoUri = overdue.photoThumbnail,
                contentDescription = null,
                size = 40.dp,
                seed = overdue.contactId.toString(),
                name = name
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyLarge)
                if (nextDue.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.data_decay_due_on, nextDue),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            DashboardChip(
                text = pluralStringResource(
                    R.plurals.data_decay_overdue_by,
                    overdue.health?.overdueBy ?: 0,
                    overdue.health?.overdueBy ?: 0
                ),
                leadingIcon = Icons.Outlined.Warning,
                containerColor = LocalWarningColors.current.container,
                contentColor = LocalWarningColors.current.onContainer
            )
            AccessibleIconButton(onClick = onVerify, enabled = !isVerifying) {
                Icon(
                    Icons.Outlined.CheckCircle,
                    contentDescription = stringResource(R.string.cd_confirm_data_decay_current),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// Issue #177: the reach-out-suggestion row. Mirrors OverdueRow's tappable
// avatar+name card, plus a dismiss action since these are propose-then-
// approve suggestions, not facts (unlike the overdue-cadence trigger).
@Composable
private fun ReachOutRow(
    suggestion: ReachOutSuggestion,
    dateFormat: String,
    onClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val name = suggestion.contactName.ifBlank { stringResource(R.string.dashboard_unknown_contact) }
    val kindIcon = when (suggestion.kind) {
        ReachOutKind.TITLE -> Icons.Outlined.Badge
        ReachOutKind.ADDRESS -> Icons.Outlined.Home
        ReachOutKind.TARGET_BEHIND -> Icons.Outlined.TrackChanges
        else -> Icons.Outlined.Business
    }
    val kindLabel = when (suggestion.kind) {
        ReachOutKind.ORGANIZATION -> stringResource(R.string.reach_out_kind_organization)
        ReachOutKind.TITLE -> stringResource(R.string.reach_out_kind_title)
        ReachOutKind.ADDRESS -> stringResource(R.string.reach_out_kind_address)
        ReachOutKind.TARGET_BEHIND -> stringResource(R.string.reach_out_kind_target_behind)
        else -> suggestion.kind
    }
    val changeText = when (suggestion.kind) {
        // Issue #1798: old_value is the tier token, new_value the last
        // qualifying interaction (RFC3339 UTC), so the caption localizes the
        // tier and formats the date like every other dashboard timestamp.
        ReachOutKind.TARGET_BEHIND -> stringResource(
            R.string.reach_out_behind_target,
            targetTierLabel(suggestion.oldValue),
            DateFormat.formatTimestamp(suggestion.newValue, dateFormat)
        )

        else -> if (suggestion.oldValue.isNotBlank()) {
            stringResource(
                R.string.reach_out_changed_from_to,
                suggestion.oldValue,
                suggestion.newValue
            )
        } else {
            stringResource(R.string.reach_out_changed_to, suggestion.newValue)
        }
    }
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        borderColor = MaterialTheme.colorScheme.primary
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ContactAvatar(
                photoUri = suggestion.photoThumbnail,
                contentDescription = null,
                size = 40.dp,
                seed = suggestion.contactId.toString(),
                name = suggestion.contactName
            )
            // Issue #1761: same reflow as OverdueRow — the chip under the text
            // keeps the name/change column wide enough at font scale 2.0.
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = changeText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                DashboardChip(
                    text = kindLabel,
                    leadingIcon = kindIcon,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            AccessibleIconButton(onClick = onDismiss) {
                Icon(
                    Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.cd_dismiss_reach_out_suggestion),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun BirthdayRow(birthday: Birthday, dateFormat: String, onClick: () -> Unit) {
    val today = isBirthdayToday(birthday.birthday, currentToday)
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        borderColor = if (today) {
            MaterialTheme.colorScheme.tertiary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ContactAvatar(
                photoUri = birthday.photoThumbnail,
                contentDescription = null,
                size = 40.dp,
                seed = birthday.contactId.toString(),
                name = birthday.name
            )
            Column {
                Text(birthday.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = birthdayLine(birthday, dateFormat),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** One headed reminder group (#3269); an empty group emits nothing, not even its heading. */
private fun LazyListScope.dashboardReminderGroup(
    headerKey: String,
    @StringRes heading: Int,
    reminders: List<DashboardReminder>,
    today: LocalDate,
    dateFormat: String,
    state: DashboardUiState,
    onCompleteReminder: (id: Int, skip: Boolean) -> Unit,
    onSkipRequested: (DashboardReminder) -> Unit,
    onOpenContact: (Int) -> Unit
) {
    if (reminders.isEmpty()) return
    item(key = headerKey) {
        DashboardReminderGroupHeader(stringResource(heading))
    }
    items(reminders, key = { dashboardKey("reminder", it.id) }) { reminder ->
        ReminderRow(
            reminder = reminder,
            dateFormat = dateFormat,
            today = today,
            isCompleting = state.completingId == reminder.id,
            onComplete = { onCompleteReminder(reminder.id, false) },
            onSkip = { onSkipRequested(reminder) },
            onClick = { reminder.contactId?.takeIf { it > 0 }?.let(onOpenContact) }
        )
    }
}

@Composable
private fun DashboardReminderGroupHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { heading() }.testTag("dashboard-reminder-group")
    )
}

@Composable
private fun ReminderRow(
    reminder: DashboardReminder,
    dateFormat: String,
    today: LocalDate,
    isCompleting: Boolean,
    onComplete: () -> Unit,
    onSkip: () -> Unit,
    onClick: () -> Unit
) {
    val overdue = isReminderOverdue(reminder.remindAt, today)
    val relative = relativeReminderDate(reminder.remindAt, today)?.localized()
    val dateText = DateFormat.formatTimestamp(reminder.remindAt, dateFormat)
    // Relative text on screen; the absolute date and its ISO value stay in the
    // accessible name, as on web and the contact reminders list (#3253, #3269,
    // #3235).
    val dateDescription = listOfNotNull(dateText, relative, reminder.remindAt)
        .joinToString(", ")
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .focusRing(MaterialTheme.shapes.medium)
            .clickable(onClick = onClick),
        borderColor = if (overdue) {
            LocalWarningColors.current.foreground
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = reminder.message ?: stringResource(R.string.reminder_title_fallback),
                    style = MaterialTheme.typography.bodyLarge
                )
                if (reminder.contactName.isNotBlank()) {
                    Text(
                        text = reminder.contactName,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (dateText.isNotBlank()) {
                        DashboardChip(
                            text = relative ?: dateText,
                            contentDescription = dateDescription,
                            leadingIcon = if (overdue) Icons.Outlined.Warning else null,
                            containerColor = if (overdue) LocalWarningColors.current.container else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (overdue) LocalWarningColors.current.onContainer else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val recurrence = reminder.recurrence
                    if (recurrence != null && recurrence != ReminderRecurrence.ONCE) {
                        recurrenceLabel(recurrence)?.let { label ->
                            DashboardChip(
                                text = label,
                                leadingIcon = Icons.Outlined.Repeat,
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (reminder.byMail == true) {
                        DashboardChip(
                            text = stringResource(R.string.reminder_email_chip),
                            leadingIcon = Icons.Outlined.Email,
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Row {
                AccessibleIconButton(onClick = onSkip, enabled = !isCompleting) {
                    Icon(
                        Icons.Outlined.SkipNext,
                        contentDescription = stringResource(R.string.cd_skip_reminder),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                AccessibleIconButton(onClick = onComplete, enabled = !isCompleting) {
                    Icon(
                        Icons.Outlined.CheckCircle,
                        contentDescription = stringResource(R.string.cd_complete_reminder),
                        tint = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
        }
    }
}

@Composable
private fun RandomContactRow(
    contact: DashboardRandomContact,
    onClick: () -> Unit,
    onAddActivity: () -> Unit = {}
) {
    val name = randomContactName(contact)
    SwipeToAddActivityCard(
        contactName = name,
        onAddActivity = onAddActivity,
        testTag = "dashboard-random-${contact.id}"
    ) {
        AppCard(
            modifier = Modifier
                .fillMaxWidth()
                .focusRing(MaterialTheme.shapes.medium)
                .clickable(onClick = onClick)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ContactAvatar(
                    photoUri = contact.photoThumbnail,
                    contentDescription = null,
                    size = 40.dp,
                    seed = contact.id.toString(),
                    givenName = contact.firstname,
                    familyName = contact.lastname,
                    name = name
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyLarge)
                    // Issue #1761: a one-line reason the person is listed, from
                    // the server's cadence-derived day counts.
                    Text(
                        text = stayInTouchReason(contact.relationship),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Issue #3831: swipe a dashboard contact card left to reveal an "Add activity"
 * action for that contact. The action is also exposed as a custom accessibility
 * action on the card, so TalkBack/switch-access users do not need the gesture.
 */
@Composable
private fun SwipeToAddActivityCard(
    contactName: String,
    onAddActivity: () -> Unit,
    testTag: String,
    content: @Composable () -> Unit
) {
    val revealWidth = 144.dp
    val revealPx = with(LocalDensity.current) { revealWidth.toPx() }
    val offsetX = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val addLabel = stringResource(R.string.dashboard_add_activity_for, contactName)
    val actionVisible by remember { derivedStateOf { offsetX.value < -1f } }
    val settle: () -> Unit = {
        scope.launch {
            val target = if (offsetX.value <= -revealPx / 2f) -revealPx else 0f
            offsetX.animateTo(target)
        }
    }
    // Clip only while the card is dragged: at rest the clip would cut off its focus ring.
    val swipeClip = if (actionVisible) Modifier.clipToBounds() else Modifier
    Box(modifier = Modifier.fillMaxWidth().then(swipeClip)) {
        if (actionVisible) {
            Box(
                modifier = Modifier.matchParentSize(),
                contentAlignment = Alignment.CenterEnd
            ) {
                Button(
                    onClick = {
                        scope.launch { offsetX.animateTo(0f) }
                        onAddActivity()
                    },
                    modifier = Modifier
                        .width(revealWidth)
                        .fillMaxHeight()
                        .focusRing(RoundedCornerShape(12.dp))
                        .semantics { contentDescription = addLabel },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Text(
                        stringResource(R.string.activity_new),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                .testTag(testTag)
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(addLabel) {
                            onAddActivity()
                            true
                        }
                    )
                }
                .pointerInput(revealPx) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                offsetX.snapTo(
                                    (offsetX.value + dragAmount).coerceIn(-revealPx, 0f)
                                )
                            }
                        },
                        onDragEnd = settle,
                        onDragCancel = settle
                    )
                }
        ) {
            content()
        }
    }
}

/**
 * Issue #1761: the Stay in Touch subtitle. The server already reduced the
 * cadence to calendar-day counts, so this only picks the sentence and plural —
 * no client-side date math (ADR 0015's reminder-zone day rule stays server-side).
 */
@Composable
private fun stayInTouchReason(relationship: DashboardContactRelationship?): String {
    if (relationship == null) return stringResource(R.string.dashboard_stay_in_touch_keep)

    val daysUntilDue = relationship.daysUntilDue
    if (relationship.hasCadence && daysUntilDue != null) {
        return when {
            daysUntilDue < 0 -> {
                val overdue = -daysUntilDue
                pluralStringResource(R.plurals.dashboard_stay_in_touch_overdue, overdue, overdue)
            }

            daysUntilDue == 0 -> stringResource(R.string.dashboard_stay_in_touch_due_today)

            else -> pluralStringResource(
                R.plurals.dashboard_stay_in_touch_due_in,
                daysUntilDue,
                daysUntilDue
            )
        }
    }

    val daysSince = relationship.daysSinceLastInteraction
    if (daysSince != null) {
        return if (daysSince == 0) {
            stringResource(R.string.dashboard_stay_in_touch_last_today)
        } else {
            pluralStringResource(R.plurals.dashboard_stay_in_touch_last_days, daysSince, daysSince)
        }
    }

    return stringResource(R.string.dashboard_stay_in_touch_no_interactions)
}

// Issue #212: the favorites quick-access row. Same wire shape and tap-to-open
// behavior as RandomContactRow — web's dashboard favorites block is a plain
// contact list; the only difference is the section it lives in.
@Composable
private fun FavoriteContactRow(
    contact: DashboardRandomContact,
    onClick: () -> Unit,
    onAddActivity: () -> Unit = {}
) {
    val name = randomContactName(contact)
    SwipeToAddActivityCard(
        contactName = name,
        onAddActivity = onAddActivity,
        testTag = "dashboard-favorite-${contact.id}"
    ) {
        AppCard(
            modifier = Modifier
                .fillMaxWidth()
                .focusRing(MaterialTheme.shapes.medium)
                .clickable(onClick = onClick)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ContactAvatar(
                    photoUri = contact.photoThumbnail,
                    contentDescription = null,
                    size = 40.dp,
                    seed = contact.id.toString(),
                    givenName = contact.firstname,
                    familyName = contact.lastname,
                    name = name
                )
                Text(name, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun DashboardChip(
    text: String,
    containerColor: Color,
    contentColor: Color,
    leadingIcon: ImageVector? = null,
    contentDescription: String? = null
) {
    val semanticsModifier = if (contentDescription != null) {
        Modifier.semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
    } else {
        Modifier
    }
    Surface(
        modifier = semanticsModifier,
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        contentColor = contentColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            if (leadingIcon != null) {
                Icon(leadingIcon, contentDescription = null, modifier = Modifier.size(12.dp))
            }
            Text(text, style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** The birthday line: formatted date, plus " (N years old)" when a full date is present. */
@Composable
private fun birthdayLine(birthday: Birthday, dateFormat: String): String {
    val raw = birthday.birthday ?: return ""
    val age = birthdayAge(raw, currentToday)
    val monthDay = runCatching {
        when {
            raw.startsWith("--") && raw.length == 7 -> PartialDate(
                month = raw.substring(2, 4).toInt(),
                day = raw.substring(5, 7).toInt()
            ).display(dateFormat)

            raw.length == 10 && raw[4] == '-' && raw[7] == '-' -> {
                val month = raw.substring(5, 7).toInt()
                val day = raw.substring(8, 10).toInt()
                PartialDate(month = month, day = day).display(dateFormat)
            }

            else -> null
        }
    }.getOrNull()
    return when {
        // A future birth year is nonsense data; show the date without an age rather
        // than a negative one (web computes the same raw subtraction, but renders it).
        age != null && age >= 0 && monthDay != null ->
            "$monthDay ${pluralStringResource(R.plurals.dashboard_years_old, age, age)}"

        monthDay != null -> monthDay

        else -> raw
    }
}

/** Whole-years age from a `YYYY-MM-DD` birthday, null for yearless (`--MM-DD`) values. */
private fun birthdayAge(raw: String, today: LocalDate): Int? {
    if (raw.startsWith("--")) return null
    val parts = raw.split('-')
    if (parts.size != 3) return null
    val year = parts[0].toIntOrNull() ?: return null
    return today.year - year
}

/** Matches web's `isBirthdayToday`: month+day equality against today (yearless-safe). */
private fun isBirthdayToday(birthday: String?, today: LocalDate): Boolean {
    if (birthday.isNullOrBlank()) return false
    val parts = birthday.split('-').filter { it.isNotEmpty() }
    if (parts.size < 2) return false
    val month = parts[parts.size - 2].toIntOrNull() ?: return false
    val day = parts[parts.size - 1].toIntOrNull() ?: return false
    return today.monthValue == month && today.dayOfMonth == day
}

/**
 * Display name for a random contact. Issue #1762: use the contact list's
 * components-first rule, not a nickname-only variant, so the same person
 * reads identically on the dashboard and the list.
 */
private fun randomContactName(contact: DashboardRandomContact): String = contactDisplayName(
    firstname = contact.firstname,
    nickname = contact.nickname,
    lastname = contact.lastname,
    fallbackId = "#${contact.id}"
)

/** Localized recurrence label, mirroring the web `reminders.recurrence.*` keys; null for unknown. */
@Composable
private fun recurrenceLabel(token: String): String? = when (token) {
    ReminderRecurrence.ONCE -> stringResource(R.string.reminder_recurrence_once)
    ReminderRecurrence.WEEKLY -> stringResource(R.string.reminder_recurrence_weekly)
    ReminderRecurrence.MONTHLY -> stringResource(R.string.reminder_recurrence_monthly)
    ReminderRecurrence.QUARTERLY -> stringResource(R.string.reminder_recurrence_quarterly)
    ReminderRecurrence.SIX_MONTHS -> stringResource(R.string.reminder_recurrence_six_months)
    ReminderRecurrence.YEARLY -> stringResource(R.string.reminder_recurrence_yearly)
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OccasionWindowChips(days: Int, onDaysChange: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DASHBOARD_OCCASION_WINDOWS.forEach { window ->
            FilterChip(
                selected = days == window,
                onClick = { onDaysChange(window) },
                label = {
                    Text(
                        stringResource(
                            if (window == DASHBOARD_OCCASION_WINDOWS.last()) {
                                R.string.occasion_window_90
                            } else {
                                R.string.occasion_window_30
                            }
                        )
                    )
                },
                modifier = Modifier.focusRing()
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpcomingOccasionRow(occasion: UpcomingOccasion, onClick: () -> Unit) {
    val named = occasion.source != UpcomingOccasionSources.BIRTHDAY &&
        occasion.source != UpcomingOccasionSources.ANNIVERSARY
    // Issue #2617: count from the device's day, so the label agrees with the date shown elsewhere.
    val daysUntil = occasion.daysUntilOn(currentToday)
    // #2623 addendum: the whole card is one tap target, announced as a button (AppCard(onClick)
    // alone carries a click action but no role, and a bare Modifier.clickable neither).
    AppCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.Button }.focusRing(),
        borderColor = if (daysUntil == 0) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.outlineVariant
        }
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    occasionSourceText(occasion.source),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                occasion.kind?.takeIf { it.isNotBlank() }?.let {
                    Text(
                        occasionKindText(it),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                if (named) "${occasion.contactName} — ${occasion.label}" else occasion.contactName,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                if (daysUntil == 0) {
                    stringResource(R.string.occasion_today)
                } else {
                    pluralStringResource(R.plurals.occasion_in_days, daysUntil, daysUntil)
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun occasionSourceText(source: String): String = when (source) {
    UpcomingOccasionSources.BIRTHDAY -> stringResource(R.string.occasion_source_birthday)
    UpcomingOccasionSources.ANNIVERSARY -> stringResource(R.string.occasion_source_anniversary)
    UpcomingOccasionSources.LIFE_EVENT -> stringResource(R.string.occasion_source_life_event)
    UpcomingOccasionSources.OBLIGATION -> stringResource(R.string.occasion_source_obligation)
    else -> source
}

@Composable
private fun occasionKindText(kind: String): String = when (kind) {
    OccasionObligationKinds.CARD -> stringResource(R.string.occasion_ob_kind_card)
    OccasionObligationKinds.GIFT -> stringResource(R.string.occasion_ob_kind_gift)
    OccasionObligationKinds.INVITE -> stringResource(R.string.occasion_ob_kind_invite)
    else -> kind
}
