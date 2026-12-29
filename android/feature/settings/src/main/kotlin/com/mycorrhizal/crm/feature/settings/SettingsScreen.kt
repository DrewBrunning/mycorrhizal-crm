package com.mycorrhizal.crm.feature.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerCapability
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.domain.repository.AutoLockDelay
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.ui.LocalIsApiTokenSession
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DataLossDialog
import com.mycorrhizal.crm.ui.components.buttonFocusRing

/**
 * Issue #1759: the routes of the Settings root and its grouped sub-screens. The app's NavHost
 * registers each of them; the root opens them through its `onNavigate` callback, so the root and
 * its tests never name a screen class. Screens that already existed (`webhooks`, `two-factor`, ...)
 * keep their own routes and are opened from inside the group that owns them.
 */
object SettingsRoutes {
    const val ROOT = "settings"
    const val ACCOUNT = "settings/account"
    const val CHANGE_PASSWORD = "settings/account/password"
    const val SESSIONS = "settings/sessions"
    const val DELETE_ACCOUNT = "settings/delete-account"
    const val APPEARANCE = "settings/appearance"
    const val PRIVACY = "settings/privacy"
    const val DEVICE_GRANTS = "settings/privacy/device-grants"
    const val CONTACTS_FIELDS = "settings/contacts-fields"
    const val TRACKING = "settings/tracking"
    const val BIRTHDAY_FILTER = "settings/birthday-filter"
    const val INTEGRATIONS = "settings/integrations"
    const val CARDDAV_SCOPE = "settings/carddav-scope"
    const val FEEDS = "settings/feeds"
    const val ADMINISTRATION = "settings/administration"
    const val SYSTEM_STATUS = "admin/system-status"
    const val ABOUT = "settings/about"
    const val ABOUT_GLOSSARY = "settings/about/glossary"
    const val ABOUT_LICENSES = "settings/about/licenses"
}

/**
 * What the connected deployment offers, resolved once per screen from the two composition locals.
 * Every Settings screen gates its rows with the same rules, so the rules live here.
 */
internal data class SettingsGating(
    val multiUserAdminSupported: Boolean,
    val systemEventsSupported: Boolean,
    val deviceGrantSignInSupported: Boolean,
    val twoFactorSupported: Boolean,
    val davPasswordPolicySupported: Boolean,
    val sessionsSupported: Boolean,
    val deleteAccountSupported: Boolean,
    val selfContactClearSupported: Boolean,
    /** Issue #4449: false in an API-token session, which gets a 403 on every credential route. */
    val credentialRowsSupported: Boolean,
    val webhooksSupported: Boolean,
    val apiTokensSupported: Boolean,
    val assistantActivitySupported: Boolean,
    val calendarSyncSupported: Boolean,
    val notificationChannelsSupported: Boolean,
    val birthdayFilterSupported: Boolean,
    val cardDavSyncScopeSupported: Boolean,
    val feedsSupported: Boolean,
    val integrationsSupported: Boolean
) {
    /** The Integrations group has at least one row on this deployment. */
    val anyIntegration: Boolean get() = webhooksSupported || calendarSyncSupported ||
        cardDavSyncScopeSupported || feedsSupported || integrationsSupported
}

@Composable
internal fun rememberSettingsGating(sessionIsApiToken: Boolean = false): SettingsGating {
    // Issue #4449: the server's credential routes (api_scope.go) refuse an API token. The session
    // may be known from the screen's state or, for screens without one, from the app root.
    val credentialsAllowed = !(sessionIsApiToken || LocalIsApiTokenSession.current)
    // Issue #692: capabilities the connected server is too old to provide are hidden. Null server
    // version (unknown / fail open) leaves everything visible.
    val serverVersion = LocalServerVersion.current
    // Issue #1263 / ADR 0028 Decision 2: entries whose capability the active deployment does not
    // declare are hidden. Unknown (fail open) shows everything, so an unreachable /health never
    // strips the UI.
    val capabilities = LocalServerCapabilities.current
    // Admin user management and operator system events are surfaces of a multi-user server
    // deployment; a deployment that cannot register users (the embedded single-user store) omits
    // `registration`, so both are hidden there. There is no dedicated admin token in the health
    // contract.
    val multiUserAdminSupported = capabilities.supports(ServerCapability.REGISTRATION)
    return SettingsGating(
        credentialRowsSupported = credentialsAllowed,
        multiUserAdminSupported = multiUserAdminSupported,
        systemEventsSupported =
            multiUserAdminSupported && ServerCapabilities.isSupported(
                serverVersion,
                ServerFeature.SYSTEM_EVENTS
            ),
        deviceGrantSignInSupported = credentialsAllowed &&
            capabilities.supports(ServerCapability.DEVICE_GRANTS) &&
                ServerCapabilities.isSupported(serverVersion, ServerFeature.DEVICE_GRANT_SIGNIN),
        twoFactorSupported = credentialsAllowed &&
            capabilities.supports(ServerCapability.TWO_FACTOR),
        // Issue #3895 (backend #2010): the account-password policy needs v1.5.1, and the embedded
        // server serves no CardDAV/CalDAV, so there is nothing to configure there.
        davPasswordPolicySupported = credentialsAllowed && !capabilities.isEmbedded &&
            ServerCapabilities.isSupported(serverVersion, ServerFeature.DAV_PASSWORD_POLICY),
        // Issue #3896: a single local profile has no server-side sessions to list or revoke.
        sessionsSupported = credentialsAllowed && !capabilities.isEmbedded,
        // Issue #3898: the embedded server only has local profiles, deleted under Servers.
        deleteAccountSupported = credentialsAllowed && !capabilities.isEmbedded,
        // #3987: up to v1.9.2 the next profile read marks a new contact after a clear. The
        // embedded server ships with the app, so it has the fix.
        selfContactClearSupported = capabilities.isEmbedded ||
            ServerCapabilities.isSupported(serverVersion, ServerFeature.SELF_CONTACT_CLEAR),
        webhooksSupported = capabilities.supports(ServerCapability.WEBHOOKS),
        apiTokensSupported = credentialsAllowed &&
            capabilities.supports(ServerCapability.API_TOKENS),
        // #3354: the on-device (embedded) server does not serve /mcp-calls, and a server below
        // v1.9.0 predates it; an unknown version fails open like every other gate.
        assistantActivitySupported = !capabilities.isEmbedded &&
            ServerCapabilities.isSupported(serverVersion, ServerFeature.MCP_CALLS),
        calendarSyncSupported = capabilities.supports(ServerCapability.CALENDAR),
        notificationChannelsSupported = capabilities.supports(ServerCapability.PUSH),
        // Issue #3899: the birthday filter endpoints first shipped in v1.9.0; the on-device
        // server serves them too, so only the version floors this row.
        birthdayFilterSupported = ServerCapabilities.isSupported(
            serverVersion,
            ServerFeature.BIRTHDAY_FILTER
        ),
        // Issue #3900 (ADR 0041): the CardDAV sync scope endpoints first shipped in v1.6.0, and
        // CardDAV is only served when the deployment advertises the capability (unknown
        // capabilities fail open like the neighbouring rows). The embedded server serves no DAV.
        cardDavSyncScopeSupported = !capabilities.isEmbedded &&
            ServerCapabilities.isSupported(serverVersion, ServerFeature.CARDDAV_SYNC_SCOPE) &&
            capabilities.supports(ServerCapability.CARDDAV),
        // Issue #3902 (ADR 0030): the /feeds routes first shipped in v1.3.0; the on-device
        // server serves no outbound feeds, so the row is hidden there too.
        feedsSupported = credentialsAllowed && !capabilities.isEmbedded &&
            ServerCapabilities.isSupported(serverVersion, ServerFeature.FEEDS),
        // Issue #1367 / ADR 0028 Decision 2 amendment: the embedded (on-device) server is storage
        // only, so the outbound file/photo integrations are absent there. They have no capability
        // token of their own (a token would make an older remote server that predates it look like
        // it lacked the feature), so the deployment shape is the gate. Backend counterpart:
        // routes.go's `!cfg.IsEmbedded()` guards.
        integrationsSupported = !capabilities.isEmbedded
    )
}

/**
 * The Settings root (issue #1759): a short index of grouped chevron rows, each opening a
 * sub-screen. It carries no form fields; everything editable lives one level down.
 */
@Composable
fun SettingsScreen(
    onLoggedOut: () -> Unit,
    // Issue #150: null hides the hamburger — there is no drawer at Expanded.
    onMenuClick: (() -> Unit)? = {},
    onNavigate: (String) -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val events by viewModel.events.collectAsStateWithLifecycle()
    val dataLoss by viewModel.dataLoss.collectAsStateWithLifecycle()
    val currentOnLoggedOut = rememberUpdatedState(onLoggedOut)

    LaunchedEffect(events) {
        when (events) {
            SettingsEvent.LoggedOut -> {
                viewModel.onEventShown()
                currentOnLoggedOut.value()
            }

            else -> Unit
        }
    }

    SettingsScaffold(
        title = stringResource(R.string.settings_title),
        onMenuClick = onMenuClick
    ) { padding ->
        SettingsRootContent(
            state = state,
            onNavigate = onNavigate,
            onLogout = viewModel::logout,
            modifier = padding,
            dataLoss = dataLoss,
            onDataLoss = viewModel::onDataLoss
        )
    }
}

@Composable
fun SettingsRootContent(
    state: SettingsUiState,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigate: (String) -> Unit = {},
    dataLoss: DataLossPrompt? = null,
    onDataLoss: (DataLossChoice) -> Unit = {}
) {
    val gating = rememberSettingsGating(state.session.isApiToken)

    SettingsColumn(modifier = modifier) {
        SettingsNavigationRow(
            title = stringResource(R.string.settings_group_account),
            supporting = stringResource(R.string.settings_group_account_summary),
            icon = Icons.Outlined.Person,
            onClick = { onNavigate(SettingsRoutes.ACCOUNT) },
            modifier = Modifier.testTag("settings-group-account")
        )
        SettingsNavigationRow(
            title = stringResource(R.string.settings_appearance),
            supporting = stringResource(R.string.settings_group_appearance_summary),
            icon = Icons.Outlined.Palette,
            onClick = { onNavigate(SettingsRoutes.APPEARANCE) },
            modifier = Modifier.testTag("settings-group-appearance")
        )
        SettingsNavigationRow(
            title = stringResource(R.string.settings_group_privacy),
            supporting = stringResource(R.string.settings_group_privacy_summary),
            icon = Icons.Outlined.Lock,
            onClick = { onNavigate(SettingsRoutes.PRIVACY) },
            modifier = Modifier.testTag("settings-group-privacy")
        )
        SettingsNavigationRow(
            title = stringResource(R.string.settings_group_contacts_fields),
            supporting = stringResource(R.string.settings_group_contacts_fields_summary),
            icon = Icons.Outlined.Contacts,
            onClick = { onNavigate(SettingsRoutes.CONTACTS_FIELDS) },
            modifier = Modifier.testTag("settings-group-contacts-fields")
        )
        SettingsNavigationRow(
            title = stringResource(R.string.settings_tracking),
            supporting = stringResource(R.string.settings_group_tracking_summary),
            icon = Icons.Outlined.Notifications,
            onClick = { onNavigate(SettingsRoutes.TRACKING) },
            modifier = Modifier.testTag("settings-group-tracking")
        )
        if (gating.anyIntegration) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_group_integrations),
                supporting = stringResource(R.string.settings_group_integrations_summary),
                icon = Icons.Outlined.Extension,
                onClick = { onNavigate(SettingsRoutes.INTEGRATIONS) },
                modifier = Modifier.testTag("settings-group-integrations")
            )
        }
        // Issue #348: admin-only, reachable only when the session is an admin (the backend also
        // 403s every admin route for non-admins, so this gate is a navigation affordance, not a
        // guard).
        if (state.session.isAdmin && gating.multiUserAdminSupported) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_group_administration),
                supporting = stringResource(R.string.settings_group_administration_summary),
                icon = Icons.Outlined.AdminPanelSettings,
                onClick = { onNavigate(SettingsRoutes.ADMINISTRATION) },
                modifier = Modifier.testTag("settings-group-administration")
            )
        }
        if (state.buildInfo != null) {
            SettingsNavigationRow(
                title = stringResource(R.string.settings_about),
                supporting = stringResource(R.string.settings_group_about_summary),
                icon = Icons.Outlined.Info,
                onClick = { onNavigate(SettingsRoutes.ABOUT) },
                modifier = Modifier.testTag("settings-group-about")
            )
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        val loggingOutLabel = stringResource(R.string.a11y_state_saving)
        SettingsNavigationRow(
            title = stringResource(R.string.settings_log_out),
            icon = Icons.AutoMirrored.Outlined.Logout,
            destructive = true,
            showChevron = false,
            onClick = { if (!state.isLoggingOut) onLogout() },
            modifier = Modifier
                .testTag("settings-log-out")
                .semantics { if (state.isLoggingOut) stateDescription = loggingOutLabel }
        )
        if (state.isLoggingOut) {
            CircularProgressIndicator(modifier = Modifier.padding(start = 40.dp))
        }
    }

    dataLoss?.let {
        DataLossDialog(
            prompt = it,
            confirmLabel = stringResource(R.string.settings_log_out),
            plainTitle = stringResource(R.string.settings_log_out_title),
            onChoice = onDataLoss,
            plainBody = stringResource(R.string.settings_log_out_body)
        )
    }
}

/** The Language picker's "follow the device language" choice (#2937). */
internal const val LANGUAGE_SYSTEM = "system"

@Composable
internal fun languageName(tag: String): String = when (tag) {
    "de" -> "Deutsch"
    "it" -> "Italiano"
    "es" -> "Español"
    "fr" -> "Français"
    "nl" -> "Nederlands"
    else -> "English"
}

@Composable
internal fun dateFormatName(format: String): String = when (format) {
    "us" -> stringResource(R.string.settings_date_format_us)
    "iso" -> stringResource(R.string.settings_date_format_iso)
    "ca" -> stringResource(R.string.settings_date_format_ca)
    "eu-hyphen" -> stringResource(R.string.settings_date_format_eu_hyphen)
    "us-mmm" -> stringResource(R.string.settings_date_format_us_mmm)
    "us-mmmm" -> stringResource(R.string.settings_date_format_us_mmmm)
    "eu-mmm" -> stringResource(R.string.settings_date_format_eu_mmm)
    "eu-mmmm" -> stringResource(R.string.settings_date_format_eu_mmmm)
    else -> stringResource(R.string.settings_date_format_eu)
}

/** Issue #722: display label for an [AutoLockDelay] name (never a key string leaks to the UI). */
@Composable
internal fun lockDelayOptionLabel(delayName: String): String = when (
    AutoLockDelay.valueOf(
        delayName
    )
) {
    AutoLockDelay.IMMEDIATELY -> stringResource(R.string.settings_local_auth_delay_immediately)
    AutoLockDelay.ONE_MINUTE -> stringResource(R.string.settings_local_auth_delay_1m)
    AutoLockDelay.FIVE_MINUTES -> stringResource(R.string.settings_local_auth_delay_5m)
    AutoLockDelay.FIFTEEN_MINUTES -> stringResource(R.string.settings_local_auth_delay_15m)
    AutoLockDelay.ONE_HOUR -> stringResource(R.string.settings_local_auth_delay_1h)
}

// The single token list, shared with the renderer so the picker cannot offer a
// format DateFormat does not implement (issue #1752).
internal val DATE_FORMAT_OPTIONS = DateFormat.ALL_FORMATS
