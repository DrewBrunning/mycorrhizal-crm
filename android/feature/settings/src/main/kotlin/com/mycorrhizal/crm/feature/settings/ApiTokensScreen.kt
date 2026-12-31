package com.mycorrhizal.crm.feature.settings

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Autorenew
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.model.network.API_TOKEN_EXPIRY_OPTIONS
import com.mycorrhizal.crm.model.network.API_TOKEN_PRESETS
import com.mycorrhizal.crm.model.network.API_TOKEN_PRESET_SCOPES
import com.mycorrhizal.crm.model.network.ApiToken
import com.mycorrhizal.crm.model.network.ApiTokenCreateResponse
import com.mycorrhizal.crm.model.network.DEFAULT_API_TOKEN_EXPIRY_DAYS
import com.mycorrhizal.crm.model.network.LEGACY_TOKEN_PRESET_SCOPES
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.BrandFab
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.ErrorState
import com.mycorrhizal.crm.ui.components.FabListContentPadding
import com.mycorrhizal.crm.ui.components.RefreshableContent
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * API token list/create/revoke/revoke-all/rotate (issue #413's Android
 * follow-up, #573), mirroring web's SettingsPage.tsx API-token section:
 * revoke and rotate are each confirmed first, and both create and rotate
 * reveal the new plaintext exactly once via [RevealedTokenDialog].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApiTokensScreen(onBack: () -> Unit, viewModel: ApiTokensViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var revokingToken by remember { mutableStateOf<ApiToken?>(null) }
    var rotatingToken by remember { mutableStateOf<ApiToken?>(null) }
    var revokeAllOpen by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }

    // Issue #692: create/list/revoke are v0.6.0; rotate + revoke-all need the
    // v0.6.1 endpoints, so those affordances are hidden on a v0.6.0 server.
    val advancedTokensSupported =
        ServerCapabilities.isSupported(
            LocalServerVersion.current,
            ServerFeature.API_TOKENS_ADVANCED
        )

    // Scoped app passwords need the v1.5.1 `scopes` field (issue #2010). A
    // pre-1.5.1 server ignores unknown JSON, so sending only `scopes` there
    // would silently mint a full-access token; the dialog falls back to the
    // legacy `full` / `carddav` choice instead (issue #2887).
    val scopedTokensSupported =
        ServerCapabilities.isSupported(
            LocalServerVersion.current,
            ServerFeature.API_TOKEN_SCOPES
        )

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    AccessibleIconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                title = {
                    Text(
                        stringResource(R.string.settings_api_tokens_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                actions = {
                    // Issue #1775: destructive "Revoke all" belongs in an overflow, not
                    // as a top-bar icon next to the create action.
                    if (advancedTokensSupported) {
                        Box {
                            AccessibleIconButton(onClick = { overflowOpen = true }) {
                                Icon(
                                    Icons.Outlined.MoreVert,
                                    contentDescription = stringResource(R.string.cd_more_options)
                                )
                            }
                            DropdownMenu(
                                expanded = overflowOpen,
                                onDismissRequest = { overflowOpen = false }
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(R.string.settings_api_tokens_revoke_all),
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    enabled = state.activeCount > 0 && !state.isRevokingAll,
                                    onClick = {
                                        overflowOpen = false
                                        revokeAllOpen = true
                                    },
                                    modifier = Modifier.menuItemFocusRing()
                                )
                            }
                        }
                    }
                },
                colors = brandTopAppBarColors()
            )
        },
        floatingActionButton = {
            BrandFab(onClick = viewModel::openCreate) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.settings_api_tokens_create)
                )
            }
        }
    ) { padding ->
        RefreshableContent(
            isRefreshing = state.isLoading && state.tokens.isNotEmpty(),
            onRefresh = viewModel::load,
            modifier = Modifier.fillMaxSize().padding(padding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Above the empty state and the list alike; a failed first load already
                // shows its message in ErrorState.
                state.error
                    ?.takeUnless { state.tokens.isEmpty() && state.loadError != null }
                    ?.let { error ->
                        Text(
                            text = error.localizedMessage(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Assertive }
                        )
                    }
                if (state.isLoading && state.tokens.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        CircularProgressIndicator()
                    }
                } else if (state.tokens.isEmpty() && state.loadError != null) {
                    state.loadError?.let { error ->
                        ErrorState(error = error, onRetry = viewModel::load)
                    }
                } else if (state.tokens.isEmpty()) {
                    EmptyState(
                        title = stringResource(R.string.settings_api_tokens_empty),
                        body = stringResource(R.string.settings_api_tokens_empty_body),
                        actionLabel = stringResource(R.string.settings_api_tokens_create),
                        onAction = viewModel::openCreate
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = FabListContentPadding
                    ) {
                        state.revokedAllCount?.let { count ->
                            item {
                                Text(
                                    text = pluralStringResource(
                                        R.plurals.settings_api_tokens_revoke_all_success,
                                        count,
                                        count
                                    ),
                                    color = MaterialTheme.colorScheme.tertiary,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                                )
                            }
                        }
                        items(state.tokens, key = { it.id }) { token ->
                            ApiTokenRow(
                                token = token,
                                rotating = state.rotatingId == token.id,
                                issuing = state.isIssuing,
                                revoking = state.revokingId == token.id,
                                rotateSupported = advancedTokensSupported,
                                onRotate = { rotatingToken = token },
                                onRevoke = { revokingToken = token }
                            )
                        }
                    }
                }
            }
        }
    }

    state.lostAnswer?.let { lost ->
        LostAnswerDialog(
            message = lost.rotatedName
                ?.let { stringResource(R.string.settings_api_tokens_lost_rotate, it) }
                ?: stringResource(R.string.settings_api_tokens_lost_create),
            onDismiss = viewModel::dismissLostAnswer
        )
    }

    if (state.isCreateOpen) {
        CreateApiTokenDialog(
            isSaving = state.isSaving,
            isRotating = state.rotatingId != null,
            scopedSupported = scopedTokensSupported,
            error = state.createError,
            onConfirm = { name, expiresInDays, scopes, scope ->
                viewModel.create(name, expiresInDays, scope = scope, scopes = scopes)
            },
            onDismiss = viewModel::closeCreate
        )
    }

    revokingToken?.let { token ->
        AlertDialog(
            onDismissRequest = { revokingToken = null },
            title = { Text(stringResource(R.string.settings_api_tokens_revoke_title)) },
            text = { Text(stringResource(R.string.settings_api_tokens_revoke_body, token.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.revoke(token)
                        revokingToken = null
                    },
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.settings_api_tokens_revoke_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { revokingToken = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }

    rotatingToken?.let { token ->
        AlertDialog(
            onDismissRequest = { rotatingToken = null },
            title = { Text(stringResource(R.string.settings_api_tokens_rotate_title)) },
            text = { Text(stringResource(R.string.settings_api_tokens_rotate_body, token.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.rotate(token)
                        rotatingToken = null
                    },
                    enabled = !state.isIssuing,
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.settings_api_tokens_rotate_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { rotatingToken = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }

    if (revokeAllOpen) {
        AlertDialog(
            onDismissRequest = { revokeAllOpen = false },
            title = { Text(stringResource(R.string.settings_api_tokens_revoke_all_title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.settings_api_tokens_revoke_all_body,
                        state.activeCount,
                        state.activeCount
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.revokeAll()
                        revokeAllOpen = false
                    },
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.settings_api_tokens_revoke_all)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { revokeAllOpen = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
        )
    }

    state.revealedToken?.let { revealed ->
        RevealedTokenDialog(
            revealed = revealed,
            isRotation = state.revealedIsRotation,
            username = state.username,
            serverUrl = state.serverUrl,
            onDismiss = { viewModel.dismissRevealedToken() }
        )
    }
}

@Composable
internal fun ApiTokenRow(
    token: ApiToken,
    rotating: Boolean,
    revoking: Boolean,
    onRotate: () -> Unit,
    onRevoke: () -> Unit,
    rotateSupported: Boolean = true,
    issuing: Boolean = false
) {
    val active = token.isActive()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = token.name, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = stringResource(statusLabelRes(token)),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                )
            }
            TokenScopeLines(token)
            McpAccessLine(token.mcpAccess())
            Text(
                text = stringResource(
                    R.string.settings_api_tokens_created,
                    formatTokenTime(token.createdAt)
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val lastUsed = token.lastUsedAt?.let {
                formatTokenTime(
                    it
                )
            } ?: stringResource(R.string.settings_api_tokens_never_used)
            Text(
                text = stringResource(R.string.settings_api_tokens_last_used, lastUsed),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            token.expiresAt?.let { expiresAt ->
                Text(
                    text = stringResource(
                        R.string.settings_api_tokens_expires,
                        formatTokenTime(expiresAt)
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (active) {
            if (rotateSupported) {
                AccessibleIconButton(onClick = onRotate, enabled = !rotating && !issuing) {
                    if (rotating) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(4.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        // #205-equivalent: the row-action label carries the token
                        // name so TalkBack doesn't read a bare "Rotate"/"Revoke"
                        // on every row.
                        Icon(
                            Icons.Outlined.Autorenew,
                            contentDescription = stringResource(
                                R.string.settings_api_tokens_rotate_named,
                                token.name
                            )
                        )
                    }
                }
            }
            AccessibleIconButton(onClick = onRevoke, enabled = !revoking) {
                if (revoking) {
                    CircularProgressIndicator(modifier = Modifier.padding(4.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        Icons.Outlined.Block,
                        contentDescription = stringResource(
                            R.string.settings_api_tokens_revoke_named,
                            token.name
                        )
                    )
                }
            }
        }
    }
}

/** One line per thing the token grants (issue #4431). */
@Composable
private fun TokenScopeLines(token: ApiToken) {
    val scopes = effectiveTokenScopes(token.scopes, token.scope)
    val labels = if (scopes.isEmpty()) {
        listOf(stringResource(R.string.settings_api_tokens_scope_custom))
    } else {
        displayedTokenScopes(scopes).map { scope ->
            tokenScopeLabelRes(scope)?.let { stringResource(it) } ?: scope
        }
    }
    Column {
        labels.forEach { label ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * One line saying what the token can do over MCP, or nothing when it cannot reach MCP at all
 * (#3354). A read-only token is stated as read-only; it never reads as a write-capable one.
 */
@Composable
private fun McpAccessLine(access: McpAccess) {
    val textRes = when (access) {
        McpAccess.NONE -> return
        McpAccess.READ_ONLY -> R.string.settings_api_tokens_mcp_read_only
        McpAccess.READ_WRITE -> R.string.settings_api_tokens_mcp_read_write
    }
    Text(
        text = stringResource(textRes),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

private fun presetLabelRes(preset: String): Int = when (preset) {
    "contacts" -> R.string.settings_api_tokens_scope_carddav
    "calendar" -> R.string.settings_api_tokens_scope_calendar
    "both" -> R.string.settings_api_tokens_scope_both
    "api" -> R.string.settings_api_tokens_scope_api
    "mcp" -> R.string.settings_api_tokens_scope_mcp
    else -> R.string.settings_api_tokens_scope_full
}

private fun statusLabelRes(token: ApiToken): Int = when {
    token.revokedAt != null -> R.string.settings_api_tokens_revoked
    token.isExpired() -> R.string.settings_api_tokens_expired
    else -> R.string.settings_api_tokens_active
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CreateApiTokenDialog(
    isSaving: Boolean,
    onConfirm: (name: String, expiresInDays: Int?, scopes: List<String>?, scope: String?) -> Unit,
    onDismiss: () -> Unit,
    scopedSupported: Boolean = true,
    isRotating: Boolean = false,
    error: ApiError? = null
) {
    var name by rememberSaveable { mutableStateOf("") }
    var expiresInDays by rememberSaveable { mutableIntStateOf(DEFAULT_API_TOKEN_EXPIRY_DAYS) }
    var preset by rememberSaveable { mutableStateOf("full") }
    var neverExpires by rememberSaveable { mutableStateOf(false) }
    // A server from before `scopes` ignores `never_expires` too and would set its default.
    val canNeverExpire = scopedSupported && isDavOnly(API_TOKEN_PRESET_SCOPES.getValue(preset))

    // A pre-1.5.1 server only understands the legacy single `scope`; it has no
    // way to express the newer API/MCP/CalDAV-only presets, so those are not
    // offered there (issue #2887).
    val presets = if (scopedSupported) {
        API_TOKEN_PRESETS
    } else {
        LEGACY_TOKEN_PRESET_SCOPES.keys.toList()
    }
    val presetHelp = when (preset) {
        "full" -> R.string.settings_api_tokens_scope_full_help

        "contacts" -> R.string.settings_api_tokens_scope_carddav_help

        // #3354: the two presets that touch the API/MCP say plainly whether they can write.
        "api" -> R.string.settings_api_tokens_scope_api_help

        "mcp" -> R.string.settings_api_tokens_scope_mcp_help

        else -> R.string.settings_api_tokens_scope_preset_help
    }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !isSaving,
            dismissOnClickOutside = !isSaving
        ),
        title = { Text(stringResource(R.string.settings_api_tokens_create_title)) },
        text = {
            // Scrollable: the per-preset help (#3354) is longer than the old one-liner and must
            // stay reachable on a small screen or at a large font scale. The error sits below the
            // scrolling part, so that it is on screen wherever the form was scrolled to.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                ) {
                    ThemedOutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.settings_api_tokens_name_label)) },
                        singleLine = true
                    )
                    Text(
                        text = stringResource(R.string.settings_api_tokens_expiry_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        API_TOKEN_EXPIRY_OPTIONS.forEach { days ->
                            FilterChip(
                                enabled = !(canNeverExpire && neverExpires),
                                selected = expiresInDays == days,
                                onClick = { expiresInDays = days },
                                label = {
                                    Text(
                                        pluralStringResource(
                                            R.plurals.settings_api_tokens_expiry_days,
                                            days,
                                            days
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1
                                    )
                                },
                                modifier = Modifier.focusRing()
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_api_tokens_scope_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presets.forEach { option ->
                            FilterChip(
                                selected = preset == option,
                                onClick = {
                                    preset = option
                                    if (!isDavOnly(API_TOKEN_PRESET_SCOPES.getValue(option))) {
                                        neverExpires = false
                                    }
                                },
                                label = {
                                    Text(
                                        stringResource(presetLabelRes(option)),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1
                                    )
                                },
                                modifier = Modifier.focusRing()
                            )
                        }
                    }
                    Text(
                        text = stringResource(presetHelp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (scopedSupported) {
                        NeverExpiresSwitch(
                            checked = canNeverExpire && neverExpires,
                            enabled = canNeverExpire,
                            onCheckedChange = { neverExpires = it }
                        )
                    }
                }
                error?.let {
                    Text(
                        text = it.localizedMessage(),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        name.trim(),
                        expiresInDays.takeUnless { canNeverExpire && neverExpires },
                        if (scopedSupported) API_TOKEN_PRESET_SCOPES.getValue(preset) else null,
                        if (scopedSupported) null else LEGACY_TOKEN_PRESET_SCOPES.getValue(preset)
                    )
                },
                enabled = !isSaving && !isRotating && name.isNotBlank(),
                modifier = Modifier.buttonFocusRing()
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.padding(end = 4.dp),
                        strokeWidth = 2.dp
                    )
                }
                Text(stringResource(R.string.settings_api_tokens_create))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSaving,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.settings_cancel)) }
        }
    )
}

@Composable
private fun NeverExpiresSwitch(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .focusRing()
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange
                ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.settings_api_tokens_never_expires),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                modifier = Modifier.focusRing(shape = CircleShape)
            )
        }
        Text(
            text = stringResource(R.string.settings_api_tokens_never_expires_help),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Shared by create and rotate, since rotate also mints a fresh plaintext
 * that's only shown this once -- [isRotation] swaps the title/warning copy.
 * Only Done closes it: Back and a tap outside would lose the secret for good.
 */
@Composable
internal fun RevealedTokenDialog(
    revealed: ApiTokenCreateResponse,
    isRotation: Boolean,
    onDismiss: () -> Unit,
    username: String? = null,
    serverUrl: String? = null
) {
    val context = LocalContext.current
    val scopes = effectiveTokenScopes(revealed.scopes, revealed.scope)
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = {
            Text(
                stringResource(
                    if (isRotation) R.string.settings_api_tokens_rotated_title else R.string.settings_api_tokens_created_title
                )
            )
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    stringResource(
                        if (isRotation) R.string.settings_api_tokens_rotated_warning else R.string.settings_api_tokens_created_warning
                    )
                )
                McpAccessLine(revealed.mcpAccess())
                CopyableValue(
                    value = revealed.token.orEmpty(),
                    copyDescription = stringResource(R.string.settings_api_tokens_copy),
                    onCopy = {
                        copyText(context, "API token", revealed.token.orEmpty(), sensitive = true)
                    }
                )
                if (usesDav(scopes)) {
                    Text(
                        text = stringResource(R.string.settings_api_tokens_client_help),
                        style = MaterialTheme.typography.bodySmall
                    )
                    val details = listOfNotNull(
                        username?.takeIf { it.isNotBlank() }
                            ?.let { R.string.settings_api_tokens_username_label to it }
                    ) + davAddresses(serverUrl, scopes)
                    details.forEach { (labelRes, value) ->
                        val label = stringResource(labelRes)
                        CopyableValue(
                            value = value,
                            label = label,
                            copyDescription = stringResource(
                                R.string.settings_api_tokens_copy_named,
                                label
                            ),
                            onCopy = { copyText(context, label, value) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.buttonFocusRing()
            ) { Text(stringResource(R.string.settings_api_tokens_done)) }
        }
    )
}

/** A read-only value with its own Copy button. */
@Composable
private fun CopyableValue(
    value: String,
    copyDescription: String,
    onCopy: () -> Unit,
    label: String? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        ThemedOutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = label?.let { { Text(it) } },
            modifier = Modifier.weight(1f)
        )
        AccessibleIconButton(onClick = onCopy) {
            Icon(Icons.Outlined.ContentCopy, contentDescription = copyDescription)
        }
    }
}

/** [sensitive] hides the value from Android's clipboard preview; set it for secrets. */
private fun copyText(context: Context, label: String, value: String, sensitive: Boolean = false) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, value)
    if (sensitive) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}

/**
 * Locale-aware date + time (mirroring web's formatDate → toLocaleString and
 * AuditScreen's formatAuditTime).
 */
private fun formatTokenTime(iso: String?): String {
    if (iso.isNullOrBlank()) return ""
    return runCatching {
        val instant = Instant.parse(iso)
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
            .withZone(ZoneId.systemDefault())
            .format(instant)
    }.getOrDefault(iso)
}
