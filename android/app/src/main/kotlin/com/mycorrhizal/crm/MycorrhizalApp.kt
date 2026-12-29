@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi::class
)

package com.mycorrhizal.crm

import android.net.Uri
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.PluralsRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mycorrhizal.crm.applock.AppLockScreen
import com.mycorrhizal.crm.compat.ForceUpdateScreen
import com.mycorrhizal.crm.compat.ServerOutdatedNotice
import com.mycorrhizal.crm.compat.ServerTooOldScreen
import com.mycorrhizal.crm.data.local.LocalServerAvailability
import com.mycorrhizal.crm.data.session.AppLockState
import com.mycorrhizal.crm.domain.compat.ServerCapabilities
import com.mycorrhizal.crm.domain.compat.ServerCapabilitiesInfo
import com.mycorrhizal.crm.domain.compat.ServerCapability
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.enroll.BiometricEnrollmentPromptHost
import com.mycorrhizal.crm.feature.audit.AuditScreen
import com.mycorrhizal.crm.feature.auth.ForgotPasswordScreen
import com.mycorrhizal.crm.feature.auth.LoginScreen
import com.mycorrhizal.crm.feature.auth.RegisterScreen
import com.mycorrhizal.crm.feature.cadence.CadenceScreen
import com.mycorrhizal.crm.feature.circles.CircleDetailScreen
import com.mycorrhizal.crm.feature.circles.CirclesScreen
import com.mycorrhizal.crm.feature.circles.TriageScreen
import com.mycorrhizal.crm.feature.contacts.AttachmentsScreen
import com.mycorrhizal.crm.feature.contacts.ContactAnniversariesScreen
import com.mycorrhizal.crm.feature.contacts.ContactDetailScreen
import com.mycorrhizal.crm.feature.contacts.ContactFormScreen
import com.mycorrhizal.crm.feature.contacts.ContactGalleryScreen
import com.mycorrhizal.crm.feature.contacts.ContactListScreen
import com.mycorrhizal.crm.feature.contacts.ContactListViewModel
import com.mycorrhizal.crm.feature.contacts.ContactSkillsScreen
import com.mycorrhizal.crm.feature.contacts.ContactWorkScreen
import com.mycorrhizal.crm.feature.contacts.DashboardScreen
import com.mycorrhizal.crm.feature.contacts.DuplicatePairsScreen
import com.mycorrhizal.crm.feature.contacts.MergeContactsScreen
import com.mycorrhizal.crm.feature.contacts.PrepViewScreen
import com.mycorrhizal.crm.feature.contacts.entities.ContactEntityLinksScreen
import com.mycorrhizal.crm.feature.contacts.entities.EntitiesFromContactsScreen
import com.mycorrhizal.crm.feature.contacts.entities.EntitiesScreen
import com.mycorrhizal.crm.feature.contacts.entities.EntityDetailScreen
import com.mycorrhizal.crm.feature.households.HouseholdDetailScreen
import com.mycorrhizal.crm.feature.households.HouseholdsScreen
import com.mycorrhizal.crm.feature.imports.BundleRestoreScreen
import com.mycorrhizal.crm.feature.imports.CsvImportScreen
import com.mycorrhizal.crm.feature.imports.ImportContactsScreen
import com.mycorrhizal.crm.feature.imports.ImportHistoryScreen
import com.mycorrhizal.crm.feature.imports.MeerkatImportScreen
import com.mycorrhizal.crm.feature.imports.MonicaImportScreen
import com.mycorrhizal.crm.feature.imports.VcfImportScreen
import com.mycorrhizal.crm.feature.map.MapScreen
import com.mycorrhizal.crm.feature.network.NetworkScreen
import com.mycorrhizal.crm.feature.occasions.ContactOccasionsScreen
import com.mycorrhizal.crm.feature.occasions.GiftShoppingListScreen
import com.mycorrhizal.crm.feature.occasions.OccasionAttendeesScreen
import com.mycorrhizal.crm.feature.occasions.OccasionListsActions
import com.mycorrhizal.crm.feature.occasions.OccasionsScreen
import com.mycorrhizal.crm.feature.relationships.RelationshipsScreen
import com.mycorrhizal.crm.feature.settings.AboutSettingsScreen
import com.mycorrhizal.crm.feature.settings.AccountSettingsScreen
import com.mycorrhizal.crm.feature.settings.AdministrationSettingsScreen
import com.mycorrhizal.crm.feature.settings.ApiTokensScreen
import com.mycorrhizal.crm.feature.settings.AppearanceSettingsScreen
import com.mycorrhizal.crm.feature.settings.AssistantActivityScreen
import com.mycorrhizal.crm.feature.settings.AttachToRemoteScreen
import com.mycorrhizal.crm.feature.settings.BirthdayFilterScreen
import com.mycorrhizal.crm.feature.settings.CalendarSyncScreen
import com.mycorrhizal.crm.feature.settings.CardDavSyncScopeScreen
import com.mycorrhizal.crm.feature.settings.ChangePasswordScreen
import com.mycorrhizal.crm.feature.settings.ContactFieldSettingsScreen
import com.mycorrhizal.crm.feature.settings.ContactsFieldsSettingsScreen
import com.mycorrhizal.crm.feature.settings.CustomExportScreen
import com.mycorrhizal.crm.feature.settings.CustomLinkActionsScreen
import com.mycorrhizal.crm.feature.settings.DataScreen
import com.mycorrhizal.crm.feature.settings.DeleteAccountScreen
import com.mycorrhizal.crm.feature.settings.DeviceGrantsScreen
import com.mycorrhizal.crm.feature.settings.FeedsScreen
import com.mycorrhizal.crm.feature.settings.FieldDefinitionFormScreen
import com.mycorrhizal.crm.feature.settings.FieldDefinitionsScreen
import com.mycorrhizal.crm.feature.settings.GeoPulseSettingsScreen
import com.mycorrhizal.crm.feature.settings.GlossaryScreen
import com.mycorrhizal.crm.feature.settings.ImmichSettingsScreen
import com.mycorrhizal.crm.feature.settings.IntegrationsSettingsScreen
import com.mycorrhizal.crm.feature.settings.LinkTypesScreen
import com.mycorrhizal.crm.feature.settings.NextcloudSettingsScreen
import com.mycorrhizal.crm.feature.settings.NotificationChannelsScreen
import com.mycorrhizal.crm.feature.settings.PaperlessSettingsScreen
import com.mycorrhizal.crm.feature.settings.PasskeysScreen
import com.mycorrhizal.crm.feature.settings.PrivacySettingsScreen
import com.mycorrhizal.crm.feature.settings.SeafileSettingsScreen
import com.mycorrhizal.crm.feature.settings.ServersScreen
import com.mycorrhizal.crm.feature.settings.SessionsScreen
import com.mycorrhizal.crm.feature.settings.SettingsRoutes
import com.mycorrhizal.crm.feature.settings.SettingsScreen
import com.mycorrhizal.crm.feature.settings.SystemStatusScreen
import com.mycorrhizal.crm.feature.settings.ThirdPartyLicensesScreen
import com.mycorrhizal.crm.feature.settings.TrackingSettingsScreen
import com.mycorrhizal.crm.feature.settings.TwoFactorScreen
import com.mycorrhizal.crm.feature.settings.WebhooksScreen
import com.mycorrhizal.crm.feature.shares.ContactSharesScreen
import com.mycorrhizal.crm.feature.shares.ShareContactScreen
import com.mycorrhizal.crm.feature.shares.ShareGrantBadgeViewModel
import com.mycorrhizal.crm.feature.shares.ShareGrantContentScreen
import com.mycorrhizal.crm.feature.shares.SharedByMeScreen
import com.mycorrhizal.crm.feature.shares.SharedWithMeScreen
import com.mycorrhizal.crm.feature.shares.StandingShareScreen
import com.mycorrhizal.crm.feature.sysevents.SystemEventsScreen
import com.mycorrhizal.crm.feature.tags.TagDetailScreen
import com.mycorrhizal.crm.feature.tags.TagsScreen
import com.mycorrhizal.crm.feature.timeline.ActivitiesInboxScreen
import com.mycorrhizal.crm.feature.timeline.ActivitiesScreen
import com.mycorrhizal.crm.feature.timeline.ActivityFormScreen
import com.mycorrhizal.crm.feature.timeline.GeoPulseSuggestionsScreen
import com.mycorrhizal.crm.feature.timeline.NoteFormScreen
import com.mycorrhizal.crm.feature.timeline.NotesInboxScreen
import com.mycorrhizal.crm.feature.timeline.NotesScreen
import com.mycorrhizal.crm.feature.timeline.ReminderFormScreen
import com.mycorrhizal.crm.feature.timeline.RemindersScreen
import com.mycorrhizal.crm.feature.timeline.TimelineExplorerScreen
import com.mycorrhizal.crm.feature.timelineentities.ConversationAgendaScreen
import com.mycorrhizal.crm.feature.timelineentities.GiftsScreen
import com.mycorrhizal.crm.feature.timelineentities.LifeEventsScreen
import com.mycorrhizal.crm.feature.timelineentities.PreferencesScreen
import com.mycorrhizal.crm.feature.tracking.DeviceRegistrationViewModel
import com.mycorrhizal.crm.feature.trash.TrashScreen
import com.mycorrhizal.crm.feature.users.UsersScreen
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.model.network.ShareGrantEntityTypes
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.model.util.TimeFormatPreference
import com.mycorrhizal.crm.ui.LocalDateFormat
import com.mycorrhizal.crm.ui.LocalDrawerOpen
import com.mycorrhizal.crm.ui.LocalIs24Hour
import com.mycorrhizal.crm.ui.LocalIsApiTokenSession
import com.mycorrhizal.crm.ui.LocalPendingShareGrantCount
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerUrl
import com.mycorrhizal.crm.ui.LocalServerVersion
import com.mycorrhizal.crm.ui.LocalUnsentCount
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.selectionIndicator
import com.mycorrhizal.crm.ui.theme.LocalBrandBarColors
import com.mycorrhizal.crm.ui.theme.LocalThemeExtras
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Issue #1263 / ADR 0028 Decision 2: a nav entry is shown only when the
 * connected deployment offers its capability. Fail-open when the set is unknown
 * ([ServerCapabilitiesInfo.Unknown]) so an unreachable /health never hides
 * navigation. So far only the shares inbox has a server-gated token; the rest of
 * the drawer is available on every deployment.
 */
private fun isDestinationAvailable(
    item: TopLevelDestination,
    capabilities: ServerCapabilitiesInfo,
    serverVersion: AppVersion?
): Boolean = when (item.route) {
    "shares" -> capabilities.supports(ServerCapability.CONTACT_SHARES)

    // Issue #2649: `/entities` needs a v1.7.0 server (#2527).
    "entities" -> ServerCapabilities.isSupported(serverVersion, ServerFeature.ENTITIES)

    else -> true
}

/**
 * Whether the standing-share surfaces (and so the pending-share badge and its `/share-grants`
 * count request) are offered: the deployment must offer shares at all, and the connected server
 * must be new enough to have `/share-grants*` (v1.7.0, issue #2527). The "Shares" drawer entry
 * itself is the one-time contact-share inbox, a baseline capability, so it is not gated by this.
 */
internal fun standingSharesOffered(
    capabilities: ServerCapabilitiesInfo,
    serverVersion: AppVersion?
): Boolean = capabilities.supports(ServerCapability.CONTACT_SHARES) &&
    ServerCapabilities.isSupported(serverVersion, ServerFeature.SHARE_GRANTS)

/**
 * ADR 0028 ("arm64-v8a only") / issue #1262: the embedded server ships only for
 * arm64-v8a, so on any other ABI the `Local` kind is not offered and the "Use on
 * this device only" entry is hidden. The build flag is the kill switch;
 * this is the runtime capability check.
 */
@Composable
private fun localModeAvailable(): Boolean {
    val context = LocalContext.current
    return BuildConfig.LOCAL_MODE_ENABLED && LocalServerAvailability.isSupported(context)
}

/**
 * Navigation to a top-level destination or deep link: always collapse the
 * back stack to the start destination with save/restore, single-top. This is
 * the "natural stack position" contract for both the drawer/rail and for
 * notification deep links — back from a pushed route returns to the dashboard,
 * never to a stale intermediate screen or a blank stack (issue #679).
 * Extracted so the back-stack behavior is unit-testable against a real
 * [NavHostController].
 *
 * Issue #1399: a route that carries arguments — a query arg (`contacts?search=X`) or a
 * path arg (`contacts/8`) — must NOT restore saved state. `restoreState` resurrects the
 * previously saved back-stack entry with its OLD arguments (and ViewModel), so a
 * `mycorrhizal://search?q=X` link landed on the stale unfiltered Contacts, and
 * `mycorrhizal://contacts/8` after contact 7 showed contact 7. Skipping the restore makes
 * the link create a fresh entry carrying the new argument. Only the argument-free
 * top-level (drawer/rail) routes — single segments such as `notes` — keep save/restore.
 */
internal fun NavHostController.navigateToRoot(route: String) {
    val carriesArgs = route.contains('?') || route.contains('/')
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = !carriesArgs
    }
}

/**
 * Issue #150: whether the route lives inside the contacts workflow — the one
 * section that becomes a two-pane list/detail on expanded widths. `merge` is
 * included because it is part of the contact workflow (reached from the detail
 * screen). Pure so the host-level width-class tests assert the boundary.
 */
internal fun isInContactsSection(route: String?): Boolean = route == "contacts" ||
    route == "contacts?search={search}" ||
    route == "merge" ||
    route?.startsWith("contacts/") == true ||
    route?.startsWith("merge/") == true

private fun androidx.compose.ui.graphics.Color.toArgbCompat(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(),
    (red * 255).toInt(),
    (green * 255).toInt(),
    (blue * 255).toInt()
)

// Hilt-rooted root composable: hosts the full DI/nav graph plus the
// OS BiometricPrompt/Keystore gate, none of which the JVM unit runner can
// compose (same precedent as the MainActivity/*Module JACOCO_EXCLUDES); the
// security-critical branch decision is factored into the covered
// rootSurface() pure function.
@Composable
fun MycorrhizalApp(
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    mainViewModel: MainViewModel = hiltViewModel(),
    deepLinks: kotlinx.coroutines.flow.Flow<PendingDeepLink?> = kotlinx.coroutines.flow.flowOf(
        null
    ),
    onDeepLinkHandled: () -> Unit = {},
    // ADR 0029 §6 (issue #1271): shared text waiting for the contact picker.
    shares: kotlinx.coroutines.flow.Flow<PendingShare?> = kotlinx.coroutines.flow.flowOf(null),
    onShareHandled: () -> Unit = {},
    // Issue #965: starts the native OIDC flow. The Activity owns the PKCE
    // generation + on-device verifier storage and the browser launch, so this
    // is injected rather than built inline (the pre-#965 shape constructed a
    // bare login URL here with no state/PKCE binding).
    onStartOidc: (String) -> Unit = {},
    // #203: the OIDC-return failure Toast is replaced by LoginScreen's own
    // SnackbarHostState — both failure paths in MainActivity.handleOidcReturn
    // leave the session logged out, so this is only ever consumed by the
    // unauthenticated branch below, never MainScaffold.
    oidcError: kotlinx.coroutines.flow.Flow<String?> = kotlinx.coroutines.flow.flowOf(null),
    onOidcErrorShown: () -> Unit = {}
) {
    val session by mainViewModel.session.collectAsStateWithLifecycle()
    // #2939: retry a profile fetch that failed while the server was unreachable.
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        mainViewModel.onAppResumed()
    }
    // Issue #722: when a persisted session is resumed the authenticated tree
    // may have to pass the local (biometric / device-PIN) check first. The
    // app-lock state is collected here so the main tree is only composed once
    // the gate has cleared (rootSurface never returns Main while Resolving).
    val appLockState by mainViewModel.appLockState.collectAsStateWithLifecycle()
    // Issue #528: the client/server compatibility gate. When it resolves to a
    // required force-update, the root swaps to the blocking screen; the
    // server-outdated notice (a separate, non-blocking signal) rides on top of
    // the main tree and is dismissed in the ViewModel.
    val compatibilityGate by mainViewModel.compatibilityGate.collectAsStateWithLifecycle()
    val serverOutdatedNoticeVersion by mainViewModel.serverOutdatedNoticeVersion.collectAsStateWithLifecycle()
    // Issue #692: the resolved server version feeds the per-feature capability
    // gates (provided to the main tree via LocalServerVersion) and the
    // device-grant enrollment offer. Null until the per-session check resolves.
    val serverVersion by mainViewModel.serverVersion.collectAsStateWithLifecycle()
    // Issue #1263: the capability set the deployment declared on /health, which
    // gates navigation and settings entries.
    val serverCapabilities by mainViewModel.serverCapabilities.collectAsStateWithLifecycle()

    // Issue #722: the one-shot biometric-enrollment prompt fires right after
    // an interactive login (password / API token / 2FA / register auto-login),
    // never on a cold-start session resume. Shown as its own dialog window, so
    // it can be mounted after the surface branch below without a layout box.
    var showEnrollmentPrompt by rememberSaveable { mutableStateOf(false) }

    // Issue #4040: what the main tree keeps while the lock screen replaces it.
    val retention: ActiveProfileViewModel = hiltViewModel()

    // Issue #202: the status-bar style is owned here, above the isLoggedIn
    // branch, so the auth screens get it too. They have no green app bar — the
    // bone surface runs straight up behind the status bar — but MainActivity's
    // `enableEdgeToEdge` (which only runs in onCreate) leaves the launch-time
    // green-app-bar style in place for them: white icons on cream, 1.09:1.
    // One effect for both trees keeps the primary-vs-everything-else inversion
    // rule in exactly one place (see the detailed note in MainScaffold's doc
    // above -- the rule still applies as written there). The drawer state is
    // hoisted here because this effect needs it; MainScaffold takes it as a
    // parameter.
    //
    // The contact detail screen owns the bar while it is composed (per its
    // collapse state); this effect's keys don't change on navigation, so it
    // never re-runs over it -- the same guarantee MainScaffold's effect gave.
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerOpen = drawerState.isOpen
    val activity = checkNotNull(LocalActivity.current) { "not hosted in an Activity" }
    val primaryArgb = MaterialTheme.colorScheme.primary.toArgbCompat()
    // #3114: the app bar (and so the status bar behind it) is the light palette's brand
    // colour in both modes, not the mode's `primary`.
    val brandBarArgb = LocalBrandBarColors.current.container.toArgbCompat()
    val surfaceArgb = MaterialTheme.colorScheme.surface.toArgbCompat()
    val surfaceContainerLowArgb = MaterialTheme.colorScheme.surfaceContainerLow.toArgbCompat()
    val onPrimaryBar = session.isLoggedIn && !drawerOpen
    val statusBarArgb = when {
        onPrimaryBar -> brandBarArgb
        session.isLoggedIn -> surfaceContainerLowArgb
        else -> surfaceArgb
    }
    val navigationBarArgb = navigationBarBackground(
        darkTheme = darkTheme,
        sdkInt = Build.VERSION.SDK_INT,
        surface = surfaceArgb,
        primary = primaryArgb
    )
    // Issue #1771: both bars follow the resolved `darkTheme` on a live Settings theme
    // switch. Issue #3270: on API 35+ the window colour setters are no-ops, so the
    // backdrop below is what actually paints the bars and must follow the same values.
    SystemBarsEffect(
        window = activity.window,
        darkTheme = darkTheme,
        onPrimaryBar = onPrimaryBar,
        statusBarColor = statusBarArgb,
        navigationBarColor = navigationBarArgb
    )

    // Issue #722: the root branches on where the user is in the session +
    // local-auth flow. While the app-lock controller is still deciding
    // (GateResolving) nothing is rendered — never a frame of the session's
    // data in front of the gate it may be about to require.
    SystemBarBackdrop(
        statusBarColor = statusBarArgb,
        navigationBarColor = navigationBarArgb,
        modifier = modifier.fillMaxSize()
    ) {
        val surface = rootSurface(session.isLoggedIn, compatibilityGate, appLockState)
        when (surface) {
            RootSurface.Auth -> {
                // M26: the unauthenticated tree is a tiny router over the auth
                // screens — login, register, forgot-password — since they are not
                // part of the main NavHost. The system back button returns to the
                // login screen from the register/forgot screens instead of exiting
                // the app (review-pass fix).
                var authScreen by rememberSaveable { mutableStateOf(AuthScreen.LOGIN) }
                val oidcErrorState by oidcError.collectAsStateWithLifecycle(initialValue = null)
                BackHandler(enabled = authScreen != AuthScreen.LOGIN) {
                    authScreen = AuthScreen.LOGIN
                }
                when (authScreen) {
                    AuthScreen.LOGIN -> LoginScreen(
                        onLoggedIn = {
                            // session flow flips isLoggedIn, recomposition swaps
                            // the tree; issue #722 then offers biometric sign-in.
                            showEnrollmentPrompt = true
                        },
                        // Issue #965: the Activity builds the binding (state +
                        // S256 PKCE challenge) and launches the browser; the
                        // callback's code is redeemable only with the on-device
                        // verifier.
                        onSignInWithSso = onStartOidc,
                        onRegisterClick = { authScreen = AuthScreen.REGISTER },
                        onForgotPasswordClick = { authScreen = AuthScreen.FORGOT_PASSWORD },
                        // ADR 0028 Decision 2: off until the embedded host (#1262).
                        localModeEnabled = localModeAvailable(),
                        onUseLocalOnly = mainViewModel::useLocalOnly,
                        oidcError = oidcErrorState,
                        onOidcErrorShown = onOidcErrorShown
                    )

                    AuthScreen.REGISTER -> RegisterScreen(
                        onRegistered = {
                            // auto-login flips isLoggedIn; offer biometric sign-in.
                            showEnrollmentPrompt = true
                        },
                        onBack = { authScreen = AuthScreen.LOGIN }
                    )

                    AuthScreen.FORGOT_PASSWORD -> ForgotPasswordScreen(
                        onBack = { authScreen = AuthScreen.LOGIN }
                    )
                }
            }

            RootSurface.GateResolving -> {
                // Authenticated but the app-lock controller has not yet decided
                // whether the local check is due (its flows hydrate asynchronously
                // at startup). Compose nothing for the few milliseconds this takes.
            }

            RootSurface.AppLock -> {
                AppLockScreen()
            }

            // Issue #528/#692: the server declared this client version unsupported,
            // or (ServerTooOld) reports an older-than-baseline version. Both are
            // deliberately above the app-lock gate in the root ordering and above
            // the logged-out auth tree — they render no session data, so there is
            // nothing for the device's local gate to protect on them, and the auth
            // screen is not worth showing against a server that will refuse this
            // build or that this app cannot work with.
            RootSurface.ForceUpdate -> {
                val gate = compatibilityGate as? CompatibilityGate.ForceUpdate
                val loggedIn = session.isLoggedIn
                ForceUpdateScreen(
                    requiredVersion = gate?.requiredVersion.orEmpty(),
                    currentVersion = BuildConfig.VERSION_NAME,
                    serverUrl = session.serverUrl,
                    loggedIn = loggedIn,
                    onLogout = mainViewModel::logout,
                    onBackToLogin = if (loggedIn) null else mainViewModel::dismissPreLoginGate
                )
            }

            RootSurface.ServerTooOld -> {
                val loggedIn = session.isLoggedIn
                ServerTooOldScreen(
                    // The gate only resolves when a server version was parsed, so
                    // serverVersion is non-null here; the fallback keeps the
                    // composable total for tests.
                    serverVersion = serverVersion?.toString().orEmpty(),
                    requiredVersion = ServerCapabilities.MIN_SUPPORTED_SERVER_VERSION.toString(),
                    serverUrl = session.serverUrl,
                    loggedIn = loggedIn,
                    onLogout = mainViewModel::logout,
                    onBackToLogin = if (loggedIn) null else mainViewModel::dismissPreLoginGate
                )
            }

            // The main tree is composed below, where its state outlives the other surfaces.
            // Issue #4316: its question is never asked over the app lock or the login screen.
            RootSurface.Main -> {
                HeldItemsPrompt()
                QueueRemovedNoticePrompt(session.dateFormat ?: DateFormat.EU)
            }
        }
        // ADR 0052: over whichever root surface asked.
        val signOut by mainViewModel.signOutPrompt.collectAsStateWithLifecycle()
        signOut?.let { SignOutDataLossDialog(it, mainViewModel::onSignOutDataLoss) }
        val localOnly by mainViewModel.localOnlyPrompt.collectAsStateWithLifecycle()
        localOnly?.let { LocalOnlyDataLossDialog(it, mainViewModel::onLocalOnlyDataLoss) }
        RetainedMainTree(
            shown = surface == RootSurface.Main,
            // Until the lock state resolves, "logged out" may only mean "not yet hydrated".
            sessionEnded = !session.isLoggedIn && appLockState != AppLockState.Resolving,
            retention = retention
        ) {
            Box(Modifier.fillMaxSize()) {
                MainScaffold(
                    drawerState = drawerState,
                    serverUrl = session.serverUrl.orEmpty(),
                    dateFormat = session.dateFormat ?: DateFormat.EU,
                    username = session.username,
                    isApiToken = session.isApiToken,
                    serverVersion = serverVersion,
                    serverCapabilities = serverCapabilities,
                    deepLinks = deepLinks,
                    onDeepLinkHandled = onDeepLinkHandled,
                    shares = shares,
                    onShareHandled = onShareHandled
                )
                val outdatedVersion = serverOutdatedNoticeVersion
                if (outdatedVersion != null) {
                    // Floats above the bottom of the screen rather than
                    // docking at the top: docked there, it rendered behind
                    // the status bar icons and its dismiss button was
                    // unreachable, since the system status/nav bars are
                    // always the topmost z-layer. windowInsetsPadding keeps
                    // the extra 48dp clear of any system navigation bar
                    // (gesture pill or 3-button); overlapping app content
                    // below that is fine since the notice is dismissible.
                    ServerOutdatedNotice(
                        serverVersion = outdatedVersion,
                        currentVersion = BuildConfig.VERSION_NAME,
                        onDismiss = mainViewModel::onServerOutdatedNoticeDismissed,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(start = 16.dp, end = 16.dp, bottom = 48.dp)
                    )
                }
            }
        }
    }

    // Issue #722: the one-shot biometric-enrollment prompt after an
    // interactive login. Its dialog renders in its own window, so mounting it
    // here (above every surface) needs no layout container.
    // Issue #692 / #4449: suppressed where enrollment would fail mid-flow (see
    // offersBiometricEnrollment).
    if (showEnrollmentPrompt &&
        offersBiometricEnrollment(session.isApiToken, serverVersion)
    ) {
        BiometricEnrollmentPromptHost(onDone = { showEnrollmentPrompt = false })
    }
}

/**
 * Issue #722: where the root should go for a (session, app-lock) pair. Pure so
 * the security-critical "never render the main tree before the gate" rule is
 * unit-tested without a composable host.
 *
 * Issue #528/#692: the compatibility gates are threaded through the same
 * decision. They are checked BEFORE everything else, including the logged-out
 * auth tree: a required force-update (this build below the server's floor) and
 * a server-too-old (server below this app's 1.0.0 baseline) are blocking
 * surfaces that render no session data, so there is nothing for the device's
 * local gate to protect on them — and the auth screen is not worth showing
 * against a server that will refuse it.
 */
internal enum class RootSurface { Auth, ForceUpdate, ServerTooOld, GateResolving, AppLock, Main }

internal fun rootSurface(
    isLoggedIn: Boolean,
    compatibilityGate: CompatibilityGate,
    appLockState: AppLockState
): RootSurface = when {
    compatibilityGate is CompatibilityGate.ForceUpdate -> RootSurface.ForceUpdate
    compatibilityGate is CompatibilityGate.ServerTooOld -> RootSurface.ServerTooOld
    !isLoggedIn -> RootSurface.Auth
    appLockState == AppLockState.Resolving -> RootSurface.GateResolving
    appLockState == AppLockState.Locked -> RootSurface.AppLock
    else -> RootSurface.Main
}

/** The M26 unauthenticated-tree router destinations. */
private enum class AuthScreen { LOGIN, REGISTER, FORGOT_PASSWORD }

@Composable
private fun MainScaffold(
    drawerState: DrawerState,
    serverUrl: String,
    dateFormat: String = DateFormat.EU,
    username: String? = null,
    isApiToken: Boolean = false,
    serverVersion: AppVersion? = null,
    serverCapabilities: ServerCapabilitiesInfo = ServerCapabilitiesInfo.Unknown,
    deepLinks: kotlinx.coroutines.flow.Flow<PendingDeepLink?> = kotlinx.coroutines.flow.flowOf(
        null
    ),
    onDeepLinkHandled: () -> Unit = {},
    shares: kotlinx.coroutines.flow.Flow<PendingShare?> = kotlinx.coroutines.flow.flowOf(null),
    onShareHandled: () -> Unit = {}
) {
    val navController = rememberNavController()
    val currentOnDeepLinkHandled = rememberUpdatedState(onDeepLinkHandled)
    val currentOnShareHandled = rememberUpdatedState(onShareHandled)
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val currentRoute = currentDestination?.route
    val scope = rememberCoroutineScope()
    val activity = checkNotNull(LocalActivity.current) { "not hosted in an Activity" }
    // M25: the language setting needs the whole activity recreated so
    // attachBaseContext re-wraps resources in the new locale.
    val recreateActivity = { activity.recreate() }

    // Issue #150: the phone experience (modal drawer + single-pane screens) and
    // the tablet experience (NavigationRail + two-pane contacts list/detail)
    // are the same route graph in two frames, split on the window width class.
    // The drawer is never opened at Expanded, so drawerState.isOpen stays false
    // there and every screen below reads the tablet-side default.
    val windowSizeClass = calculateWindowSizeClass(activity)
    val isTwoPane = usesPermanentNavigation(windowSizeClass)

    // M5 §6.6 (issue #152): consume notification deep links as they arrive and
    // drive the NavHost. The session-flow guard means a tap that lands while the
    // auth tree is up is deferred until a session exists (the link is retained
    // by the flow until it is consumed).
    LaunchedEffect(deepLinks) {
        deepLinks.filterNotNull().collect { link ->
            // ADR 0029 §4: a link older than the TTL is dropped, not navigated.
            if (!link.isExpired(System.currentTimeMillis())) {
                deepLinkRoute(link.uri)?.let { route ->
                    navController.navigateToRoot(route)
                }
            }
            currentOnDeepLinkHandled.value()
        }
    }

    // ADR 0029 §6 (issue #1271): shared text opens the "Share to…" contact picker. Only
    // composed once the main tree is (after login, the compatibility gate and app lock), so
    // the lock screen always comes first. An expired share is dropped, not navigated, and
    // the stashed text is discarded if this tree is torn down (logout / lock) mid-flow.
    val shareIntake = hiltViewModel<ShareIntakeViewModel>()
    DisposableEffect(Unit) { onDispose { shareIntake.discardAll() } }
    LaunchedEffect(shares) {
        shares.filterNotNull().collect { share ->
            if (!share.isExpired(System.currentTimeMillis())) {
                navController.navigate(sharePickerRoute(shareIntake.stash(share.text)))
            }
            currentOnShareHandled.value()
        }
    }

    // Issue #2293 / ADR 0042 decision 11: the in-app pending-share badge. Only a count is held
    // here. It is refreshed when the drawer opens and while on a shares screen (where the
    // count changes), and only where the deployment offers shares at all.
    val shareBadge = hiltViewModel<ShareGrantBadgeViewModel>()
    val pendingShares by shareBadge.pendingCount.collectAsStateWithLifecycle()
    val sharesOffered = standingSharesOffered(serverCapabilities, serverVersion)
    val onSharesScreen = currentRoute?.startsWith("shares") == true
    LaunchedEffect(drawerState.isOpen, onSharesScreen, sharesOffered) {
        if (sharesOffered) shareBadge.refresh()
    }

    // M5 §5a (issue #152): registers/deletes this install's FCM device with the
    // server as the session flips between logged-in and logged-out. Deliberately
    // not stored: it only reacts to session transitions.
    hiltViewModel<DeviceRegistrationViewModel>()

    // ADR 0052: the unsent count on the Data destination; it follows the queue by itself.
    val unsentCount by hiltViewModel<UnsentBadgeViewModel>().count.collectAsStateWithLifecycle()

    // Issue #1826: an authenticated 403 re-reads /users/me (RoleRefresher). When that
    // finds the user is no longer an admin while they sit on an admin-only screen,
    // send them to the dashboard and say why. The admin entry points elsewhere vanish
    // on their own (they read SessionState.isAdmin). Created before the NavHost so no
    // screen's 403 can precede the listener.
    val permissionChange = hiltViewModel<PermissionChangeViewModel>()
    val permissionsSnackbar = remember { SnackbarHostState() }
    val permissionsChangedMessage = stringResource(R.string.permissions_changed)
    LaunchedEffect(permissionChange) {
        navController.leaveAdminScreenOnDemotion(permissionChange.demotions) {
            permissionsSnackbar.showSnackbar(permissionsChangedMessage)
        }
    }

    // Issue #4031: screens saved under the previous server profile must not come back.
    val activeProfile = hiltViewModel<ActiveProfileViewModel>()
    LaunchedEffect(activeProfile) {
        navController.discardSavedStacksOnProfileSwitch(activeProfile.profileIds)
    }

    // The status bar is owned by MycorrhizalApp (issue #202), not this
    // scaffold, so the unauthenticated tree gets it too. Its documented
    // behaviour is unchanged for this tree:
    //
    // Default status bar for the always-green app-bar screens: brand green
    // (primary) background, icons following the theme. The contact detail
    // overrides this per its collapse state. When the drawer is open its
    // surfaceContainerLow surface shows under the status bar, so the status
    // bar follows that surface instead (other apps do the same inversion).
    //
    // isAppearanceLightStatusBars has two rules depending on what is behind the bar:
    // the brand bar is the light palette's primary in both modes (#3114), so its icon
    // tone follows that colour's luminance (statusBarLightAppearance); the page
    // surfaces (surface/surfaceContainerLow) follow the intuitive direction, `!darkTheme`.

    // Issue #150: a destination tap navigates the same way from the rail and the
    // drawer. Closing the drawer is a no-op at Expanded (it never opens), so one
    // callback serves both frames.
    val onDestinationClick = { route: String ->
        scope.launch { drawerState.close() }
        navController.navigateToRoot(route)
    }
    val onMenuClick: () -> Unit = { scope.launch { drawerState.open() } }

    // M5 §3.1: the server origin reaches every avatar so relative photo paths
    // resolve to per-server absolute URLs (which are also Coil's disk-cache
    // keys — see LocalServerUrl). Issue #692: the resolved server version
    // reaches every capability-gated screen the same way; null (unknown) fails
    // open to everything being available.
    CompositionLocalProvider(
        LocalDrawerOpen provides drawerState.isOpen,
        LocalServerUrl provides serverUrl,
        LocalIsApiTokenSession provides isApiToken,
        LocalDateFormat provides dateFormat,
        LocalIs24Hour provides TimeFormatPreference.AUTO.is24Hour(
            android.text.format.DateFormat.is24HourFormat(LocalContext.current)
        ),
        LocalServerVersion provides serverVersion,
        LocalServerCapabilities provides serverCapabilities,
        LocalPendingShareGrantCount provides if (sharesOffered) pendingShares else 0,
        LocalUnsentCount provides unsentCount
    ) {
        MainNavScaffold(
            currentRoute = currentRoute,
            windowSizeClass = windowSizeClass,
            drawerState = drawerState,
            onDestinationClick = onDestinationClick,
            username = username,
            serverHost = serverHostOf(serverUrl),
            // Issue #1758: the header opens Servers, so which server you are on is also
            // where you switch it.
            onHeaderClick = { onDestinationClick("servers") }
        ) {
            AdaptiveMainContent(
                isTwoPane = isTwoPane,
                currentRoute = currentRoute,
                constrainWidth = constrainsSinglePane(windowSizeClass.widthSizeClass),
                // The NavHost is the content in single-pane mode and the
                // *detail* pane in two-pane mode — the same graph either way,
                // only the frame around it changes.
                content = {
                    Box(modifier = Modifier.fillMaxSize()) {
                        WithViewModelStore(activeProfile.navStore) {
                            AppNavGraph(
                                navController = navController,
                                isTwoPane = isTwoPane,
                                onMenuClick = onMenuClick,
                                onLocaleChanged = recreateActivity
                            )
                        }
                        // Issue #1826: explains why an admin-only screen closed.
                        SnackbarHost(
                            hostState = permissionsSnackbar,
                            modifier = Modifier.align(
                                Alignment.BottomCenter
                            ).navigationBarsPadding()
                        )
                    }
                },
                // Issue #150: at Expanded, the contacts list is a persistent
                // left pane outside the NavHost (so it survives selecting
                // contacts and drilling into their sub-screens). The hamburger
                // is omitted (onMenuClick = null): at Expanded the drawer is
                // replaced by the rail.
                listPane = {
                    // The list pane's ViewModel lives outside the NavHost, so it never sees
                    // the `contacts?search=` arg through its SavedStateHandle: apply a
                    // deep-link search here instead (ADR 0029 §4, issue #1269). Nor does
                    // clearing saved stacks reach it, hence its own store (issue #4031).
                    val listViewModel: ContactListViewModel =
                        hiltViewModel(rememberProfileScopedOwner(activeProfile.paneStore))
                    val entry by navController.currentBackStackEntryAsState()
                    val deepLinkSearch = entry?.arguments?.getString(
                        ContactListViewModel.SEARCH_ARG
                    )
                    LaunchedEffect(entry) {
                        if (!deepLinkSearch.isNullOrBlank()) {
                            listViewModel.onSearchQueryChange(
                                deepLinkSearch
                            )
                        }
                    }
                    ContactListScreen(
                        viewModel = listViewModel,
                        onContactClick = { id -> navController.navigate("contacts/$id") },
                        onCreateContact = { navController.navigate("contacts/new") },
                        onOpenEntity = { id -> navController.navigate("entities/$id") },
                        onImportContacts = { navController.navigate("import") },
                        onReviewDuplicates = { navController.navigate("duplicates") },
                        onMergeSelected = { primary, others ->
                            navController.navigate(bulkMergeRoute(primary, others))
                        },
                        onMenuClick = null
                    )
                }
            )
        }
    }
}

/**
 * #2212: the merge route for a bulk selection — the first of [others] is the first pair, the
 * rest ride along as the queue folded into [primary] one pair at a time.
 */
internal fun bulkMergeRoute(primary: Int, others: List<Int>): String {
    val base = "merge/$primary?mergeId=${others.first()}"
    val rest = others.drop(1)
    return if (rest.isEmpty()) base else "$base&queue=${rest.joinToString(",")}"
}

/**
 * Issue #1776: the permanent frame (rail, plus the two-pane contacts list/detail)
 * starts at **Medium** width, as M3 recommends, not only at Expanded. A phone in
 * landscape is Expanded wide (~914dp) but Compact tall (~411dp); issue #1419
 * showed an 80dp rail has no vertical room there, so the permanent frame still
 * requires at least Medium height. Otherwise the modal drawer (one scrolling
 * list) is kept.
 */
internal fun usesPermanentNavigation(windowSizeClass: WindowSizeClass): Boolean =
    windowSizeClass.widthSizeClass != WindowWidthSizeClass.Compact &&
        windowSizeClass.heightSizeClass != WindowHeightSizeClass.Compact

/*
 * Issue #150/#1776: the app frame. Unless [usesPermanentNavigation] this is the
 * existing modal drawer wrapping [content]; at Medium/Expanded the drawer is
 * replaced by a [NavigationRail] whose "More" item re-opens the full grouped
 * drawer. Stateless so host-level width-class tests can drive it with a fake
 * [WindowSizeClass] and slot content.
 */

/**
 * Issue #1923: whether a screen reader's touch exploration is active. While it
 * is, one-finger swipes belong to the reader's traversal, so the modal drawer's
 * edge-swipe gesture must stay disabled; the drawer remains reachable from the
 * Menu icon (phones) and the rail's More item (tablets). Reads the live value
 * and follows changes, so enabling/disabling TalkBack does not require a
 * process restart.
 */
@Composable
private fun rememberTouchExplorationEnabled(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) {
        context.getSystemService(AccessibilityManager::class.java)
    }
    var enabled by remember(manager) {
        mutableStateOf(manager?.isTouchExplorationEnabled == true)
    }
    DisposableEffect(manager) {
        if (manager == null) return@DisposableEffect onDispose { }
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { enabled = it }
        manager.addTouchExplorationStateChangeListener(listener)
        enabled = manager.isTouchExplorationEnabled
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

@Composable
internal fun MainNavScaffold(
    currentRoute: String?,
    windowSizeClass: WindowSizeClass,
    drawerState: DrawerState,
    onDestinationClick: (String) -> Unit,
    username: String? = null,
    serverHost: String? = null,
    onHeaderClick: () -> Unit = {},
    // Issue #1776: injected so the host-level test can prove the rail's content
    // is inset below the status bar; production always uses the real insets.
    railInsets: WindowInsets = WindowInsets.statusBars,
    content: @Composable () -> Unit
) {
    val permanent = usesPermanentNavigation(windowSizeClass)
    val scope = rememberCoroutineScope()
    val touchExplorationEnabled = rememberTouchExplorationEnabled()
    // The same content slot is composed under the rail or directly under the
    // drawer depending on the width class. movableContentOf keeps its internal
    // state when that frame switches; rememberUpdatedState keeps the latest
    // caller lambda without re-creating the movable content.
    val currentContent = rememberUpdatedState(content)
    val movableContent = remember { movableContentOf { currentContent.value() } }
    // The drawer stays mounted at permanent widths too: the rail's "More" item is
    // the way to reach the destinations the primary rail set leaves out.
    ModalNavigationDrawer(
        drawerState = drawerState,
        // Issue #1923: with a screen reader on, one-finger swipes are its
        // next/previous-item navigation; the edge swipe must not open the
        // drawer out from under them. Menu/More still open it explicitly.
        gesturesEnabled = !touchExplorationEnabled,
        drawerContent = {
            DrawerContent(
                currentRoute = currentRoute,
                onDestinationClick = onDestinationClick,
                username = username,
                serverHost = serverHost,
                onHeaderClick = onHeaderClick,
                // #3223: a closed drawer is off-screen; keep its entries out of the keyboard
                // focus order so Tab never lands on a control the user cannot see.
                focusable = drawerState.currentValue != DrawerValue.Closed ||
                    drawerState.targetValue != DrawerValue.Closed
            )
        }
    ) {
        if (permanent) {
            Row(Modifier.fillMaxSize()) {
                MycorrhizalNavigationRail(
                    currentRoute = currentRoute,
                    onDestinationClick = onDestinationClick,
                    // Issue #1776: the rail shows only the primary destinations; "More"
                    // opens the full grouped drawer instead of scrolling a 15-item rail.
                    onMoreClick = { scope.launch { drawerState.open() } },
                    insets = railInsets
                )
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Box(Modifier.weight(1f).fillMaxHeight()) { movableContent() }
            }
        } else {
            movableContent()
        }
    }
}

/**
 * Issue #150: the width of an M3 [NavigationRail]. Issue #1776 widened it from
 * 80dp so a translated two-word label ("Tableau de bord") fits without an
 * ellipsis; the rail is only used at Medium+ where the extra 16dp is affordable.
 */
private val NavigationRailWidth = 96.dp

/**
 * Issue #1776: the rail's primary destinations — the People group from the
 * #1758 registry (seven entries). Everything else (Interactions, Data & admin,
 * and Settings) is reached through "More", which opens the full grouped drawer.
 * Keeping the rail to this stable primary set is what stops the labels
 * truncating and the rail scrolling at font scale 1.0: the longest of these
 * labels fits the rail's two-line slot in every shipped locale.
 */
internal val railDestinations: List<TopLevelDestination> =
    navDestinationsIn(NavGroup.PEOPLE).filter { it.route != "entities" }

/**
 * Issue #1776: the permanent-width navigation. It shows [railDestinations] plus
 * a "More" item, so the rail never scrolls a fifteen-entry list and every label
 * fits its two-line slot. Issue #1263: entries the connected deployment does not offer
 * are hidden, exactly as in the drawer.
 *
 * The status-bar area is painted `primary` behind the white (on-primary) status
 * icons, and the rail's own `surfaceContainerLow` starts below it — without the
 * inset its cream top drew under the launch-time white icons (issue #1776).
 */
@Composable
private fun MycorrhizalNavigationRail(
    currentRoute: String?,
    onDestinationClick: (String) -> Unit,
    onMoreClick: () -> Unit,
    insets: WindowInsets
) {
    // Issue #1263: hide entries the connected deployment does not offer.
    val capabilities = LocalServerCapabilities.current
    val serverVersion = LocalServerVersion.current
    val items = railDestinations.filter { isDestinationAvailable(it, capabilities, serverVersion) }
    // "More" stands in for every destination outside the primary set, so it is
    // selected while the current route lives behind it rather than in the rail.
    val moreSelected = items.none { isSelected(currentRoute, it) }
    Box(
        modifier = Modifier
            .width(NavigationRailWidth)
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.primary)
    ) {
        NavigationRail(
            modifier = Modifier
                .fillMaxHeight()
                .windowInsetsPadding(insets)
                .testTag("navigation-rail"),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                items.forEach { item ->
                    RailDestinationItem(
                        item = item,
                        currentRoute = currentRoute,
                        onDestinationClick = onDestinationClick
                    )
                }
                Spacer(Modifier.height(8.dp))
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                Spacer(Modifier.height(8.dp))
                NavigationRailItem(
                    selected = moreSelected,
                    onClick = onMoreClick,
                    // ADR 0052: Data lives behind More, so the unsent count is shown on it.
                    icon = {
                        BadgedIcon(
                            Icons.Outlined.MoreHoriz,
                            LocalUnsentCount.current,
                            R.plurals.unsent_badge_count
                        )
                    },
                    label = {
                        Text(
                            stringResource(R.string.nav_more),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    alwaysShowLabel = true,
                    modifier = Modifier.testTag("rail-more").focusRing(
                        placement = FocusRingPlacement.Inside
                    )
                )
            }
        }
    }
}

@Composable
private fun RailDestinationItem(
    item: TopLevelDestination,
    currentRoute: String?,
    onDestinationClick: (String) -> Unit
) {
    NavigationRailItem(
        selected = isSelected(currentRoute, item),
        onClick = { onDestinationClick(item.route) },
        icon = { NavIcon(item) },
        label = {
            Text(
                stringResource(item.labelRes),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        },
        alwaysShowLabel = true,
        modifier = Modifier.testTag("rail-${item.route}").focusRing(
            placement = FocusRingPlacement.Inside
        )
    )
}

/**
 * Issue #1776: the widest a single-pane screen may get at Medium/Expanded. Wide
 * windows centre the content in this column instead of stretching a phone form
 * (or a 900dp dashboard card) across the whole tablet.
 */
internal val ContentMaxWidth = 840.dp

/** Issue #1776: whether [widthSizeClass] is wide enough to cap a single pane. */
internal fun constrainsSinglePane(widthSizeClass: WindowWidthSizeClass): Boolean =
    widthSizeClass != WindowWidthSizeClass.Compact

/**
 * The phone/compact-width navigation drawer. Issue #1402: the destinations sit
 * in a scrolling column under the fixed header. Directly in the sheet's
 * non-scrolling Column, 15 entries overflowed a phone screen and the trailing
 * ones (Settings first) were squeezed below 48dp or collapsed to zero height.
 *
 * Issue #1758: the header shows who is signed in and on which server (tap opens
 * Servers); destinations are grouped under [NavGroup] headings (TalkBack headings),
 * the current one is `selected`, and Settings is pinned below the scrolling list.
 * Internal so host-level tests can render it at a short height / large font scale.
 */
@Composable
internal fun DrawerContent(
    currentRoute: String?,
    onDestinationClick: (String) -> Unit,
    username: String? = null,
    serverHost: String? = null,
    onHeaderClick: () -> Unit = {},
    focusable: Boolean = true
) {
    // Issue #1263: hide entries the connected deployment does not offer.
    val capabilities = LocalServerCapabilities.current
    val serverVersion = LocalServerVersion.current
    ModalDrawerSheet {
        DrawerHeader(
            username = username,
            serverHost = serverHost,
            onClick = onHeaderClick,
            focusable = focusable
        )
        HorizontalDivider()
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .testTag("drawer-list")
        ) {
            NavGroup.entries.filter { it != NavGroup.FOOTER }.forEachIndexed { index, group ->
                val items = navDestinationsIn(
                    group
                ).filter { isDestinationAvailable(it, capabilities, serverVersion) }
                if (items.isEmpty()) return@forEachIndexed
                if (index > 0) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)
                    )
                }
                group.labelRes?.let { label ->
                    Text(
                        text = stringResource(label),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(start = 28.dp, end = 16.dp, top = 12.dp, bottom = 8.dp)
                            .testTag("drawer-group-${group.name.lowercase()}")
                            .semantics { heading() }
                    )
                }
                items.forEach { item ->
                    DrawerItem(item, currentRoute, onDestinationClick, focusable)
                }
            }
        }
        // Settings (and any future footer entry) stays reachable without scrolling.
        val footer = navDestinationsIn(
            NavGroup.FOOTER
        ).filter { isDestinationAvailable(it, capabilities, serverVersion) }
        if (footer.isNotEmpty()) {
            HorizontalDivider()
            footer.forEach { item -> DrawerItem(item, currentRoute, onDestinationClick, focusable) }
            Spacer(Modifier.height(8.dp))
        }
    }
}

/**
 * A destination's icon. The Shares entry carries the pending-standing-share count (issue #2293)
 * and the Data entry the unsent count (ADR 0052). A badge is a count only, and its TalkBack text
 * names it so it is not an unlabeled number.
 */
@Composable
private fun NavIcon(item: TopLevelDestination) {
    when (item.route) {
        "shares" -> BadgedIcon(
            item.icon,
            LocalPendingShareGrantCount.current,
            R.plurals.shares_pending_count
        )

        "data" -> BadgedIcon(item.icon, LocalUnsentCount.current, R.plurals.unsent_badge_count)

        else -> Icon(item.icon, contentDescription = null)
    }
}

@Composable
private fun BadgedIcon(icon: ImageVector, count: Int, @PluralsRes spoken: Int) {
    if (count > 0) {
        val description = pluralStringResource(spoken, count, count)
        BadgedBox(
            badge = {
                Badge(modifier = Modifier.semantics { contentDescription = description }) {
                    Text(count.toString())
                }
            }
        ) { Icon(icon, contentDescription = null) }
    } else {
        Icon(icon, contentDescription = null)
    }
}

@Composable
private fun DrawerItem(
    item: TopLevelDestination,
    currentRoute: String?,
    onDestinationClick: (String) -> Unit,
    focusable: Boolean = true
) {
    NavigationDrawerItem(
        // T100: labelLarge is 14sp -- Material's chip/button size, too small for the
        // app's only global nav. Bumped here rather than in Theme.kt because labelLarge
        // is also the M3 default for Button and Snackbar, so a global change would
        // resize every button in the app.
        label = {
            Text(
                stringResource(item.labelRes),
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp)
            )
        },
        // Issue #1758: selected is tied to the current route; the M3 item exposes it to
        // TalkBack as a selected tab-role node.
        selected = isSelected(currentRoute, item),
        onClick = { onDestinationClick(item.route) },
        icon = { NavIcon(item) },
        // The control radius (10dp, as web's bar), not M3's pill: a pill's round end clips the
        // 3dp selection bar to a crescent (#3118).
        shape = MaterialTheme.shapes.small,
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = LocalThemeExtras.current.selected
        ),
        modifier = Modifier.padding(horizontal = 8.dp).testTag("drawer-${item.route}")
            .focusProperties { canFocus = focusable }.focusRing()
            .selectionIndicator(isSelected(currentRoute, item), MaterialTheme.shapes.small)
    )
}

/**
 * Issue #1758: who is signed in and where. With several servers configured the
 * host is what tells them apart. Tapping opens the Servers screen. Falls back to
 * the app name when no session details are known.
 */
@Composable
private fun DrawerHeader(
    username: String?,
    serverHost: String?,
    onClick: () -> Unit,
    focusable: Boolean = true
) {
    val hasIdentity = !username.isNullOrBlank() || !serverHost.isNullOrBlank()
    if (!hasIdentity) {
        // #208: the sheet title carries heading semantics.
        Text(
            text = stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier
                .padding(16.dp)
                .testTag("drawer-header")
                .semantics { heading() }
        )
        return
    }
    val dash = stringResource(R.string.settings_value_placeholder)
    val description = stringResource(
        R.string.nav_header_description,
        username?.takeIf { it.isNotBlank() } ?: dash,
        serverHost?.takeIf { it.isNotBlank() } ?: dash
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .focusProperties { canFocus = focusable }
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClickLabel = stringResource(R.string.nav_header_action), onClick = onClick)
            .padding(16.dp)
            .testTag("drawer-header")
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = username?.takeIf { it.isNotBlank() } ?: stringResource(R.string.app_name),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        serverHost?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Issue #150: the two-pane contacts split for expanded widths — a persistent
 * list pane on the left, the selected destination on the right. Stateless so
 * host-level tests can assert both panes compose side by side.
 */
@Composable
internal fun ContactTwoPane(listPane: @Composable () -> Unit, detailPane: @Composable () -> Unit) {
    Row(Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .weight(0.38f)
                .fillMaxHeight()
                .testTag("two-pane-list")
        ) {
            listPane()
        }
        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(
            modifier = Modifier
                .weight(0.62f)
                .fillMaxHeight()
                .testTag("two-pane-detail")
        ) {
            detailPane()
        }
    }
}

/**
 * Issue #150/#1776: picks between the single-pane [content] and the two-pane
 * contacts split. The split applies at Medium/Expanded *and* on a
 * contacts-section route. Every other route stays single-pane; at Medium/
 * Expanded that pane is capped at [ContentMaxWidth] and centred, so a phone
 * form or dashboard does not stretch across the whole window. Stateless so
 * host-level width-class tests drive it directly.
 */
@Composable
internal fun AdaptiveMainContent(
    isTwoPane: Boolean,
    currentRoute: String?,
    constrainWidth: Boolean = false,
    listPane: @Composable () -> Unit = {},
    content: @Composable () -> Unit
) {
    // Both slots move between mutually-exclusive frames (two-pane, capped
    // single pane, bare single pane); movable content preserves their state
    // across that switch.
    val currentContent = rememberUpdatedState(content)
    val currentListPane = rememberUpdatedState(listPane)
    val movableContent = remember { movableContentOf { currentContent.value() } }
    val movableListPane = remember { movableContentOf { currentListPane.value() } }
    when {
        isTwoPane && isInContactsSection(currentRoute) ->
            ContactTwoPane(listPane = movableListPane, detailPane = movableContent)

        constrainWidth -> Box(
            modifier = Modifier.fillMaxSize().testTag("content-width-frame"),
            contentAlignment = Alignment.TopCenter
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = ContentMaxWidth)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .testTag("content-width-capped")
            ) {
                movableContent()
            }
        }

        else -> movableContent()
    }
}

/**
 * Issue #150: the right-hand pane's empty state on the bare `contacts` route at
 * Expanded — the list itself lives in the persistent left pane, so this is the
 * "nothing selected yet" hint.
 */
@Composable
private fun ContactListPlaceholder() {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.nav_contacts),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                colors = brandTopAppBarColors()
            )
        }
    ) { padding ->
        EmptyState(
            title = stringResource(R.string.contacts_select_contact),
            modifier = Modifier.fillMaxSize().padding(padding)
        )
    }
}

/**
 * The single route graph behind both phone and tablet. [isTwoPane] only changes
 * the bare `contacts` destination: at Expanded the list is the persistent left
 * pane, so that destination shows the placeholder instead. [onMenuClick] is the
 * app-level drawer opener on phones; at Expanded there is no drawer, so the
 * hamburger is omitted from every drawer-based screen (menu is null).
 */
@Composable
private fun AppNavGraph(
    navController: NavHostController,
    isTwoPane: Boolean,
    onMenuClick: () -> Unit,
    onLocaleChanged: () -> Unit
) {
    // Issue #150: no drawer at Expanded — drawer-based screens hide their
    // hamburger when this is null.
    val menu: (() -> Unit)? = if (isTwoPane) null else onMenuClick
    // Issue #160 / #1367: outbound integrations (GeoPulse, ...) are absent on an embedded local server.
    val integrationsAvailable = !LocalServerCapabilities.current.isEmbedded
    val context = LocalContext.current

    NavHost(
        navController = navController,
        startDestination = "home"
    ) {
        // ADR 0029 §4: optional `search` arg prefilled by mycorrhizal://search?q=…; every
        // plain navigate("contacts") still works because the arg is optional.
        composable(
            route = "contacts?search={search}",
            arguments = listOf(
                navArgument("search") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) {
            if (isTwoPane) {
                ContactListPlaceholder()
            } else {
                ContactListScreen(
                    onContactClick = { id -> navController.navigate("contacts/$id") },
                    onCreateContact = { navController.navigate("contacts/new") },
                    onOpenEntity = { id -> navController.navigate("entities/$id") },
                    onMenuClick = menu,
                    onImportContacts = { navController.navigate("import") },
                    onReviewDuplicates = { navController.navigate("duplicates") },
                    onMergeSelected = { primary, others ->
                        navController.navigate(bulkMergeRoute(primary, others))
                    }
                )
            }
        }
        composable("import") {
            ImportContactsScreen(
                onMenuClick = menu,
                onImported = {},
                onImportVcf = { navController.navigate("import/vcf") },
                onImportCsv = { navController.navigate("import/csv") },
                onImportMeerkat = { navController.navigate("import/meerkat") },
                onImportMonica = { navController.navigate("import/monica") },
                onImportHistory = { navController.navigate("import/history") }
            )
        }
        // M9 item 4: VCF-file import — a sibling path to this screen's device-contacts one.
        composable("import/vcf") {
            VcfImportScreen(
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack() }
            )
        }
        // Issue #2013: connect to a running Meerkat over its API.
        composable("import/meerkat") {
            MeerkatImportScreen(
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack() }
            )
        }
        // Issue #2525: connect to a Monica account over its API.
        composable("import/monica") {
            MonicaImportScreen(
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack() }
            )
        }
        // Issue #834: CSV-file import — web parity, a second sibling path.
        composable("import/csv") {
            CsvImportScreen(
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack() }
            )
        }
        // Issue #834 (web parity, issue #651): the persisted import-run history.
        composable("import/history") {
            ImportHistoryScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "merge/{keepId}?mergeId={mergeId}&mergeName={mergeName}&queue={queue}",
            arguments = listOf(
                navArgument("keepId") { type = NavType.LongType },
                navArgument("mergeId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument("mergeName") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                // #2212: further contacts a bulk merge folds into the keeper after mergeId.
                navArgument("queue") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            val keepId = entry.arguments?.getLong("keepId") ?: 0L
            val mergeId = entry.arguments?.getString("mergeId")?.toLongOrNull() ?: 0L
            val mergeName = entry.arguments?.getString("mergeName")?.let { Uri.decode(it) }
            val queue = entry.arguments?.getString("queue").orEmpty()
                .split(',').mapNotNull { it.toLongOrNull() }
            MergeContactsScreen(
                onBack = { navController.popBackStack() },
                keepId = keepId,
                onOpenContact = { id ->
                    navController.navigate("contacts/$id") {
                        popUpTo(entry.destination.id) { inclusive = true }
                    }
                },
                mergeId = mergeId,
                otherName = mergeName,
                queue = queue
            )
        }
        // T93 (issue #710): the duplicate-review surface, reachable from the
        // contacts list (web's "Review duplicates"). A Merge on a pair opens
        // the existing merge flow with both contacts preselected.
        composable("duplicates") {
            DuplicatePairsScreen(
                onBack = { navController.popBackStack() },
                onMerge = { keepId, mergeId, mergeName ->
                    navController.navigate(
                        "merge/$keepId?mergeId=$mergeId&mergeName=${Uri.encode(mergeName)}"
                    )
                }
            )
        }
        composable(
            route = "contacts/{contactId}",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            ContactDetailScreen(
                onEditUnsent = { navController.navigate(unsentEditRoute(it)) },
                onBack = { navController.popBackStack() },
                onEdit = { id -> navController.navigate("contacts/$id/edit") },
                onDeleted = { navController.popBackStack() },
                onStayInTouch = { contact ->
                    val name = contact.card?.displayName.orEmpty()
                    val message = navController.context.getString(
                        R.string.contact_stay_in_touch_message,
                        name
                    )
                    navController.navigate(
                        "contacts/$contactId/reminders/new" +
                            "?message=${Uri.encode(message)}&recurrence=quarterly"
                    )
                },
                onViewActivities = { id -> navController.navigate("contacts/$id/activities") },
                // Issue #3831: header add-activity button opens a new activity for this contact.
                onAddActivity = { id -> navController.navigate("contacts/$id/activities/new") },
                onViewNotes = { id -> navController.navigate("contacts/$id/notes") },
                onViewReminders = { id -> navController.navigate("contacts/$id/reminders") },
                onViewAttachments = { id -> navController.navigate("contacts/$id/attachments") },
                onViewPhotos = { id -> navController.navigate("contacts/$id/photos") },
                onViewRelationships = { id ->
                    navController.navigate(
                        "contacts/$id/relationships"
                    )
                },
                onViewCadence = { id -> navController.navigate("contacts/$id/cadence") },
                onOpenInContacts = { lookupKey ->
                    openInContacts(navController.context, lookupKey)
                },
                onMerge = { id -> navController.navigate("merge/$id") },
                onViewLifeEvents = { id -> navController.navigate("contacts/$id/life-events") },
                onViewGifts = { id -> navController.navigate("contacts/$id/gifts") },
                onViewTimeline = { id -> navController.navigate("contacts/$id/timeline") },
                onViewPreferences = { id -> navController.navigate("contacts/$id/preferences") },
                onViewOccasions = { id -> navController.navigate("contacts/$id/occasions") },
                onViewSkills = { id -> navController.navigate("contacts/$id/skills") },
                onViewWork = { id -> navController.navigate("contacts/$id/work") },
                onViewEntities = { id -> navController.navigate("contacts/$id/entities") },
                onOpenHousehold = { id -> navController.navigate("households/$id") },
                onOpenContact = { id -> navController.navigate("contacts/$id") },
                onViewAnniversaries = { id ->
                    navController.navigate(
                        "contacts/$id/anniversaries"
                    )
                },
                onViewAgenda = { id -> navController.navigate("contacts/$id/agenda") },
                onViewPrep = { id -> navController.navigate("contacts/$id/prep") },
                onExploreConnections = { id -> navController.navigate("contacts/$id/network") },
                onShareContact = { uid ->
                    if (uid.isNotBlank()) {
                        navController.navigate("contacts/$contactId/share?uid=${Uri.encode(uid)}")
                    }
                },
                onEditActivity = { id ->
                    navController.navigate(
                        "contacts/$contactId/activities/$id/edit"
                    )
                },
                onEditNote = { id -> navController.navigate("contacts/$contactId/notes/$id/edit") },
                onEditReminder = { id ->
                    navController.navigate(
                        "contacts/$contactId/reminders/$id/edit"
                    )
                }
            )
        }
        composable(
            route = "contacts/new"
        ) {
            ContactFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "contacts/{contactId}/edit",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            ContactFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "contacts/{contactId}/activities",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            ActivitiesScreen(
                onEditUnsent = { navController.navigate(unsentEditRoute(it)) },
                onBack = { navController.popBackStack() },
                onCreateActivity = {
                    navController.navigate("contacts/$contactId/activities/new")
                },
                onEditActivity = { activityId ->
                    navController.navigate("contacts/$contactId/activities/$activityId/edit")
                },
                onContactClick = { id -> navController.navigate("contacts/$id") }
            )
        }
        composable(
            route = "contacts/{contactId}/activities/new" +
                "?location={location}&date={date}&externalRef={externalRef}" +
                "&queuedId={queuedId}&recoveryId={recoveryId}",
            arguments = listOf(
                navArgument("contactId") { type = NavType.IntType },
                // Issue #160: optional create-mode prefill from a GeoPulse stay (read by ActivityFormViewModel).
                navArgument(
                    "location"
                ) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument(
                    "date"
                ) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument(
                    "externalRef"
                ) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                queuedIdArgument(),
                recoveryIdArgument()
            )
        ) {
            ActivityFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "contacts/{contactId}/activities/{activityId}/edit",
            arguments = listOf(
                navArgument("contactId") { type = NavType.IntType },
                navArgument("activityId") { type = NavType.IntType }
            )
        ) {
            ActivityFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() },
                onShare = { uuid ->
                    navController.navigate(standingShareRoute(ShareGrantEntityTypes.ACTIVITY, uuid))
                }
            )
        }
        // Issue #1401: the full, paged contact timeline behind the contact page's "View all".
        composable(
            route = "contacts/{contactId}/timeline",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            TimelineExplorerScreen(
                onEditUnsent = { navController.navigate(unsentEditRoute(it)) },
                onBack = { navController.popBackStack() },
                onEditActivity = { id ->
                    navController.navigate(
                        "contacts/$contactId/activities/$id/edit"
                    )
                },
                onEditNote = { id -> navController.navigate("contacts/$contactId/notes/$id/edit") }
            )
        }
        composable(
            route = "contacts/{contactId}/notes",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            NotesScreen(
                onEditUnsent = { navController.navigate(unsentEditRoute(it)) },
                onBack = { navController.popBackStack() },
                onCreateNote = { navController.navigate("contacts/$contactId/notes/new") },
                onEditNote = { noteId ->
                    navController.navigate(
                        "contacts/$contactId/notes/$noteId/edit"
                    )
                }
            )
        }
        // ADR 0029 §6 (issue #1271): "Share to…" — pick the contact the shared text becomes a
        // note draft for. Single-select; the text stays in ShareDraftHolder, only its key is
        // routed. Backing out discards the draft; picking hands it to the note form.
        composable(
            route = "share/pick-contact?key={key}",
            arguments = listOf(
                navArgument("key") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            val key = entry.arguments?.getString("key")
            val shareIntake = hiltViewModel<ShareIntakeViewModel>()
            val discardAndBack = {
                key?.let(shareIntake::discard)
                navController.popBackStack()
                Unit
            }
            BackHandler(onBack = discardAndBack)
            // Issue #4040: the picker comes back after a lock, but the lock discarded its
            // text (ADR 0029 §6), so it has nothing left to share.
            LaunchedEffect(Unit) {
                if (key != null && !shareIntake.holds(key)) {
                    navController.popBackStack(entry.destination.id, inclusive = true)
                }
            }
            ContactListScreen(
                onContactClick = { id ->
                    if (key == null) {
                        navController.popBackStack()
                    } else {
                        // Replace the picker with the form so back from the form lands where
                        // the user was before sharing, not on a stale picker.
                        navController.navigate(sharedNoteRoute(id, key)) {
                            popUpTo(entry.destination.id) { inclusive = true }
                        }
                    }
                },
                pickerTitle = stringResource(R.string.share_pick_contact_title),
                onPickerBack = discardAndBack
            )
        }
        composable(
            route = "contacts/{contactId}/notes/new" +
                "?prefill={prefill}&queuedId={queuedId}&recoveryId={recoveryId}",
            arguments = listOf(
                navArgument("contactId") { type = NavType.IntType },
                // ADR 0029 §6: opaque ShareDraftHolder key, never the shared text itself.
                navArgument("prefill") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                queuedIdArgument(),
                recoveryIdArgument()
            )
        ) {
            NoteFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "contacts/{contactId}/notes/{noteId}/edit",
            arguments = listOf(
                navArgument("contactId") { type = NavType.IntType },
                navArgument("noteId") { type = NavType.IntType }
            )
        ) {
            NoteFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() },
                onShare = { uuid ->
                    navController.navigate(standingShareRoute(ShareGrantEntityTypes.NOTE, uuid))
                }
            )
        }
        composable(
            route = "contacts/{contactId}/reminders",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            RemindersScreen(
                onBack = { navController.popBackStack() },
                onCreateReminder = { navController.navigate("contacts/$contactId/reminders/new") },
                onEditReminder = { reminderId ->
                    navController.navigate("contacts/$contactId/reminders/$reminderId/edit")
                }
            )
        }
        // N7: the contact-attachments sub-screen (issue #710, web parity).
        composable(
            route = "contacts/{contactId}/attachments",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            AttachmentsScreen(
                onBack = { navController.popBackStack() },
                contactId = contactId
            )
        }
        // ADR 0040 slice c: the contact photo gallery.
        composable(
            route = "contacts/{contactId}/photos",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            ContactGalleryScreen(
                onBack = { navController.popBackStack() },
                contactId = contactId
            )
        }
        composable(
            route = "contacts/{contactId}/reminders/new?message={message}&recurrence={recurrence}",
            arguments = listOf(
                navArgument("contactId") { type = NavType.IntType },
                navArgument("message") {
                    type = NavType.StringType
                    defaultValue = ""
                },
                navArgument("recurrence") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) {
            ReminderFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "contacts/{contactId}/reminders/{reminderId}/edit",
            arguments = listOf(
                navArgument("contactId") { type = NavType.IntType },
                navArgument("reminderId") { type = NavType.IntType }
            )
        ) {
            ReminderFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() }
            )
        }
        composable(
            route = "contacts/{contactId}/relationships",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            RelationshipsScreen(
                onBack = { navController.popBackStack() },
                onNavigateToContact = { id -> navController.navigate("contacts/$id") }
            )
        }
        composable(
            route = "contacts/{contactId}/cadence",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            CadenceScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("occasions") {
            OccasionsScreen(
                onMenuClick = menu,
                onOpenAttendees = { eventId ->
                    navController.navigate(
                        "occasions/$eventId/attendees"
                    )
                },
                derivedLists = {
                    OccasionListsActions(
                        onOpenShoppingList = {
                            navController.navigate("occasions/gift-shopping-list")
                        }
                    )
                }
            )
        }
        // ADR 0024 part 5 (issue #2521): upcoming gifts and their status.
        composable("occasions/gift-shopping-list") {
            GiftShoppingListScreen(
                onBack = { navController.popBackStack() },
                onOpenContact = { id -> navController.navigate("contacts/$id") }
            )
        }
        composable(
            route = "occasions/{eventId}/attendees",
            arguments = listOf(navArgument("eventId") { type = NavType.StringType })
        ) {
            OccasionAttendeesScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "contacts/{contactId}/life-events",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            LifeEventsScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "contacts/{contactId}/gifts",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            GiftsScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "contacts/{contactId}/preferences",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            PreferencesScreen(onBack = { navController.popBackStack() })
        }
        // ADR 0024 (issue #2521): a contact's standing card/gift/invite obligations.
        composable(
            route = "contacts/{contactId}/occasions",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            ContactOccasionsScreen(onBack = { navController.popBackStack() })
        }
        // Issue #1728: the three drill-downs moved out of the contact edit form.
        composable(
            route = "contacts/{contactId}/skills",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            ContactSkillsScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "contacts/{contactId}/work",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            ContactWorkScreen(onBack = { navController.popBackStack() })
        }
        // Issue #2302 (ADR 0043): a contact's links to shared organisations, places and pets.
        composable(
            route = "contacts/{contactId}/entities",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            ContactEntityLinksScreen(
                onBack = { navController.popBackStack() },
                onOpenEntity = { id -> navController.navigate("entities/$id") }
            )
        }
        composable(
            route = "contacts/{contactId}/anniversaries",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            ContactAnniversariesScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "contacts/{contactId}/agenda",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            ConversationAgendaScreen(onBack = { navController.popBackStack() })
        }
        // M11: the N2 prep-view briefing, reached from the contact detail's
        // ⋮ action menu (web reaches it from ContactHeader.tsx).
        composable(
            route = "contacts/{contactId}/prep",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) { entry ->
            val contactId = entry.arguments?.getInt("contactId") ?: 0
            PrepViewScreen(
                onBack = { navController.popBackStack() },
                onOpenContact = { id -> navController.navigate("contacts/$id") }
            )
        }
        // M15: the standalone contact-shares inbox/outbox (drawer-reachable,
        // mirroring web's ContactSharesPage.tsx).
        composable("shares") {
            ContactSharesScreen(
                onMenuClick = menu,
                onOpenSharedWithMe = { navController.navigate("shares/with-me") },
                onOpenSharedByMe = { navController.navigate("shares/by-me") }
            )
        }
        // Issue #2293 / ADR 0042 decision 12: the standing-share surfaces. All three sit under the
        // "shares/" prefix, so the Shares drawer entry stays selected on them.
        composable("shares/with-me") {
            SharedWithMeScreen(
                onBack = { navController.popBackStack() },
                onOpenGrant = { grant ->
                    navController.navigate(
                        "shares/grants/${Uri.encode(grant.id)}" +
                            "?sections=${Uri.encode(grant.sections.joinToString(","))}"
                    )
                }
            )
        }
        composable("shares/by-me") {
            SharedByMeScreen(
                onBack = { navController.popBackStack() },
                onOpenContact = { id -> navController.navigate("contacts/$id") }
            )
        }
        composable(
            route = "shares/grants/{grantId}?sections={sections}",
            arguments = listOf(
                navArgument("grantId") { type = NavType.StringType },
                navArgument("sections") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) {
            ShareGrantContentScreen(onBack = { navController.popBackStack() })
        }
        // Issue #2518 / ADR 0042 decision 12: a standing share of a note, an activity or a circle,
        // reached from that entity's edit form or detail screen.
        composable(
            route = STANDING_SHARE_ROUTE,
            arguments = listOf(
                navArgument("entityType") { type = NavType.StringType },
                navArgument("entityId") { type = NavType.StringType }
            )
        ) {
            StandingShareScreen(
                onBack = { navController.popBackStack() },
                // A new grant is pending until accepted; show it where its status lives.
                onShared = {
                    navController.popBackStack()
                    navController.navigate("shares/by-me")
                }
            )
        }
        // M15: the "Share this contact" flow, reached from ContactDetailScreen's
        // ⋮ action menu (mirroring web's ShareContactDialog.tsx from ContactHeader).
        // The contact's VCard UID is passed through navigation so the screen does
        // not re-fetch the contact — matching web's vcardUID-as-prop.
        composable(
            route = "contacts/{contactId}/share?uid={uid}",
            arguments = listOf(
                navArgument("contactId") { type = NavType.IntType },
                navArgument("uid") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) {
            ShareContactScreen(
                onBack = { navController.popBackStack() },
                // A standing share is pending until accepted; show it where its status lives.
                onStandingShared = {
                    navController.popBackStack()
                    navController.navigate("shares/by-me")
                }
            )
        }
        // M9: contact-agnostic drawer entries — the N4 unfiled-notes inbox and the
        // all-contacts activities feed (matching web's NotesPage.tsx/ActivitiesPage.tsx),
        // replacing the PlaceholderScreen stub. onNoteClick/onActivityClick reuse the
        // existing per-contact edit routes with a contactId of 0 (never a real id) — see
        // NotesInboxScreen/ActivitiesInboxScreen's doc comments for why that's safe.
        composable("notes") {
            NotesInboxScreen(
                onEditUnsent = { navController.navigate(unsentEditRoute(it)) },
                onMenuClick = menu,
                onNoteClick = { id -> navController.navigate("contacts/0/notes/$id/edit") },
                // Issue #1757: contact id 0 = no contact, so the form creates an unassigned note.
                onCreateNote = { navController.navigate("contacts/0/notes/new") },
                onContactClick = { id -> navController.navigate("contacts/$id") }
            )
        }
        composable("activities") {
            ActivitiesInboxScreen(
                onEditUnsent = { navController.navigate(unsentEditRoute(it)) },
                onMenuClick = menu,
                onActivityClick = { id ->
                    navController.navigate(
                        "contacts/0/activities/$id/edit"
                    )
                },
                onContactClick = { id -> navController.navigate("contacts/$id") },
                // Issue #3831: create an activity from the all-activities page.
                onCreateActivity = { navController.navigate("contacts/0/activities/new") },
                // Issue #160: GeoPulse is an outbound integration — absent on embedded profiles.
                onLogFromLocation = if (integrationsAvailable) {
                    { navController.navigate("activities/geopulse") }
                } else {
                    null
                }
            )
        }
        // Issue #160 (ADR 0033): pick a date → GeoPulse stays → tap one to open the pre-filled form.
        composable("activities/geopulse") {
            GeoPulseSuggestionsScreen(
                onBack = { navController.popBackStack() },
                onLogStay = { stay, prefillDate ->
                    // contactId 0 = "no route contact": the user picks participants on the form.
                    navController.navigate(
                        "contacts/0/activities/new" +
                            "?location=${Uri.encode(stay.location.ifBlank { stay.city })}" +
                            "&date=${Uri.encode(prefillDate)}" +
                            "&externalRef=${Uri.encode(stay.externalRef)}"
                    )
                },
                onOpenSettings = { navController.navigate("geopulse-settings") }
            )
        }
        composable("home") {
            DashboardScreen(
                onOpenContact = { id -> navController.navigate("contacts/$id") },
                onMenuClick = menu,
                onBackUp = { navController.navigateToRoot("data") },
                // Issue #1761: quick capture's note/reminder entries open the
                // existing unassigned forms (contact id 0), matching the
                // Activities/Notes/Reminders inbox screens.
                onCreateNote = { navController.navigate("contacts/0/notes/new") },
                onCreateReminder = { navController.navigate("contacts/0/reminders/new") },
                // Issue #3831: quick actions include a full activity form and a
                // per-contact add-activity action from the dashboard cards.
                onCreateActivity = { navController.navigate("contacts/0/activities/new") },
                onAddActivity = { id -> navController.navigate("contacts/$id/activities/new") }
            )
        }

        // Issue #1759: the Settings root is an index of grouped rows; each group is a sub-screen
        // (below). The screens that already existed (webhooks, two-factor, ...) keep their routes
        // and are opened from the group that owns them, with a plain push so back returns there.
        composable(SettingsRoutes.ROOT) {
            SettingsScreen(
                onMenuClick = menu,
                onLoggedOut = { navController.popBackStack() },
                onNavigate = { route -> navController.navigate(route) }
            )
        }
        composable(SettingsRoutes.ACCOUNT) {
            AccountSettingsScreen(
                onBack = { navController.popBackStack() },
                // Issue #3897: open the contact marked as "me" from the Your contact row.
                onOpenContact = { id -> navController.navigate("contacts/$id") },
                // ADR 0028 Decision 1: server-profile management.
                onServers = { navController.navigate("servers") },
                onChangePassword = { navController.navigate(SettingsRoutes.CHANGE_PASSWORD) },
                // Issue #814 Phase 2: TOTP two-factor enrollment/management.
                onTwoFactor = { navController.navigate("two-factor") },
                // Issue #1293: passkey enrollment/management (entry shown only when the gate is open).
                onPasskeys = { navController.navigate("passkeys") },
                // Issue #413's Android follow-up (#573): API token management.
                onApiTokens = { navController.navigate("api-tokens") },
                // Issue #3896: the account's active server-side sessions.
                onSessions = { navController.navigate(SettingsRoutes.SESSIONS) },
                // Issue #3898: self-service account deletion (remote servers only).
                onDeleteAccount = { navController.navigate(SettingsRoutes.DELETE_ACCOUNT) }
            )
        }
        // Issue #3898: delete the signed-in account; success clears the session like Log out.
        composable(SettingsRoutes.DELETE_ACCOUNT) {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                DeleteAccountScreen(
                    onBack = { navController.popBackStack() },
                    onLoggedOut = { navController.popBackStack() }
                )
            }
        }
        // Issue #3896: active sessions; signing out this device follows the Log out path.
        composable(SettingsRoutes.SESSIONS) {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                SessionsScreen(
                    onBack = { navController.popBackStack() },
                    onLoggedOut = { navController.popBackStack() }
                )
            }
        }
        composable(SettingsRoutes.CHANGE_PASSWORD) {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                ChangePasswordScreen(
                    onBack = { navController.popBackStack() },
                    onLoggedOut = { navController.popBackStack() }
                )
            }
        }
        composable(SettingsRoutes.APPEARANCE) {
            AppearanceSettingsScreen(
                onBack = { navController.popBackStack() },
                onLocaleChanged = onLocaleChanged
            )
        }
        composable(SettingsRoutes.PRIVACY) {
            PrivacySettingsScreen(
                onBack = { navController.popBackStack() },
                onDeviceGrants = { navController.navigate(SettingsRoutes.DEVICE_GRANTS) },
                // Issue #3354: read-only MCP assistant activity.
                onAssistantActivity = { navController.navigate("assistant-activity") }
            )
        }
        // Issue #3301: enrolled biometric devices (device grants).
        composable(SettingsRoutes.DEVICE_GRANTS) {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                DeviceGrantsScreen(onBack = { navController.popBackStack() })
            }
        }
        composable(SettingsRoutes.CONTACTS_FIELDS) {
            ContactsFieldsSettingsScreen(
                onBack = { navController.popBackStack() },
                // Issue #830: the custom field-definition management screen.
                onCustomFields = { navController.navigate("custom-field-definitions") },
                // Issue #832: the enabled-contact-fields toggle screen.
                onContactFieldSettings = { navController.navigate("contact-field-settings") },
                // Issue #3876: the server's synced link types.
                onLinkTypes = { navController.navigate("link-types") },
                onCustomLinks = { navController.navigate("custom-links") },
                // M26: the one-time legacy circle/tag cleanup tool.
                onCircleTagTriage = { navController.navigate("circle-tag-triage") }
            )
        }
        composable(SettingsRoutes.TRACKING) {
            TrackingSettingsScreen(
                onBack = { navController.popBackStack() },
                onNotificationChannels = { navController.navigate("notification-channels") },
                onBirthdayFilter = { navController.navigate(SettingsRoutes.BIRTHDAY_FILTER) }
            )
        }
        composable(SettingsRoutes.BIRTHDAY_FILTER) {
            BirthdayFilterScreen(onBack = { navController.popBackStack() })
        }
        composable(SettingsRoutes.INTEGRATIONS) {
            IntegrationsSettingsScreen(
                onBack = { navController.popBackStack() },
                // Issue #390's Android follow-up (#628): calendar/contact sync management.
                onCalendarSync = { navController.navigate("calendar-sync") },
                onWebhooks = { navController.navigate("webhooks") },
                onImmichSettings = { navController.navigate("immich-settings") },
                // Issue #833: the Paperless/Seafile/Nextcloud connection-config settings screens.
                onPaperlessSettings = { navController.navigate("paperless-settings") },
                onSeafileSettings = { navController.navigate("seafile-settings") },
                onNextcloudSettings = { navController.navigate("nextcloud-settings") },
                // Issue #160: GeoPulse location-history connection settings.
                onGeoPulseSettings = { navController.navigate("geopulse-settings") },
                // Issue #3900 (ADR 0041): the CardDAV address book's circle scope.
                onCardDavSyncScope = { navController.navigate(SettingsRoutes.CARDDAV_SCOPE) },
                // Issue #3902 (ADR 0030): private Atom feed management.
                onFeeds = { navController.navigate(SettingsRoutes.FEEDS) }
            )
        }
        composable(SettingsRoutes.CARDDAV_SCOPE) {
            CardDavSyncScopeScreen(onBack = { navController.popBackStack() })
        }
        composable(SettingsRoutes.FEEDS) {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                FeedsScreen(onBack = { navController.popBackStack() })
            }
        }
        composable(SettingsRoutes.ADMINISTRATION) {
            AdministrationSettingsScreen(
                onBack = { navController.popBackStack() },
                // Issue #348: admin user management.
                onManageUsers = { navController.navigate("admin/users") },
                // Issue #424: the operational-event timeline.
                onSystemEvents = { navController.navigate("admin/system-events") },
                // Issue #3903: the instance-wide operational snapshot.
                onSystemStatus = { navController.navigate(SettingsRoutes.SYSTEM_STATUS) }
            )
        }
        composable(SettingsRoutes.ABOUT) {
            AboutSettingsScreen(
                onBack = { navController.popBackStack() },
                // Issue #1880: the attribution surface required by the licenses
                // of the dependencies the APK/AAB distributes.
                onLicenses = { navController.navigate(SettingsRoutes.ABOUT_LICENSES) },
                onGlossary = { navController.navigate(SettingsRoutes.ABOUT_GLOSSARY) },
                // Issue #3237: report a barrier or give feedback in the app.
                onSendFeedback = {
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        "https://github.com/DrewBrunning/mycorrhizal-crm/issues/new".toUri()
                    )
                    runCatching { context.startActivity(intent) }
                },
                // Issue #4448: admins reach System status from here too.
                onSystemStatus = { navController.navigate(SettingsRoutes.SYSTEM_STATUS) }
            )
        }
        composable(SettingsRoutes.ABOUT_LICENSES) {
            ThirdPartyLicensesScreen(onBack = { navController.popBackStack() })
        }
        composable(SettingsRoutes.ABOUT_GLOSSARY) {
            GlossaryScreen(onBack = { navController.popBackStack() })
        }
        // ADR 0028 Decision 1: the server-profile list/add/rename/switch/remove
        // screen. The "Use on this device only" entry is behind the
        // BuildConfig.LOCAL_MODE_ENABLED flag.
        composable("servers") {
            // A hiltViewModel here shares the app singletons with the root's
            // MainViewModel, so useLocalOnly starts the same embedded host.
            val mainViewModel: MainViewModel = hiltViewModel()
            ServersScreen(
                onBack = { navController.popBackStack() },
                localModeEnabled = localModeAvailable(),
                onUseLocalOnly = mainViewModel::useLocalOnly,
                // Issue #1265: one-time move of the on-device data to a server.
                onAttachToServer = { navController.navigate("servers/attach") }
            )
            val localOnly by mainViewModel.localOnlyPrompt.collectAsStateWithLifecycle()
            localOnly?.let { LocalOnlyDataLossDialog(it, mainViewModel::onLocalOnlyDataLoss) }
        }
        // ADR 0028 Decision 3 / issue #1265: the "Move this data to a server" wizard.
        composable("servers/attach") {
            AttachToRemoteScreen(onBack = { navController.popBackStack() })
        }
        // Issue #348: admin user management, reached from Settings (gated on
        // SessionState.isAdmin there). The route lives outside the drawer set.
        composable("admin/users") {
            UsersScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #424: the operational-event timeline (web's /system-events),
        // reached from Settings (gated on SessionState.isAdmin there). Admin-only,
        // instance-wide — the route lives outside the drawer set.
        composable("admin/system-events") {
            SystemEventsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #3903: the instance-wide operational snapshot (web's /system-status),
        // reached from Settings > Administration (admin-only). Admin-only and instance-wide,
        // so the route lives outside the drawer set.
        composable(SettingsRoutes.SYSTEM_STATUS) {
            SystemStatusScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // T104 + address suggestions: the "propose data" review screen.
        composable("data") {
            DataScreen(
                onUnsentItems = { navController.navigate(UNSENT_ROUTE) },
                onMenuClick = menu,
                onCustomExport = { navController.navigate("data/custom-export") },
                onRestoreBundle = { navController.navigate("data/restore-bundle") }
            )
        }
        unsentDestination(navController)
        // Issue #1264: restore an account bundle into a fresh Local profile.
        composable("data/restore-bundle") {
            BundleRestoreScreen(
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack() }
            )
        }
        // Issue #835 (T9 selective-export Android parity, web's
        // ExportFieldPickerDialog): pick sections + include-sensitive for one export.
        composable("data/custom-export") {
            CustomExportScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // M16: the read-only audit log (web's /audit), reachable from the
        // drawer. Contact rows link to the contact detail when the UID
        // resolves.
        composable("audit") {
            AuditScreen(
                onMenuClick = menu,
                onOpenContact = { id -> navController.navigate("contacts/$id") }
            )
        }
        // Issue #2002: the contact Trash (web's /trash), reachable from the drawer.
        composable("trash") {
            TrashScreen(onMenuClick = menu)
        }
        composable("custom-links") {
            CustomLinkActionsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #3876: Settings > Contacts & fields > Link types.
        composable("link-types") {
            LinkTypesScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("webhooks") {
            WebhooksScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #413's Android follow-up (#573): API token management.
        composable("api-tokens") {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                ApiTokensScreen(
                    onBack = { navController.popBackStack() }
                )
            }
        }
        // Issue #3354: read-only MCP assistant activity.
        composable("assistant-activity") {
            AssistantActivityScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #390's Android follow-up (#628): calendar/contact sync management.
        composable("calendar-sync") {
            CalendarSyncScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #814 Phase 2: TOTP two-factor enrollment/management.
        composable("two-factor") {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                TwoFactorScreen(
                    onBack = { navController.popBackStack() }
                )
            }
        }
        // Issue #1293 / ADR 0034: passkey enrollment/management.
        composable("passkeys") {
            CredentialDestination(onBack = { navController.popBackStack() }) {
                PasskeysScreen(
                    onBack = { navController.popBackStack() }
                )
            }
        }
        composable("notification-channels") {
            NotificationChannelsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #236: the Immich connection-config settings screen.
        composable("immich-settings") {
            ImmichSettingsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #833: the Paperless/Seafile/Nextcloud connection-config settings screens.
        composable("paperless-settings") {
            PaperlessSettingsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("seafile-settings") {
            SeafileSettingsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("nextcloud-settings") {
            NextcloudSettingsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #160: GeoPulse location-history connection settings.
        composable("geopulse-settings") {
            GeoPulseSettingsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #832: per-field show/edit toggles for the contact detail/form screens.
        composable("contact-field-settings") {
            ContactFieldSettingsScreen(
                onBack = { navController.popBackStack() }
            )
        }
        // Issue #830: the custom field-definition management screens.
        composable("custom-field-definitions") {
            FieldDefinitionsScreen(
                onBack = { navController.popBackStack() },
                onCreate = { navController.navigate("custom-field-definitions/new") },
                onEdit = { id -> navController.navigate("custom-field-definitions/$id/edit") }
            )
        }
        composable("custom-field-definitions/new") {
            FieldDefinitionFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() },
                onDeleted = { navController.popBackStack() }
            )
        }
        composable(
            route = "custom-field-definitions/{fieldDefinitionId}/edit",
            arguments = listOf(navArgument("fieldDefinitionId") { type = NavType.StringType })
        ) {
            FieldDefinitionFormScreen(
                onSaved = { navController.popBackStack() },
                onBack = { navController.popBackStack() },
                onDeleted = { navController.popBackStack() }
            )
        }
        // M26: one-time legacy circle/tag cleanup (reached from Settings).
        composable("circle-tag-triage") {
            TriageScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("circles") {
            CirclesScreen(
                onMenuClick = menu,
                onOpenCircle = { id -> navController.navigate("circles/$id") }
            )
        }
        composable(
            route = "circles/{circleId}",
            arguments = listOf(navArgument("circleId") { type = NavType.StringType })
        ) {
            CircleDetailScreen(
                onBack = { navController.popBackStack() },
                onNavigateToContact = { id -> navController.navigate("contacts/$id") },
                onShareCircle = { id ->
                    navController.navigate(standingShareRoute(ShareGrantEntityTypes.CIRCLE, id))
                }
            )
        }
        composable("tags") {
            TagsScreen(
                onMenuClick = menu,
                onOpenTag = { id -> navController.navigate("tags/$id") }
            )
        }
        composable(
            route = "tags/{tagId}",
            arguments = listOf(navArgument("tagId") { type = NavType.StringType })
        ) {
            TagDetailScreen(
                onBack = { navController.popBackStack() },
                onNavigateToContact = { id -> navController.navigate("contacts/$id") }
            )
        }
        // M14: the ego-centric network list (drawer entry — "start from"
        // defaults to the self contact, else a picker; the contact-detail
        // entry below passes the viewed contact as the starting point).
        composable("network") {
            NetworkScreen(
                showMenu = true,
                onMenuClick = menu,
                onOpenContact = { id -> navController.navigate("contacts/$id") },
                onOpenEntity = { id -> navController.navigate("entities/$id") }
            )
        }
        composable(
            route = "contacts/{contactId}/network",
            arguments = listOf(navArgument("contactId") { type = NavType.IntType })
        ) {
            NetworkScreen(
                showMenu = false,
                onBack = { navController.popBackStack() },
                onOpenContact = { id -> navController.navigate("contacts/$id") },
                onOpenEntity = { id -> navController.navigate("entities/$id") }
            )
        }
        // ADR 0031 / issue #1287: the contact map (drawer entry).
        composable("map") {
            MapScreen(
                onMenuClick = menu,
                onOpenContact = { id -> navController.navigate("contacts/$id") }
            )
        }
        // Issue #2302 (ADR 0043): the shared organisations, places and pets, reached from Settings.
        composable("entities") {
            EntitiesScreen(
                onBack = { navController.popBackStack() },
                onOpenEntity = { id -> navController.navigate("entities/$id") },
                onCreateFromContacts = { navController.navigate("entities/from-contacts") }
            )
        }
        // Issue #2513: the optional create-entities-from-contacts helper (a literal route beats
        // the `entities/{entityId}` pattern, and no entity id can be "from-contacts").
        composable("entities/from-contacts") {
            EntitiesFromContactsScreen(onBack = { navController.popBackStack() })
        }
        composable(
            route = "entities/{entityId}",
            arguments = listOf(navArgument("entityId") { type = NavType.StringType })
        ) {
            EntityDetailScreen(
                onBack = { navController.popBackStack() },
                onOpenContact = { id -> navController.navigate("contacts/$id") },
                onOpenEntity = { id -> navController.navigate("entities/$id") }
            )
        }
        composable("households") {
            HouseholdsScreen(
                onMenuClick = menu,
                onOpenHousehold = { id -> navController.navigate("households/$id") }
            )
        }
        composable(
            route = "households/{householdId}",
            arguments = listOf(navArgument("householdId") { type = NavType.StringType })
        ) {
            HouseholdDetailScreen(
                onBack = { navController.popBackStack() },
                onNavigateToContact = { id -> navController.navigate("contacts/$id") }
            )
        }
    }
}

/** Launches the native Contacts QuickContact card for an imported contact (§7.5.4). */
private fun openInContacts(context: android.content.Context, lookupKey: String) {
    val lookupUri = com.mycorrhizal.crm.feature.imports.DeviceContactLink.quickContactLookupUri(
        lookupKey
    )
        ?: return
    val intent = android.content.Intent(
        android.provider.ContactsContract.QuickContact.ACTION_QUICK_CONTACT
    ).apply {
        data = lookupUri
    }
    try {
        context.startActivity(intent)
    } catch (_: Exception) {
        // No handler / missing contact — nothing to do.
    }
}
