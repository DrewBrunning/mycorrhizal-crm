package com.mycorrhizal.crm.feature.network

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.ContactSummary
import com.mycorrhizal.crm.model.network.GraphChain
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.DeceasedDot
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.HealthScoreDot
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.entityRoleLabelRes
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.healthBandLabel
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.relationshipRoleLabel
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.isServerFeatureSupported

/**
 * M14: the ego-centric network list over `GET /graph/connections` (the design
 * that replaced the force-graph — see the ticket). A depth-grouped, readable
 * path per reachable contact; every row is a real focusable list item, so the
 * whole surface is TalkBack-traversable, which a drawn graph never is.
 */
@Composable
fun NetworkScreen(
    showMenu: Boolean = false,
    onBack: () -> Unit = {},
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    onOpenContact: (Int) -> Unit = {},
    // Issue #2651: the entity overlay rows open the entity page.
    onOpenEntity: (String) -> Unit = {},
    viewModel: NetworkViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    NetworkScreenContent(
        uiState = state,
        showMenu = showMenu,
        onBack = onBack,
        onMenuClick = onMenuClick,
        onOpenContact = onOpenContact,
        onDepthChange = viewModel::setDepth,
        onRelationInputChange = viewModel::onRelationInputChange,
        onRelationApply = viewModel::applyRelation,
        onCircleSelect = viewModel::selectCircle,
        onOpenPicker = viewModel::openPicker,
        onClosePicker = viewModel::closePicker,
        onSearchContacts = viewModel::searchContacts,
        onSelectFrom = viewModel::selectFrom,
        onErrorShown = viewModel::onErrorShown,
        onRefresh = viewModel::load,
        onToggleEntities = viewModel::setShowEntities,
        onOpenEntity = onOpenEntity
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkScreenContent(
    uiState: NetworkUiState,
    showMenu: Boolean,
    onBack: () -> Unit,
    // Issue #150: see NetworkScreen — null hides the hamburger.
    onMenuClick: (() -> Unit)?,
    onOpenContact: (Int) -> Unit,
    onDepthChange: (Int) -> Unit,
    onRelationInputChange: (String) -> Unit,
    onRelationApply: () -> Unit,
    onCircleSelect: (String?) -> Unit,
    onOpenPicker: () -> Unit,
    onClosePicker: () -> Unit,
    onSearchContacts: (String) -> Unit,
    onSelectFrom: (ContactSummary) -> Unit,
    onErrorShown: () -> Unit,
    modifier: Modifier = Modifier,
    onRefresh: () -> Unit = {},
    // Issue #2302: the opt-in entity overlay toggle.
    onToggleEntities: (Boolean) -> Unit = {},
    // Issue #2651: tapping an overlay row opens the entity page.
    onOpenEntity: (String) -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (showMenu) {
                        onMenuClick?.let { onMenu ->
                            AccessibleIconButton(onClick = onMenu) {
                                Icon(
                                    imageVector = Icons.Outlined.Menu,
                                    contentDescription = stringResource(R.string.cd_menu)
                                )
                            }
                        }
                    } else {
                        AccessibleIconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back)
                            )
                        }
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.nav_network),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (uiState.isLoading) {
                // Loading first so the "no starting contact" prompt doesn't
                // flash while the self contact / initial record is resolving.
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    LoadingSkeleton()
                }
            } else if (!uiState.hasFrom && uiState.error != null) {
                // Issue #2629: the starting contact failed to load (offline, 404, server error):
                // the real reason with Retry, not "no VCard UID" and not the bare picker prompt.
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    ErrorState(error = uiState.error, onRetry = onRefresh)
                }
            } else if (!uiState.hasFrom) {
                // No starting contact yet (drawer entry without a self contact)
                // — or a hard start error like "no VCard UID", which is shown
                // above the picker affordance so the user can recover.
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        val startError = uiState.errorRes?.let { stringResource(it) }
                        if (startError != null) {
                            Text(
                                text = startError,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.semantics {
                                    liveRegion = LiveRegionMode.Assertive
                                }
                            )
                        }
                        Text(
                            text = stringResource(R.string.network_pick_prompt),
                            style = MaterialTheme.typography.bodyLarge
                        )
                        OutlinedButton(
                            onClick = onOpenPicker,
                            modifier = Modifier.buttonFocusRing()
                        ) {
                            Text(stringResource(R.string.network_pick_button))
                        }
                    }
                }
            } else {
                NetworkControls(
                    uiState = uiState,
                    onOpenPicker = onOpenPicker,
                    onDepthChange = onDepthChange,
                    onRelationInputChange = onRelationInputChange,
                    onRelationApply = onRelationApply,
                    onCircleSelect = onCircleSelect,
                    onToggleEntities = onToggleEntities
                )
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    RefreshableContent(
                        isRefreshing = uiState.isLoading && uiState.allChains.isNotEmpty(),
                        onRefresh = onRefresh,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        when {
                            uiState.isLoading && uiState.allChains.isEmpty() -> LoadingSkeleton()

                            // The entity overlay renders inside the list, so an empty
                            // traversal still shows it when the toggle is on.
                            uiState.groupedChains.isEmpty() && uiState.error == null &&
                                !uiState.showEntities ->
                                EmptyState(
                                    title = stringResource(R.string.network_empty),
                                    body = stringResource(R.string.network_empty_body)
                                )

                            uiState.groupedChains.isEmpty() && uiState.error != null &&
                                !uiState.showEntities ->
                                ErrorState(error = uiState.error, onRetry = onRefresh)

                            else -> NetworkList(
                                uiState = uiState,
                                onRefresh = onRefresh,
                                onOpenContact = onOpenContact,
                                onOpenEntity = onOpenEntity
                            )
                        }
                    }
                }
            }
        }
    }

    // The snackbar is for fetch failures that leave non-empty rows on screen.
    // With the entity overlay on, NetworkList renders a compact inline error
    // (the overlay must stay visible), so don't also announce it in a snackbar.
    if (!uiState.showEntities && uiState.groupedChains.isNotEmpty()) {
        uiState.error?.let { error ->
            val message = error.localizedMessage()
            LaunchedEffect(message) {
                snackbarHostState.showErrorSnackbar(message)
                currentOnErrorShown.value()
            }
        }
    }

    if (uiState.pickerOpen) {
        ContactPickerDialog(
            uiState = uiState,
            onDismiss = onClosePicker,
            onSearch = onSearchContacts,
            onSelect = onSelectFrom
        )
    }
}

/** The "start from", depth, relation and circle controls above the list. */
@Composable
private fun NetworkControls(
    uiState: NetworkUiState,
    onOpenPicker: () -> Unit,
    onDepthChange: (Int) -> Unit,
    onRelationInputChange: (String) -> Unit,
    onRelationApply: () -> Unit,
    onCircleSelect: (String?) -> Unit,
    onToggleEntities: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Start from row.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.network_start_from),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    // Issue #1768: never show the raw vCard UID as a name.
                    text = uiState.fromName.ifBlank { null } ?: stringResource(
                        R.string.contact_unknown
                    ),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(onClick = onOpenPicker, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.network_change))
            }
        }

        // Depth stepper (1..3, default 2 — the design's mobile range).
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.network_depth),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            DEPTHS.forEach { depth ->
                FilterChip(
                    selected = uiState.depth == depth,
                    onClick = { onDepthChange(depth) },
                    label = { Text(depth.toString()) },
                    modifier = Modifier.testTag("depth-$depth").focusRing()
                )
            }
            if (uiState.circles.isNotEmpty()) {
                Spacer(modifier = Modifier.weight(1f))
                CircleFilter(uiState = uiState, onCircleSelect = onCircleSelect)
            }
        }

        // Relation filter (free text — token or synonym, passed straight through).
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ThemedOutlinedTextField(
                value = uiState.relationInput,
                onValueChange = onRelationInputChange,
                label = { Text(stringResource(R.string.network_relation)) },
                placeholder = { Text(stringResource(R.string.network_relation_hint)) },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onRelationApply,
                modifier = Modifier.testTag("relation-apply").buttonFocusRing()
            ) {
                Text(stringResource(R.string.network_relation_apply))
            }
        }

        // Issue #2302 (ADR 0043 decision 2): organisations, places and pets are an opt-in,
        // read-only overlay: off by default, never part of the traversal below.
        // Issue #2527: the overlay reads `/graph?include_entities` and needs a v1.7.0 server.
        if (isServerFeatureSupported(ServerFeature.ENTITIES)) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .focusRing()
                    .toggleable(
                        value = uiState.showEntities,
                        role = Role.Switch,
                        onValueChange = onToggleEntities
                    )
                    .testTag("network-entities-toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.network_entities_toggle),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = uiState.showEntities,
                    onCheckedChange = null,
                    modifier = Modifier.focusRing(shape = CircleShape)
                )
            }
        }
    }
}

@Composable
private fun CircleFilter(uiState: NetworkUiState, onCircleSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selectedName = uiState.circles.find { it.id == uiState.selectedCircleId }?.name
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.testTag("circle-filter").buttonFocusRing()
        ) {
            Text(
                text = selectedName ?: stringResource(R.string.network_all_circles),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.network_all_circles)) },
                onClick = {
                    expanded = false
                    onCircleSelect(null)
                },
                modifier = Modifier.menuItemFocusRing()
            )
            uiState.circles.forEach { circle ->
                DropdownMenuItem(
                    text = { Text(circle.name) },
                    onClick = {
                        expanded = false
                        onCircleSelect(circle.id)
                    },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}

@Composable
private fun NetworkList(
    uiState: NetworkUiState,
    onRefresh: () -> Unit,
    onOpenContact: (Int) -> Unit,
    onOpenEntity: (String) -> Unit
) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        // With the entity overlay on, a failed traversal cannot take over the
        // whole screen (that would hide the overlay), and the snackbar is
        // suppressed for this branch. Keep the failure reason and Retry inline
        // above the rows the user can still see.
        if (uiState.showEntities) {
            uiState.error?.let { error ->
                item(key = "traversal-error") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(
                            horizontal = 16.dp,
                            vertical = 8.dp
                        )
                    ) {
                        Text(
                            text = error.localizedMessage(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                        )
                        TextButton(onClick = onRefresh, modifier = Modifier.buttonFocusRing()) {
                            Text(stringResource(R.string.action_retry))
                        }
                    }
                }
            }
        }
        DEPTHS.forEach { depth ->
            val chains = uiState.groupedChains[depth].orEmpty()
            if (chains.isNotEmpty()) {
                item(key = "header-$depth") {
                    Text(
                        text = if (depth == 1) {
                            stringResource(R.string.network_direct)
                        } else {
                            pluralStringResource(R.plurals.network_hops, depth, depth)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
                items(
                    chains,
                    key = { it.targetVCardUid.ifBlank { it.targetId.toString() } }
                ) { chain ->
                    NetworkRow(chain = chain, onOpenContact = onOpenContact)
                }
            }
        }
        if (uiState.showEntities) entityOverlayItems(uiState, onOpenEntity)
    }
}

/**
 * The entity section: a square (not round) icon tile, listing the in-scope contacts each one is
 * linked to. A row opens the entity's page (#2651); nothing is edited from the graph.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.entityOverlayItems(
    uiState: NetworkUiState,
    onOpenEntity: (String) -> Unit
) {
    item(key = "entities-header") {
        Text(
            text = stringResource(R.string.contact_entities),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
    when {
        uiState.entitiesLoading && uiState.entityOverlay.isEmpty() -> item(
            key = "entities-loading"
        ) {
            LoadingSkeleton(rows = 2)
        }

        uiState.entitiesFailed -> item(key = "entities-failed") {
            Text(
                text = stringResource(R.string.network_entities_failed),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        uiState.entityOverlay.isEmpty() -> item(key = "entities-empty") {
            Text(
                text = stringResource(R.string.network_entities_empty),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        else -> items(uiState.entityOverlay, key = { it.node.id }) { row ->
            EntityOverlayRowView(row) { onOpenEntity(row.node.id.removePrefix("e-")) }
        }
    }
}

@Composable
private fun EntityOverlayRowView(row: EntityOverlayRow, onOpen: () -> Unit) {
    val kindLabel = stringResource(
        when (row.node.kind) {
            "place" -> R.string.shared_entities_kind_one_place
            "pet" -> R.string.shared_entities_kind_one_pet
            else -> R.string.shared_entities_kind_one_organisation
        }
    )
    // #2946: the contact's role ("Employee") when the link has one, else the entity's kind.
    val roleLabels = row.roles.map { role ->
        entityRoleLabelRes(row.node.kind, role)?.let { stringResource(it) } ?: role
    }
    val roleOrKind = roleLabels.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: kindLabel
    val description = stringResource(
        R.string.network_entities_description,
        row.node.label,
        kindLabel
    )
    Row(
        modifier = Modifier.fillMaxWidth()
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(
                onClickLabel = stringResource(R.string.shared_entities_open, row.node.label),
                role = Role.Button,
                onClick = onOpen
            )
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .testTag("network-entity-${row.node.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Surface(
            shape = MaterialTheme.shapes.extraSmall,
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
        ) {
            Icon(
                imageVector = when (row.node.kind) {
                    "place" -> Icons.Outlined.Place
                    "pet" -> Icons.Outlined.Pets
                    else -> Icons.Outlined.Business
                },
                contentDescription = null,
                modifier = Modifier.padding(8.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = row.node.label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = listOf(roleOrKind, row.contactNames.joinToString(", "))
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * One reachable contact. The row merges its descendants into a single
 * semantics node with a full content description, so TalkBack reads the whole
 * row (name + path) as one traversable item — the accessibility win that
 * justified choosing a list over a canvas. Rows whose target_id is 0 (a
 * soft-deleted intermediate the server degraded) render identically but are
 * not tappable.
 */
@Composable
private fun NetworkRow(chain: GraphChain, onOpenContact: (Int) -> Unit) {
    // Issue #383 (ADR-0023): the target's server-computed health band, when
    // present, is spelled out in words as a third component of the row's
    // merged content description — the same rule the dot's color follows
    // (never color alone). No new network call: healthScore/healthBand
    // already arrive on this GraphChain from GET /graph/connections.
    //
    // Issue #1193: a deceased target overrides the band entirely (both the
    // dot below and this description) -- recency-of-interaction health
    // scoring is meaningless once someone has died, so it never competes
    // with the deceased state for the same indicator.
    // Issue #1763: omit the target's own name from the subtitle/label — the row
    // title already shows it, and a direct connection used to read
    // "Bea Fontaine — Bea Fontaine (related to)".
    val readablePath = chain.readablePathToTarget(
        chain.stepsOrEmpty.map { relationshipRoleLabel(it.relation) }
    )
    val band = chain.healthBand
    val statusLabel = if (chain.deceased) {
        stringResource(R.string.contact_deceased_badge)
    } else {
        band?.let { healthBandLabel(it) }
    }
    val contentDescription = if (statusLabel != null) {
        stringResource(
            R.string.network_row_description_with_health,
            chain.displayName,
            readablePath,
            statusLabel
        )
    } else {
        stringResource(
            R.string.network_row_description,
            chain.displayName,
            readablePath
        )
    }
    val clickable = if (chain.targetId != 0) {
        Modifier
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable { onOpenContact(chain.targetId) }
    } else {
        Modifier
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
            }
            .then(clickable)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (chain.deceased) {
            DeceasedDot()
        } else if (band != null) {
            HealthScoreDot(band = band)
        }
        Column {
            Text(
                text = chain.displayName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = readablePath,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun ContactPickerDialog(
    uiState: NetworkUiState,
    onDismiss: () -> Unit,
    onSearch: (String) -> Unit,
    onSelect: (ContactSummary) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.network_pick_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemedOutlinedTextField(
                    value = uiState.contactSearchQuery,
                    onValueChange = onSearch,
                    label = { Text(stringResource(R.string.network_search_contacts)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("picker-search")
                )
                if (uiState.contactSearchLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                } else if (uiState.contactSearchResults.isEmpty()) {
                    Text(
                        text = stringResource(R.string.network_pick_no_results),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column {
                        uiState.contactSearchResults.forEach { contact ->
                            // Left-aligned, full-width rows (a TextButton centres its label).
                            Box(
                                modifier = Modifier.fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .focusRing(placement = FocusRingPlacement.Row)
                                    .clickable(role = Role.Button) { onSelect(contact) }
                                    .testTag("picker-result-${contact.id}"),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                Text(
                                    text = contact.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        // One dismiss action only: the dialog has nothing to confirm (a tap on a result selects).
        confirmButton = {},
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

private val DEPTHS = listOf(1, 2, 3)
