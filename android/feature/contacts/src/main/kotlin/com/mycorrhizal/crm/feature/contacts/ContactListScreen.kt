package com.mycorrhizal.crm.feature.contacts

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MergeType
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.feature.contacts.entities.entityKindOneRes
import com.mycorrhizal.crm.model.network.BulkActions
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactCounts
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.CustomFieldMatch
import com.mycorrhizal.crm.model.network.SearchActivityHit
import com.mycorrhizal.crm.model.network.SearchEntityHit
import com.mycorrhizal.crm.model.network.SearchNoteHit
import com.mycorrhizal.crm.model.network.SearchResult
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.AppSurface
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.SavedDataBanner
import com.mycorrhizal.crm.ui.components.SurfaceVariant
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.keepClearOfFabOnFocus
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.selectionIndicator
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.theme.LocalBrandBarColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactListScreen(
    onContactClick: (Int) -> Unit,
    onCreateContact: () -> Unit = {},
    // #2499: opens an entity hit from the folded search.
    onOpenEntity: (String) -> Unit = {},
    // Issue #150: nullable — null when there is no app-level drawer to open
    // (the tablet two-pane's persistent list pane, where the NavigationRail
    // replaces the drawer), which hides the hamburger.
    onMenuClick: (() -> Unit)? = {},
    onImportContacts: () -> Unit = {},
    // T93 (issue #710): opens the duplicate-review surface (web's "Review
    // duplicates" button on the contacts page).
    onReviewDuplicates: () -> Unit = {},
    onMergeSelected: (Int, List<Int>) -> Unit = { _, _ -> },
    // ADR 0029 §6 (issue #1271): non-null puts the list in single-select picker
    // mode for share-to-CRM — see ContactListScreenContent.
    pickerTitle: String? = null,
    onPickerBack: () -> Unit = {},
    viewModel: ContactListViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnContactClick = rememberUpdatedState(onContactClick)

    // Reload when returning from the create/edit form so a newly added or
    // renamed contact shows up without a manual refresh.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.loadContacts()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ContactListEvent.NavigateToContact -> currentOnContactClick.value(
                    event.contactId
                )

                ContactListEvent.ForceLogout -> Unit // handled by the app-level nav
            }
        }
    }

    ContactListScreenContent(
        uiState = state,
        onSearchQueryChange = viewModel::onSearchQueryChange,
        // A click only routes through the ViewModel event; the LaunchedEffect
        // above performs the actual navigation so each tap navigates once.
        onContactClick = viewModel::onContactClick,
        onCircleFilterChange = viewModel::onCircleFilterChange,
        onIncludeArchivedChange = viewModel::onIncludeArchivedChange,
        onIncludeFavoritesChange = viewModel::onIncludeFavoritesChange,
        onHasContactInfoChange = viewModel::onHasContactInfoChange,
        onSortChange = viewModel::onSortChange,
        onToggleFavorite = viewModel::toggleFavorite,
        onToggleSelection = viewModel::toggleSelection,
        onToggleSelectAll = viewModel::toggleSelectAll,
        onRunBulkAction = viewModel::runBulkAction,
        onRunBulkFieldEdit = viewModel::runBulkFieldEdit,
        onMergeSelected = onMergeSelected,
        onBulkResultShown = viewModel::onBulkResultShown,
        onCreateContact = onCreateContact,
        onOpenEntity = onOpenEntity,
        onMenuClick = onMenuClick,
        onImportContacts = onImportContacts,
        onReviewDuplicates = onReviewDuplicates,
        pickerTitle = pickerTitle,
        onPickerBack = onPickerBack,
        onErrorShown = viewModel::onErrorShown,
        onLoadMore = viewModel::loadNextPage,
        onRefresh = viewModel::refresh
    )
}

/**
 * Stateless screen content — the four canonical states (loading / empty /
 * error / populated) are testable directly via this composable (ticket §10.4).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ContactListScreenContent(
    uiState: ContactListUiState,
    onSearchQueryChange: (String) -> Unit,
    onContactClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onCircleFilterChange: (String?) -> Unit = {},
    onIncludeArchivedChange: (Boolean) -> Unit = {},
    // Issue #212: the favorites-only lens + per-row star toggle (web #173).
    onIncludeFavoritesChange: (Boolean) -> Unit = {},
    // T103/#3258: the "Has contact info" lens (web #1788 parity).
    onHasContactInfoChange: (Boolean) -> Unit = {},
    // Issue #1762: name / recently contacted / recently added.
    onSortChange: (ContactSort) -> Unit = {},
    onToggleFavorite: (ContactSummary) -> Unit = {},
    onToggleSelection: (Int) -> Unit = {},
    onToggleSelectAll: () -> Unit = {},
    onRunBulkAction: (String, String?, String?) -> Unit = { _, _, _ -> },
    onRunBulkFieldEdit: (Map<String, String>, Set<String>) -> Unit = { _, _ -> },
    // Issue #2212: (primaryId, otherIds) — the caller opens the merge flow for them.
    onMergeSelected: (Int, List<Int>) -> Unit = { _, _ -> },
    onBulkResultShown: () -> Unit = {},
    onCreateContact: () -> Unit = {},
    onOpenEntity: (String) -> Unit = {},
    // Issue #150: see ContactListScreen — null hides the hamburger (no drawer).
    onMenuClick: (() -> Unit)? = {},
    onImportContacts: () -> Unit = {},
    onReviewDuplicates: () -> Unit = {},
    // ADR 0029 §6 (issue #1271): when non-null the screen is a single-select contact
    // picker — this title, a back arrow instead of the drawer, and no FAB, bulk
    // selection, duplicate review or import affordances. A row tap only calls
    // onContactClick; the caller decides what picking means.
    pickerTitle: String? = null,
    onPickerBack: () -> Unit = {},
    onErrorShown: () -> Unit = {},
    onLoadMore: () -> Unit = {},
    onRefresh: () -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnBulkResultShown = rememberUpdatedState(onBulkResultShown)
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)
    val currentOnLoadMore = rememberUpdatedState(onLoadMore)
    var search by rememberSaveable { mutableStateOf(uiState.searchQuery) }
    val matchedOnByContact = remember(uiState.searchResult, uiState.searchQuery) {
        uiState.matchedOnByContact()
    }
    val customFieldByContact = remember(uiState.searchResult, uiState.searchQuery) {
        uiState.customFieldMatchByContact()
    }
    // #3647: the loaded rows plus contacts found only by a custom-field value. Pagination
    // (`lastContactIndex` below) deliberately stays on the loaded rows.
    val visibleContacts = remember(uiState) { uiState.visibleContacts() }
    // M23: inline bulk-selection mode (web parity). The selection *set* lives in the
    // ViewModel so filter changes can clear it; this flag is pure screen chrome.
    var selectMode by rememberSaveable { mutableStateOf(false) }
    // Set while a circle/tag picker dialog is open; the action it's picking
    // for (add vs remove) travels alongside it so confirming the picker can
    // set pendingAction directly (ported from the retired BulkOperationsScreen).
    var picker by remember { mutableStateOf<Pair<BulkPickerTarget, String>?>(null) }
    var pendingAction by remember { mutableStateOf<String?>(null) }
    var showEditFields by remember { mutableStateOf(false) }
    var showMergePicker by remember { mutableStateOf(false) }
    var pendingCircleId by remember { mutableStateOf<String?>(null) }
    var pendingTagId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val isPicker = pickerTitle != null

    // M9: infinite scroll — fire loadNextPage() once the user scrolls within 5 rows of the end
    // of the loaded contacts, matching ContactListViewModel.loadNextPage()'s own re-entrancy
    // guards (isLoading / isLoadingMore / hasMore), so this can fire repeatedly as the list
    // grows without risking duplicate in-flight requests.
    //
    // `remember` MUST be keyed on lastContactIndex. uiState is a plain parameter, not a State,
    // so an unkeyed `remember { derivedStateOf { ... uiState ... } }` captures the *first*
    // composition's uiState permanently — and the first composition is always the ViewModel's
    // empty initial state, pinning lastIndex at -1 and silently disabling pagination forever.
    // Only listState.layoutInfo is a real State and re-triggers the block on its own.
    val lastContactIndex = uiState.contacts.lastIndex
    val shouldLoadMore by remember(lastContactIndex) {
        derivedStateOf {
            val lastVisible =
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
                    ?: return@derivedStateOf false
            lastContactIndex >= 0 && lastVisible >= lastContactIndex - 5
        }
    }
    LaunchedEffect(shouldLoadMore, uiState.pagination.hasMore, uiState.pagination.isLoadingMore) {
        if (shouldLoadMore && uiState.pagination.hasMore && !uiState.pagination.isLoadingMore) {
            currentOnLoadMore.value()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (isPicker) {
                        AccessibleIconButton(
                            onClick = onPickerBack,
                            modifier = Modifier.testTag("picker-back")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back)
                            )
                        }
                    } else {
                        onMenuClick?.let { onMenu ->
                            AccessibleIconButton(onClick = onMenu) {
                                Icon(
                                    Icons.Outlined.Menu,
                                    contentDescription = stringResource(R.string.cd_menu)
                                )
                            }
                        }
                    }
                },
                title = {
                    when {
                        pickerTitle != null -> Text(
                            text = pickerTitle,
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() }
                        )

                        selectMode -> Text(
                            text = pluralStringResource(
                                R.plurals.contacts_selected_count,
                                uiState.selected.size,
                                uiState.selected.size
                            ),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() }
                        )

                        // Issue #1762: the search bar lives in the app bar, not
                        // in a fixed block that steals a third of the viewport.
                        else -> ThemedOutlinedTextField(
                            value = search,
                            onValueChange = {
                                search = it
                                onSearchQueryChange(it)
                            },
                            label = { Text(stringResource(R.string.contacts_search_hint)) },
                            singleLine = true,
                            leadingIcon = {
                                Icon(Icons.Outlined.Search, contentDescription = null)
                            },
                            trailingIcon = if (search.isNotEmpty()) {
                                {
                                    AccessibleIconButton(
                                        onClick = {
                                            search = ""
                                            onSearchQueryChange("")
                                        }
                                    ) {
                                        Icon(
                                            Icons.Outlined.Close,
                                            contentDescription = stringResource(
                                                R.string.contacts_clear_search
                                            )
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("contact-search")
                                // The search field is the top bar's title slot; mark
                                // it as the screen heading so TalkBack's heading
                                // navigation lands on it (#3078).
                                .semantics { heading() },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = LocalBrandBarColors.current.content,
                                unfocusedTextColor = LocalBrandBarColors.current.content,
                                focusedLabelColor = LocalBrandBarColors.current.content,
                                unfocusedLabelColor = LocalBrandBarColors.current.content,
                                focusedLeadingIconColor = LocalBrandBarColors.current.content,
                                unfocusedLeadingIconColor = LocalBrandBarColors.current.content,
                                focusedTrailingIconColor = LocalBrandBarColors.current.content,
                                unfocusedTrailingIconColor = LocalBrandBarColors.current.content,
                                cursorColor = LocalBrandBarColors.current.content,
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent
                            )
                        )
                    }
                },
                actions = {
                    if (isPicker) {
                        // Single-select picker: no bulk mode / duplicate review.
                    } else if (selectMode) {
                        TextButton(
                            onClick = onToggleSelectAll,
                            modifier = Modifier.testTag("select-all").buttonFocusRing()
                        ) {
                            Text(
                                stringResource(R.string.contacts_select_all),
                                color = LocalBrandBarColors.current.content
                            )
                        }
                        AccessibleIconButton(
                            onClick = { selectMode = false },
                            modifier = Modifier.testTag("exit-select-mode")
                        ) {
                            Icon(
                                Icons.Outlined.Close,
                                contentDescription = stringResource(
                                    R.string.contacts_exit_select_mode
                                ),
                                tint = LocalBrandBarColors.current.content
                            )
                        }
                    } else {
                        // T93: duplicate review (web's "Review duplicates"
                        // button) — only meaningful outside selection mode.
                        AccessibleIconButton(
                            onClick = onReviewDuplicates,
                            modifier = Modifier.testTag("review-duplicates")
                        ) {
                            Icon(
                                // Issue #1762: ContentCopy read as "copy"; the
                                // merge glyph names the action.
                                Icons.AutoMirrored.Outlined.MergeType,
                                contentDescription = stringResource(R.string.duplicates_title),
                                tint = LocalBrandBarColors.current.content
                            )
                        }
                        AccessibleIconButton(
                            onClick = { selectMode = true },
                            modifier = Modifier.testTag("enter-select-mode")
                        ) {
                            Icon(
                                Icons.Outlined.Checklist,
                                contentDescription = stringResource(R.string.contacts_select_mode),
                                tint = LocalBrandBarColors.current.content
                            )
                        }
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            if (!selectMode && !isPicker) {
                BrandFab(
                    onClick = onCreateContact,
                    modifier = Modifier.testTag("create-contact-fab")
                ) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.contacts_new)
                    )
                }
            }
        },
        bottomBar = {
            if (!isPicker && selectMode && uiState.selected.isNotEmpty()) {
                BulkActionBar(
                    isRunning = uiState.isBulkRunning,
                    onArchive = { pendingAction = BulkActions.ARCHIVE },
                    onUnarchive = { pendingAction = BulkActions.UNARCHIVE },
                    onDelete = { pendingAction = BulkActions.DELETE },
                    onAddCircle = { picker = BulkPickerTarget.CIRCLE to BulkActions.ADD_CIRCLE },
                    onRemoveCircle = {
                        picker = BulkPickerTarget.CIRCLE to BulkActions.REMOVE_CIRCLE
                    },
                    onAddTag = { picker = BulkPickerTarget.TAG to BulkActions.ADD_TAG },
                    onRemoveTag = { picker = BulkPickerTarget.TAG to BulkActions.REMOVE_TAG },
                    onEditFields = { showEditFields = true },
                    mergeEnabled = uiState.selected.size >= 2,
                    onMerge = { showMergePicker = true }
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (uiState.showingSavedData) SavedDataBanner(onRetry = onRefresh)
            // T87: the notes/activities section trails every state (loading/empty/error/
            // populated) as the LazyColumn's last item, so it's reachable regardless of
            // whether the contact list itself has rows — the two result sets are independent.
            RefreshableContent(
                isRefreshing = uiState.isLoading && uiState.contacts.isNotEmpty(),
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize()
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("contact-list"),
                    contentPadding = FabListContentPadding
                ) {
                    // Issue #1762: one compact, horizontally-scrollable chip row
                    // as the list's first item — it scrolls away with the rows.
                    item(key = "filters") {
                        ContactListFilterChips(
                            circles = uiState.circles,
                            circleFilter = uiState.circleFilter,
                            includeArchived = uiState.includeArchived,
                            includeFavorites = uiState.includeFavorites,
                            hasContactInfo = uiState.hasContactInfo,
                            counts = uiState.effectiveCounts(),
                            sort = uiState.sort,
                            onCircleFilterChange = onCircleFilterChange,
                            onIncludeArchivedChange = onIncludeArchivedChange,
                            onIncludeFavoritesChange = onIncludeFavoritesChange,
                            onHasContactInfoChange = onHasContactInfoChange,
                            onSortChange = onSortChange
                        )
                    }
                    val contactRow: @Composable (ContactSummary) -> Unit = { contact ->
                        ContactListItem(
                            contact = contact,
                            selected = contact.id in uiState.selected,
                            selectMode = selectMode,
                            isMe = uiState.selfContactVCardUid != null &&
                                contact.uid == uiState.selfContactVCardUid,
                            matchedOn = matchedOnByContact[contact.id].orEmpty(),
                            customFieldMatch = customFieldByContact[contact.id],
                            onToggleFavorite = { onToggleFavorite(contact) },
                            onClick = {
                                if (selectMode) {
                                    onToggleSelection(
                                        contact.id
                                    )
                                } else {
                                    onContactClick(contact.id)
                                }
                            },
                            onLongClick = {
                                if (!isPicker) {
                                    selectMode = true
                                    onToggleSelection(contact.id)
                                }
                            }
                        )
                    }
                    when {
                        uiState.isLoading && visibleContacts.isEmpty() -> item {
                            LoadingSkeleton(modifier = Modifier.testTag("contact-list-loading"))
                        }

                        // #2614: a query that matched nothing is not the onboarding state.
                        visibleContacts.isEmpty() && uiState.error == null &&
                            uiState.searchQuery.isNotBlank() -> item {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth().padding(24.dp)
                            ) {
                                EmptyState(
                                    title = stringResource(
                                        R.string.contacts_no_match,
                                        uiState.searchQuery.trim()
                                    ),
                                    actionLabel = stringResource(R.string.contacts_clear_search),
                                    onAction = {
                                        search = ""
                                        onSearchQueryChange("")
                                    }
                                )
                            }
                        }

                        visibleContacts.isEmpty() && uiState.error == null -> item {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.fillMaxWidth().padding(24.dp)
                            ) {
                                EmptyState(
                                    title = stringResource(R.string.contacts_empty),
                                    body = if (isPicker) {
                                        null
                                    } else {
                                        stringResource(
                                            R.string.contacts_empty_body
                                        )
                                    },
                                    actionLabel = if (isPicker) {
                                        null
                                    } else {
                                        stringResource(
                                            R.string.contacts_new
                                        )
                                    },
                                    onAction = if (isPicker) null else onCreateContact
                                )
                                if (!isPicker) {
                                    OutlinedButton(
                                        onClick = onImportContacts,
                                        modifier = Modifier.buttonFocusRing()
                                    ) {
                                        Text(stringResource(R.string.import_contacts_action))
                                    }
                                }
                            }
                        }

                        // With nothing to list (and no saved rows to fall back on) a failed
                        // load is the shared ErrorState; Retry re-runs the load.
                        visibleContacts.isEmpty() && uiState.error != null -> item {
                            ErrorState(error = uiState.error, onRetry = onRefresh)
                        }

                        else -> {
                            if (uiState.sort == ContactSort.NAME) {
                                // Issue #1762: sticky letter headers for the
                                // default alphabetical order (grouped by the
                                // same lastname-else-firstname key the server
                                // sorts on).
                                visibleContacts.groupBy(
                                    ::contactSectionLetter
                                ).forEach { (letter, rows) ->
                                    stickyHeader(key = "header-$letter") {
                                        Text(
                                            text = letter,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(MaterialTheme.colorScheme.surface)
                                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                                .testTag("contact-header-$letter")
                                        )
                                    }
                                    items(rows, key = { it.id }) { contact -> contactRow(contact) }
                                }
                            } else {
                                items(
                                    visibleContacts,
                                    key = { it.id }
                                ) { contact -> contactRow(contact) }
                            }
                            if (uiState.pagination.isLoadingMore) {
                                item {
                                    Box(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(32.dp).align(Alignment.Center)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item {
                        SearchNotesActivitiesSection(
                            query = uiState.searchQuery,
                            searchResult = uiState.searchResult,
                            onContactClick = onContactClick
                        )
                        SearchEntitiesSection(
                            entities = uiState.searchResult?.entities.orEmpty(),
                            onOpenEntity = onOpenEntity
                        )
                    }
                }
            }
        }
    }

    picker?.let { (target, action) ->
        val names: List<Pair<String, String>> = when (target) {
            BulkPickerTarget.CIRCLE -> uiState.circles.map { it.id to it.name }
            BulkPickerTarget.TAG -> uiState.tags.map { it.id to it.name }
        }
        AlertDialog(
            onDismissRequest = { picker = null },
            title = {
                Text(
                    stringResource(
                        if (target ==
                            BulkPickerTarget.CIRCLE
                        ) {
                            R.string.bulk_pick_circle
                        } else {
                            R.string.bulk_pick_tag
                        }
                    )
                )
            },
            text = {
                if (names.isEmpty()) {
                    Text(
                        stringResource(
                            if (target ==
                                BulkPickerTarget.CIRCLE
                            ) {
                                R.string.bulk_no_circles
                            } else {
                                R.string.bulk_no_tags
                            }
                        )
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(names, key = { it.first }) { (id, name) ->
                            Text(
                                text = name,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRing(placement = FocusRingPlacement.Row)
                                    .clickable {
                                        when (target) {
                                            BulkPickerTarget.CIRCLE -> pendingCircleId = id
                                            BulkPickerTarget.TAG -> pendingTagId = id
                                        }
                                        pendingAction = action
                                        picker = null
                                    }
                                    .padding(vertical = 12.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { picker = null }, modifier = Modifier.buttonFocusRing()) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showMergePicker && uiState.selected.size >= 2) {
        val selectedIds = uiState.selected.toList()
        BulkMergePrimaryDialog(
            candidates = selectedIds.map { id ->
                id to (
                    visibleContacts.firstOrNull { it.id == id }?.displayName.orEmpty()
                    )
            },
            onContinue = { primary ->
                showMergePicker = false
                onMergeSelected(primary, selectedIds.filter { it != primary })
            },
            onDismiss = { showMergePicker = false }
        )
    }

    if (showEditFields) {
        BulkEditFieldsDialog(
            selectedCount = uiState.selected.size,
            onApply = { values, clear ->
                onRunBulkFieldEdit(values, clear)
                showEditFields = false
            },
            onDismiss = { showEditFields = false }
        )
    }

    pendingAction?.let { action ->
        AlertDialog(
            onDismissRequest = {
                pendingAction = null
                pendingCircleId = null
                pendingTagId = null
            },
            title = { Text(stringResource(R.string.bulk_confirm_title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.bulk_confirm_body,
                        uiState.selected.size,
                        uiState.selected.size
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRunBulkAction(action, pendingCircleId, pendingTagId)
                        pendingAction = null
                        pendingCircleId = null
                        pendingTagId = null
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingAction = null
                        pendingCircleId = null
                        pendingTagId = null
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // With nothing listed the error is the list's ErrorState (and its Retry); a toast that clears
    // the error on dismissal would take that state away again (and flip it to the empty state).
    uiState.error?.takeIf { uiState.contacts.isNotEmpty() }?.let { error ->
        val message = error.localizedMessage()
        LaunchedEffect(message) {
            snackbarHostState.showErrorSnackbar(message)
            currentOnErrorShown.value()
        }
    }

    uiState.bulkResult?.let { result ->
        val message = pluralStringResource(
            R.plurals.bulk_result,
            result.succeeded,
            result.succeeded,
            result.failed
        )
        LaunchedEffect(result) {
            snackbarHostState.showSnackbar(message)
            currentOnBulkResultShown.value()
        }
    }
}

/**
 * M23: which circle/tag-scoped action a picker dialog is choosing an id for.
 * Archive/unarchive/delete need no id and skip the picker, going straight to
 * the existing confirm dialog.
 */
private enum class BulkPickerTarget { CIRCLE, TAG }

/**
 * Issue #1762: one compact chip row — favorites, archived, circle filter and
 * sort — rendered as the list's first item so it scrolls away with the rows.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContactListFilterChips(
    circles: List<Circle>,
    circleFilter: String?,
    includeArchived: Boolean,
    includeFavorites: Boolean,
    hasContactInfo: Boolean,
    counts: ContactCounts?,
    sort: ContactSort,
    onCircleFilterChange: (String?) -> Unit,
    onIncludeArchivedChange: (Boolean) -> Unit,
    onIncludeFavoritesChange: (Boolean) -> Unit,
    onHasContactInfoChange: (Boolean) -> Unit,
    onSortChange: (ContactSort) -> Unit
) {
    var circleExpanded by remember { mutableStateOf(false) }
    var sortExpanded by remember { mutableStateOf(false) }
    val allSelected = !includeFavorites && !hasContactInfo

    val allLabel = if (counts == null) {
        stringResource(R.string.contacts_filter_all)
    } else {
        pluralStringResource(R.plurals.contacts_count_all, counts.all, counts.all)
    }
    val favoritesLabel = if (counts == null) {
        stringResource(R.string.contacts_show_favorites)
    } else {
        pluralStringResource(R.plurals.contacts_count_favorites, counts.favorites, counts.favorites)
    }
    val contactInfoLabel = if (counts == null) {
        stringResource(R.string.contacts_filter_has_contact_info)
    } else {
        pluralStringResource(
            R.plurals.contacts_count_has_contact_info,
            counts.hasContactInfo,
            counts.hasContactInfo
        )
    }

    val allDescription = stringResource(
        R.string.contacts_filter_chip_description,
        allLabel,
        stringResource(
            if (allSelected) {
                R.string.contacts_filter_selected
            } else {
                R.string.contacts_filter_not_selected
            }
        )
    )
    val favoritesDescription = stringResource(
        R.string.contacts_filter_chip_description,
        favoritesLabel,
        stringResource(
            if (includeFavorites) {
                R.string.contacts_filter_selected
            } else {
                R.string.contacts_filter_not_selected
            }
        )
    )
    val contactInfoDescription = stringResource(
        R.string.contacts_filter_chip_description,
        contactInfoLabel,
        stringResource(
            if (hasContactInfo) {
                R.string.contacts_filter_selected
            } else {
                R.string.contacts_filter_not_selected
            }
        )
    )

    AppSurface(
        // 8dp, not the 16dp card margin: AppSurface adds 12dp inside, and on a narrow screen
        // anything more pushes the circle chip fully off the visible edge of the scroll row.
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        variant = SurfaceVariant.Panel
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Issue #3258: All clears both quick filters. A zero count is
            // disabled but keeps its 0 so an empty result is legible.
            FilterChip(
                selected = allSelected,
                onClick = {
                    onIncludeFavoritesChange(false)
                    onHasContactInfoChange(false)
                },
                enabled = counts?.all != 0,
                label = { Text(allLabel) },
                modifier = Modifier
                    .testTag("all-toggle")
                    .semantics {
                        contentDescription = allDescription
                        toggleableState = ToggleableState(allSelected)
                    }.focusRing()
            )
            FilterChip(
                selected = includeFavorites,
                onClick = { onIncludeFavoritesChange(!includeFavorites) },
                enabled = counts?.favorites != 0,
                label = { Text(favoritesLabel) },
                modifier = Modifier
                    .testTag("favorites-toggle")
                    .semantics {
                        contentDescription = favoritesDescription
                        toggleableState = ToggleableState(includeFavorites)
                    }.focusRing()
            )
            FilterChip(
                selected = hasContactInfo,
                onClick = { onHasContactInfoChange(!hasContactInfo) },
                enabled = counts?.hasContactInfo != 0,
                label = { Text(contactInfoLabel) },
                modifier = Modifier
                    .testTag("has-contact-info-toggle")
                    .semantics {
                        contentDescription = contactInfoDescription
                        toggleableState = ToggleableState(hasContactInfo)
                    }.focusRing()
            )
            FilterChip(
                selected = includeArchived,
                onClick = { onIncludeArchivedChange(!includeArchived) },
                label = { Text(stringResource(R.string.contacts_show_archived)) },
                modifier = Modifier
                    .testTag("archived-toggle")
                    .semantics { toggleableState = ToggleableState(includeArchived) }.focusRing()
            )
            Box {
                FilterChip(
                    selected = circleFilter != null,
                    onClick = { circleExpanded = true },
                    label = { Text(circleFilter ?: stringResource(R.string.contacts_all_circles)) },
                    trailingIcon = { Icon(Icons.Outlined.ExpandMore, contentDescription = null) },
                    modifier = Modifier.testTag("circle-filter").focusRing()
                )
                DropdownMenu(
                    expanded = circleExpanded,
                    onDismissRequest = { circleExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.contacts_all_circles)) },
                        onClick = {
                            circleExpanded = false
                            onCircleFilterChange(null)
                        },
                        modifier = Modifier.menuItemFocusRing()
                    )
                    circles.forEach { circle ->
                        DropdownMenuItem(
                            text = { Text(circle.name) },
                            onClick = {
                                circleExpanded = false
                                onCircleFilterChange(circle.name)
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
            }
            Box {
                FilterChip(
                    selected = false,
                    onClick = { sortExpanded = true },
                    label = {
                        Text(stringResource(R.string.contacts_sort_label, sortLabel(sort)))
                    },
                    trailingIcon = { Icon(Icons.Outlined.ExpandMore, contentDescription = null) },
                    modifier = Modifier.testTag("sort-filter").focusRing()
                )
                DropdownMenu(
                    expanded = sortExpanded,
                    onDismissRequest = { sortExpanded = false }
                ) {
                    ContactSort.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(sortLabel(option)) },
                            onClick = {
                                sortExpanded = false
                                onSortChange(option)
                            },
                            modifier = Modifier.testTag("sort-option-${option.preferenceValue}").menuItemFocusRing()
                        )
                    }
                }
            }
        }
    }
}

/** Display label for the sort control. */
@Composable
private fun sortLabel(sort: ContactSort): String = when (sort) {
    ContactSort.NAME -> stringResource(R.string.contacts_sort_name)
    ContactSort.RECENTLY_CONTACTED -> stringResource(R.string.contacts_sort_recently_contacted)
    ContactSort.RECENTLY_ADDED -> stringResource(R.string.contacts_sort_recently_added)
}

/**
 * Sticky-header letter for the default name order, derived from the same
 * lastname-else-firstname key the backend's sort_name uses. Non-letter
 * leading characters (a number, an emoji) group under "#".
 */
private fun contactSectionLetter(contact: ContactSummary): String {
    val key = sequenceOf(contact.lastname, contact.firstname, contact.fn)
        .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
        .firstOrNull()
        ?: return "#"
    val first = key.first()
    return if (first.isLetter()) first.uppercaseChar().toString() else "#"
}

/**
 * M23: the inline bulk-action bar shown under selection mode (web's BulkActionsBar).
 * The action row is a horizontalScroll'd Row of eight buttons, so the later ones
 * (tag actions) sit off the initial viewport — tests must performScrollTo() first.
 */
@Composable
private fun BulkActionBar(
    isRunning: Boolean,
    onArchive: () -> Unit,
    onUnarchive: () -> Unit,
    onDelete: () -> Unit,
    onAddCircle: () -> Unit,
    onRemoveCircle: () -> Unit,
    onAddTag: () -> Unit,
    onRemoveTag: () -> Unit,
    onEditFields: () -> Unit,
    mergeEnabled: Boolean,
    onMerge: () -> Unit
) {
    AppSurface(
        // #2605: the app is edge-to-edge; inset the bar so the actions sit above the system
        // navigation bar.
        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(
            horizontal = 16.dp,
            vertical = 8.dp
        ),
        variant = SurfaceVariant.Inset
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            TextButton(
                onClick = onArchive,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-archive").buttonFocusRing()
            ) {
                Text(stringResource(R.string.bulk_archive))
            }
            TextButton(
                onClick = onUnarchive,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-unarchive").buttonFocusRing()
            ) {
                Text(stringResource(R.string.bulk_unarchive))
            }
            TextButton(
                onClick = onDelete,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-delete").buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_delete))
            }
            TextButton(
                onClick = onAddCircle,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-add-circle").buttonFocusRing()
            ) {
                Text(stringResource(R.string.bulk_add_circle))
            }
            TextButton(
                onClick = onRemoveCircle,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-remove-circle").buttonFocusRing()
            ) {
                Text(stringResource(R.string.bulk_remove_circle))
            }
            TextButton(
                onClick = onAddTag,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-add-tag").buttonFocusRing()
            ) {
                Text(stringResource(R.string.bulk_add_tag))
            }
            TextButton(
                onClick = onRemoveTag,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-remove-tag").buttonFocusRing()
            ) {
                Text(stringResource(R.string.bulk_remove_tag))
            }
            TextButton(
                onClick = onEditFields,
                enabled = !isRunning,
                modifier = Modifier.testTag("bulk-edit-fields").buttonFocusRing()
            ) {
                Text(stringResource(R.string.bulk_edit_fields))
            }
            // #2212: merge needs two or more selected contacts (web parity).
            TextButton(
                onClick = onMerge,
                enabled = !isRunning && mergeEnabled,
                modifier = Modifier.testTag("bulk-merge").buttonFocusRing()
            ) {
                Text(stringResource(R.string.merge_commit))
            }
        }
    }
}

/**
 * #2212: asks which of the selected contacts survives a bulk merge. The first selected
 * contact is preselected (web's BulkMergeDialog defaults the same way).
 */
@Composable
private fun BulkMergePrimaryDialog(
    candidates: List<Pair<Int, String>>,
    onContinue: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    var primary by remember { mutableStateOf(candidates.first().first) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.duplicates_merge_title)) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                candidates.forEach { (id, name) ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRing()
                            .selectionIndicator(primary == id)
                            .selectable(
                                selected = primary == id,
                                onClick = { primary = id },
                                role = Role.RadioButton
                            )
                            .testTag("bulk-merge-primary-$id")
                    ) {
                        RadioButton(
                            selected = primary == id,
                            onClick = null,
                            modifier = Modifier.focusRing(shape = CircleShape)
                        )
                        Text(name, modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onContinue(primary) },
                modifier = Modifier.testTag("bulk-merge-continue").buttonFocusRing()
            ) {
                Text(stringResource(R.string.merge_commit))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("bulk-merge-cancel").buttonFocusRing()
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContactListItem(
    contact: ContactSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    selectMode: Boolean = false,
    // T90 / issue #831: whether this row is the caller's self-contact
    // pointer — drives the "You" badge (web parity).
    isMe: Boolean = false,
    // #2630: the fields the active search matched on this contact (backend `matched_on`);
    // empty when not searching or the server did not say.
    matchedOn: List<String> = emptyList(),
    // #3360: the custom field the search matched (label, plus an excerpt only for a normal field).
    customFieldMatch: CustomFieldMatch? = null,
    // Issue #212: the per-row favorite toggle (web #173). Tapping the star
    // must never navigate into the detail page — the nested clickable's own
    // handler consumes the tap before the row's combinedClickable sees it
    // (Compose's stopPropagation equivalent).
    onToggleFavorite: () -> Unit = {},
    onLongClick: () -> Unit = onClick
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .selectionIndicator(selected && selectMode)
            .combinedClickable(
                onClick = onClick,
                // #214/#210: without onClickLabel/onLongClickLabel the long-press
                // is invisible in the semantics tree (long-clickable=true with no
                // description of what it does) — unreachable by TalkBack's
                // actions menu and by switch access. onClickLabel replaces the
                // generic "double-tap to activate" with something that says what
                // tapping actually does — which, per the caller's onClick wiring
                // (ContactListScreenContent), is "toggle selection" in select
                // mode and "open the contact" otherwise; a single static label
                // would announce the wrong action in one of the two modes.
                onClickLabel = if (selectMode) {
                    stringResource(R.string.contacts_row_select_action)
                } else {
                    stringResource(R.string.contacts_open_contact)
                },
                onLongClick = onLongClick,
                onLongClickLabel = stringResource(R.string.contacts_row_select_action)
            )
            // #214: the row's own combinedClickable above carries no Role or
            // checked state, and the Checkbox below is decorative
            // (onCheckedChange = null) — without this, TalkBack lost the
            // selected/unselected announcement entirely in select mode, not
            // just its label. Only the checkbox's Role/state, not its click
            // handling, needs to live on the row.
            .then(
                if (selectMode) {
                    Modifier.semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(selected)
                    }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (selectMode) {
            // #214: a bare Checkbox has no text/contentDescription of its own,
            // and (as an independently screen-reader-focusable nested
            // clickable) it never picks up the row's merged name either — it
            // would announce with no label. The row's own combinedClickable
            // above already toggles selection on tap, so the checkbox here is
            // purely a visual indicator; onCheckedChange = null makes that
            // decorative status explicit instead of adding a second,
            // unlabeled way to trigger the same action.
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                modifier = Modifier.focusRing()
            )
        }
        ContactAvatar(
            photoUri = contact.photoThumbnail,
            contentDescription = stringResource(
                R.string.contacts_photo_description,
                contact.displayName
            ),
            size = 40.dp,
            seed = contact.id.toString(),
            givenName = contact.firstname,
            familyName = contact.lastname,
            name = contact.displayName
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = contact.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isMe) {
                    // T90 / issue #831: being yourself is not a status condition,
                    // and issue #1754: a disabled AssistChip renders at 38% opacity
                    // (failing contrast) and is announced as "disabled". A neutral
                    // outlined label with no click semantics reads as a badge.
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        // mergeDescendants makes the badge its own semantics
                        // boundary: without it the row's combinedClickable merges
                        // the label away (and TalkBack reads it as part of the row).
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("you-badge-${contact.id}")
                    ) {
                        Text(
                            text = stringResource(R.string.contact_you_badge),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            // Issue #1754: the list endpoint sends "" (not null) for a missing
            // email/phone, and listOfNotNull only drops nulls — an email-only
            // contact rendered a dangling " · ". Filter blanks before joining.
            val subtitle = listOfNotNull(
                contact.primaryEmail?.takeIf { it.isNotBlank() },
                contact.primaryPhone?.takeIf { it.isNotBlank() }
            ).joinToString(" · ")
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            searchMatchedOnLabel(matchedOn)?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            SearchCustomFieldMatchLines(customFieldMatch)
        }
        // Issue #212: the always-visible star toggle. Filled when favorite,
        // outlined otherwise; labeled with the contact's name so TalkBack
        // announces who it acts on (web's aria-label does the same).
        AccessibleIconButton(
            onClick = onToggleFavorite,
            modifier = Modifier.testTag("favorite-${contact.id}").keepClearOfFabOnFocus()
        ) {
            Icon(
                imageVector = if (contact.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                contentDescription = stringResource(
                    if (contact.isFavorite) R.string.contacts_unfavorite_contact else R.string.contacts_favorite_contact,
                    contact.displayName
                ),
                tint = if (contact.isFavorite) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

/**
 * T87: the cross-entity (notes/activities) half of the folded search, below the contact list.
 * Collapsed by default and re-collapses on every new [query] — a stale expanded panel left open
 * across a query change would show the old query's hits, matching web's `SearchNotesActivities`.
 * Renders nothing when [searchResult] is null (no query, below the two-character gate, or the
 * request failed — see `ContactListViewModel.loadCrossEntitySearch`'s doc comment) or empty.
 */
@Composable
private fun SearchNotesActivitiesSection(
    query: String,
    searchResult: SearchResult?,
    onContactClick: (Int) -> Unit
) {
    if (searchResult == null) return
    val notes = searchResult.notes
    val activities = searchResult.activities
    val total = notes.size + activities.size
    val resolvedRelation = searchResult.resolvedRelation
    if (resolvedRelation.isNullOrBlank() && total == 0) return

    var expanded by remember(query) { mutableStateOf(false) }

    Column(modifier = Modifier.padding(top = 8.dp)) {
        if (!resolvedRelation.isNullOrBlank()) {
            AppCard(
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Text(
                    text = stringResource(
                        R.string.contacts_search_resolved_relation,
                        resolvedRelation
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        if (total > 0) {
            AppCard(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRing(MaterialTheme.shapes.medium, FocusRingPlacement.Inside)
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.contacts_search_results_header,
                                total,
                                total
                            ),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = stringResource(R.string.contacts_search_results_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null
                    )
                }
                if (expanded) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        if (notes.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.contacts_search_notes_group),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            notes.forEach { note ->
                                SearchNoteRow(note = note, onContactClick = onContactClick)
                            }
                        }
                        if (activities.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.contacts_search_activities_group),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(
                                    top = if (notes.isNotEmpty()) 8.dp else 0.dp
                                )
                            )
                            activities.forEach { activity ->
                                SearchActivityRow(
                                    activity = activity,
                                    onContactClick = onContactClick
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** #2499: reusable entities (organisations, places, pets) matched by name; web's fourth tab. */
@Composable
private fun SearchEntitiesSection(entities: List<SearchEntityHit>, onOpenEntity: (String) -> Unit) {
    if (entities.isEmpty()) return
    AppCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("search-entities")
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Text(
                text = stringResource(R.string.contacts_search_entities_group),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            entities.forEach { hit ->
                ListItem(
                    headlineContent = { Text(hit.name) },
                    supportingContent = {
                        Column {
                            Text(stringResource(entityKindOneRes(hit.kind)))
                            searchMatchedOnLabel(hit.matchedOn)?.let { Text(it) }
                            SearchCustomFieldMatchLines(hit.customFieldMatch())
                        }
                    },
                    modifier = Modifier
                        .focusRing(placement = FocusRingPlacement.Inside)
                        .clickable { onOpenEntity(hit.id) }
                )
            }
        }
    }
}

@Composable
private fun SearchNoteRow(note: SearchNoteHit, onContactClick: (Int) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(text = note.content.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 4.dp)
        ) {
            val contactId = note.contactId
            val contactName = note.contactName
            if (contactId != null && !contactName.isNullOrBlank()) {
                AssistChip(
                    onClick = { onContactClick(contactId) },
                    label = { Text(contactName) },
                    modifier = Modifier.focusRing()
                )
            } else {
                AssistChip(
                    onClick = {},
                    enabled = false,
                    label = { Text(stringResource(R.string.contacts_search_unfiled)) },
                    modifier = Modifier.focusRing()
                )
            }
            note.date?.let {
                DateFormat.formatTimestamp(
                    it,
                    LocalDateFormat.current
                )
            }?.takeIf { it.isNotBlank() }?.let { date ->
                Text(
                    text = date,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SearchActivityRow(activity: SearchActivityHit, onContactClick: (Int) -> Unit) {
    // "Navigate to theirs" (T87 spec): an activity's own detail screen doesn't exist yet
    // (M9), so a hit navigates to its first participant's contact detail instead — the same
    // destination tapping that contact anywhere else in the app reaches.
    val firstContactId = activity.contacts?.firstOrNull()?.id
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .let {
                if (firstContactId != null) {
                    it.focusRing(placement = FocusRingPlacement.Inside).clickable {
                        onContactClick(
                            firstContactId
                        )
                    }
                } else {
                    it
                }
            }
            .padding(vertical = 6.dp)
    ) {
        Text(text = activity.title.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        activity.date?.let {
            DateFormat.formatTimestamp(
                it,
                LocalDateFormat.current
            )
        }?.takeIf { it.isNotBlank() }?.let { date ->
            Text(
                text = date,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * "Matched in <field label>" plus, for a normal field only, the excerpt (#3360). The lines sit in
 * the clickable row, which merges its descendants, so TalkBack reads the reason with the row.
 */
@Composable
internal fun SearchCustomFieldMatchLines(match: CustomFieldMatch?) {
    if (match == null) return
    Column {
        Text(
            text = stringResource(R.string.contacts_search_matched_in_field, match.label),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("search-custom-field-label")
        )
        match.excerpt?.let { excerpt ->
            Text(
                text = excerpt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("search-custom-field-excerpt")
            )
        }
    }
}

@StringRes
internal fun searchMatchFieldRes(token: String): Int? = when (token) {
    "name" -> R.string.contacts_search_matched_field_name
    "organization" -> R.string.contacts_search_matched_field_organization
    "email" -> R.string.contacts_search_matched_field_email
    "phone" -> R.string.contacts_search_matched_field_phone
    "address" -> R.string.contacts_search_matched_field_address
    else -> null
}

/**
 * "Matched on name, email" (#2630): why a search hit matched. Tokens this app does not know (a
 * newer server) are dropped; null when nothing is left, so no line shows.
 */
@Composable
internal fun searchMatchedOnLabel(matchedOn: List<String>?): String? {
    val fields = matchedOn.orEmpty().mapNotNull { searchMatchFieldRes(it) }
        .map { stringResource(it) }
    if (fields.isEmpty()) return null
    return stringResource(R.string.contacts_search_matched_on, fields.joinToString(", "))
}
