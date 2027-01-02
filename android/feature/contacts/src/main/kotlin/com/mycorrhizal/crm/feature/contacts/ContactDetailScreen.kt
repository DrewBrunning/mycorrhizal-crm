package com.mycorrhizal.crm.feature.contacts

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.CallMerge
import androidx.compose.material.icons.automirrored.outlined.EventNote
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Celebration
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.mycorrhizal.crm.domain.compat.ServerFeature
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.feature.contacts.entities.ProjectedFromChip
import com.mycorrhizal.crm.feature.timeline.TimelineSection
import com.mycorrhizal.crm.feature.timeline.UnsentSheet
import com.mycorrhizal.crm.feature.timeline.toTimelineItems
import com.mycorrhizal.crm.model.link.OnlineServiceLinks
import com.mycorrhizal.crm.model.network.Address
import com.mycorrhizal.crm.model.network.CadencePolicyInput
import com.mycorrhizal.crm.model.network.Circle
import com.mycorrhizal.crm.model.network.ContactFieldKey
import com.mycorrhizal.crm.model.network.ContactMarkdownDocument
import com.mycorrhizal.crm.model.network.ContactRecordResponse
import com.mycorrhizal.crm.model.network.ContactScoreFacet
import com.mycorrhizal.crm.model.network.ContactScoreResponse
import com.mycorrhizal.crm.model.network.DEFAULT_ENABLED_CONTACT_FIELDS
import com.mycorrhizal.crm.model.network.Email
import com.mycorrhizal.crm.model.network.ExternalActivity
import com.mycorrhizal.crm.model.network.ExternalIdentity
import com.mycorrhizal.crm.model.network.ExternalSystems
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.ImmichPersonSummary
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.OnlineService
import com.mycorrhizal.crm.model.network.Phone
import com.mycorrhizal.crm.model.network.ReminderCompletion
import com.mycorrhizal.crm.model.network.Tag
import com.mycorrhizal.crm.model.network.TargetClosenessTier
import com.mycorrhizal.crm.model.network.editorToWireValue
import com.mycorrhizal.crm.model.network.entityLinkIdFromElementId
import com.mycorrhizal.crm.model.network.fieldValueDisplay
import com.mycorrhizal.crm.model.network.isEditorValueEmpty
import com.mycorrhizal.crm.model.network.isMulti
import com.mycorrhizal.crm.model.network.isProjectedElementId
import com.mycorrhizal.crm.model.network.wireToEditorValue
import com.mycorrhizal.crm.model.util.DateFieldMode
import com.mycorrhizal.crm.model.util.DateFormat
import com.mycorrhizal.crm.model.util.DateFormat.display
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalDrawerOpen
import com.mycorrhizal.crm.ui.LocalServerCapabilities
import com.mycorrhizal.crm.ui.LocalServerUrl
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.address.AddressFormats
import com.mycorrhizal.crm.ui.address.PhoneDisplay
import com.mycorrhizal.crm.ui.address.displayText
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.AmbientExplanation
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.DateField
import com.mycorrhizal.crm.ui.components.EmptyState
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.HealthScoreBadge
import com.mycorrhizal.crm.ui.components.LoadingSkeleton
import com.mycorrhizal.crm.ui.components.SavedDataBanner
import com.mycorrhizal.crm.ui.components.ScreenTitle
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.WriteConflictDialog
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.contactFieldLabel
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.healthBandColor
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.looksLikeEmail
import com.mycorrhizal.crm.ui.components.menuItemFocusRing
import com.mycorrhizal.crm.ui.components.scoreReasonText
import com.mycorrhizal.crm.ui.components.showErrorSnackbar
import com.mycorrhizal.crm.ui.components.targetStatusBand
import com.mycorrhizal.crm.ui.components.targetStatusLabel
import com.mycorrhizal.crm.ui.components.targetTierLabel
import com.mycorrhizal.crm.ui.components.typeOptionLabel
import com.mycorrhizal.crm.ui.icons.MdiLinkIcons
import com.mycorrhizal.crm.ui.isServerFeatureSupported
import com.mycorrhizal.crm.ui.theme.AppTypography
import com.mycorrhizal.crm.ui.theme.LocalBrandBarColors
import com.mycorrhizal.crm.ui.theme.MycorrhizalFonts
import com.mycorrhizal.crm.ui.util.statusBarBackdrop
import com.mycorrhizal.crm.ui.util.systemBarNeedsDarkIcons
import com.yalantis.ucrop.UCrop
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The scroll window over which the contact name cross-fades out of the content
 * and into the collapsing app bar.
 *
 * This spans the two previous behaviors. A 96dp snap threshold felt "too
 * aggressive" (the bar switched while the photo still dominated), and waiting
 * for the whole ~204dp header block (photo + name + nickname + birthday) to
 * leave felt "too delayed". Fading across 120–180dp puts the midpoint at
 * ~150dp — exactly where the name reaches the top edge (24dp top padding +
 * 120dp photo + 8dp spacing = 152dp) — so the transfer reads as seamless and
 * tracks the scroll gesture continuously like an iOS interactive transition.
 */
private val HeaderFadeStartDp = 120.dp
private val HeaderFadeEndDp = 180.dp

// ContactDetailScreen is always hosted by MainActivity; LocalActivity would add a
// nullable branch just to unwrap the same window (activity-compose 1.13 lint).
@SuppressLint("ContextCastToActivity")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactDetailScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onEdit: (Int) -> Unit = {},
    onStayInTouch: (ContactRecordResponse) -> Unit = {},
    onDeleted: () -> Unit = {},
    onViewActivities: (Int) -> Unit = {},
    onViewNotes: (Int) -> Unit = {},
    onViewReminders: (Int) -> Unit = {},
    // N7: the contact-attachments sub-screen (issue #710, web parity).
    onViewAttachments: (Int) -> Unit = {},
    // ADR 0040 slice c: the contact photo gallery (web Photos section parity).
    onViewPhotos: (Int) -> Unit = {},
    onViewRelationships: (Int) -> Unit = {},
    onViewCadence: (Int) -> Unit = {},
    onOpenInContacts: (String) -> Unit = {},
    onMerge: (Int) -> Unit = {},
    onViewLifeEvents: (Int) -> Unit = {},
    onViewGifts: (Int) -> Unit = {},
    onViewPreferences: (Int) -> Unit = {},
    onViewOccasions: (Int) -> Unit = {},
    // Issue #1728: skills/interests, work and anniversaries moved out of the
    // edit form into their own contact-page drill-downs.
    onViewSkills: (Int) -> Unit = {},
    onViewWork: (Int) -> Unit = {},
    // Issue #2302 (ADR 0043): the "Organisations, places & pets" section.
    onViewEntities: (Int) -> Unit = {},
    // Issue #3172: the "Lives at" household cards — open a household / a co-member.
    onOpenHousehold: (String) -> Unit = {},
    onOpenContact: (Int) -> Unit = {},
    onViewAnniversaries: (Int) -> Unit = {},
    onViewAgenda: (Int) -> Unit = {},
    onViewTimeline: (Int) -> Unit = {},
    // M11: the N2 prep-view briefing (replaces the "coming soon" stub).
    onViewPrep: (Int) -> Unit = {},
    // M15: the "Share this contact" flow (replaces the "coming soon" stub).
    // Carries the contact's VCard UID — the Share screen needs only that to
    // POST the share, and ContactDetailViewModel already loaded it.
    onShareContact: (String) -> Unit = {},
    // M14: the ego-centric network list, starting from this contact.
    onExploreConnections: (Int) -> Unit = {},
    onEditActivity: (Int) -> Unit = {},
    onEditNote: (Int) -> Unit = {},
    onEditReminder: (Int) -> Unit = {},
    onAddActivity: (Int) -> Unit = {},
    onEditUnsent: (UnsentItem) -> Unit = {},
    viewModel: ContactDetailViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    // T90 / issue #831: web parity — the header "You" badge and the
    // mark/unmark-as-me menu item both key off whether this contact IS the
    // caller's self-contact pointer.
    val isMe = state.contact?.uid != null && state.contact?.uid == state.selfContactVCardUid
    // #4027: up to v1.9.2 the next profile read marks a new contact after an unmark (#3987). The
    // on-device server ships with the app, so it has the fix.
    val unmarkMeSupported = LocalServerCapabilities.current.isEmbedded ||
        isServerFeatureSupported(ServerFeature.SELF_CONTACT_CLEAR)
    val currentOnDeleted = rememberUpdatedState(onDeleted)
    var showAddToActivities by rememberSaveable { mutableStateOf(false) }

    // Reload when returning from the edit form so the detail shows saved changes.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.load()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showAddToActivities) {
        state.contact?.id?.let { contactId ->
            AddToActivitiesDialog(
                contactId = contactId,
                onDismiss = { showAddToActivities = false },
                onAdded = {
                    showAddToActivities = false
                    viewModel.load()
                }
            )
        }
    }

    // M24: one-shot events — a finished delete (navigate back) and an exported file (share
    // sheet). Consumed exactly once, then cleared via viewModel.onEventShown().
    val event by viewModel.events.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // stringResource (not context.getString), so a Configuration change
    // (locale) invalidates these instead of the launcher callbacks below
    // capturing a stale string -- lint's LocalContextGetResourceValueCall.
    val cropFailedMessage = stringResource(R.string.profile_picture_crop_failed)
    val photoTooLargeMessage = stringResource(R.string.profile_picture_error_too_large)
    // Issue #1997: per-contact field visibility. A reveal belongs to this visit
    // only; the server copy is the source of truth across screens.
    var showFieldVisibilityDialog by remember { mutableStateOf(false) }
    var revealedFields by remember { mutableStateOf(emptySet<ContactFieldKey>()) }
    // Issue #3201: the entities row count needs a v1.7.0 server; report the capability.
    val entitiesSupported = isServerFeatureSupported(ServerFeature.ENTITIES)
    val markdownExportSupported = isServerFeatureSupported(ServerFeature.MARKDOWN_EXPORT)
    LaunchedEffect(entitiesSupported) { viewModel.setEntitiesSupported(entitiesSupported) }
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedUnsent by remember { mutableStateOf<UnsentItem?>(null) }
    UnsentSheet(
        item = selectedUnsent,
        showMessage = { snackbarHostState.showSnackbar(it) },
        onClose = { selectedUnsent = null },
        onEdit = onEditUnsent
    )
    // Issue #3358: Save as Markdown. The document waits here while the system picker is open;
    // the bytes are written exactly as the API returned them. The snackbar is the TalkBack
    // announcement for both outcomes (a cancelled picker is silent).
    val markdownShareFailedMessage = stringResource(R.string.contact_export_markdown_share_failed)
    val markdownSavedMessage = stringResource(R.string.contact_export_markdown_saved)
    val markdownSaveFailedMessage = stringResource(R.string.contact_export_markdown_save_failed)
    var pendingMarkdown by remember { mutableStateOf<ContactMarkdownDocument?>(null) }
    val markdownScope = rememberCoroutineScope()
    val markdownDestination = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(MARKDOWN_MIME_TYPE)
    ) { uri ->
        val document = pendingMarkdown
        pendingMarkdown = null
        if (uri != null && document != null) {
            markdownScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    writeContactMarkdown(context.contentResolver, uri, document.bytes)
                }
                if (saved) {
                    snackbarHostState.showSnackbar(markdownSavedMessage)
                } else {
                    snackbarHostState.showErrorSnackbar(markdownSaveFailedMessage)
                }
            }
        }
    }
    LaunchedEffect(event) {
        when (event) {
            is ContactDetailEvent.ContactDeleted -> {
                viewModel.onEventShown()
                currentOnDeleted.value()
            }

            is ContactDetailEvent.ExportReady -> {
                val ready = event as ContactDetailEvent.ExportReady
                viewModel.onEventShown()
                shareExportedVcf(context, state.contact, ready.version, ready.bytes)
            }

            is ContactDetailEvent.MarkdownReady -> {
                val ready = event as ContactDetailEvent.MarkdownReady
                viewModel.onEventShown()
                when (ready.mode) {
                    MarkdownExportMode.Share ->
                        if (!shareContactMarkdown(context, ready.document)) {
                            snackbarHostState.showErrorSnackbar(markdownShareFailedMessage)
                        }

                    MarkdownExportMode.Save -> {
                        pendingMarkdown = ready.document
                        markdownDestination.launch(ready.document.filename)
                    }
                }
            }

            is ContactDetailEvent.FieldVisibilitySaved -> {
                viewModel.onEventShown()
                showFieldVisibilityDialog = false
            }

            null -> Unit
        }
    }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showMeConfirm by remember { mutableStateOf(false) }
    var showArchiveConfirm by remember { mutableStateOf(false) }
    var showUnarchiveConfirm by remember { mutableStateOf(false) }
    // M20: undoing a completed reminder deletes its timeline entry — web's
    // ContactDetailPage confirms (`window.confirm`), so Android confirms too
    // (M17's delete-is-confirmed-first rule).
    var pendingUndoCompletionId by remember { mutableStateOf<Int?>(null) }
    // Issue #220: external-link deletes and Immich unlinking confirm first
    // (M17), matching web's `window.confirm` in ExternalLinkPanel.
    var pendingExternalLinkDelete by remember { mutableStateOf<ExternalIdentity?>(null) }
    var pendingImmichUnlink by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Issue #219/#220: tapping either avatar opens the profile-photo flow. The
    // avatar is the entry point (web's ContactHeader): the gallery photo picker
    // (ActivityResultContracts.PickVisualMedia — no runtime permission needed)
    // when Immich isn't configured, else a source chooser (gallery / Immich).
    // Both paths run the picked photo through uCrop (web's react-easy-crop
    // equivalent), then upload the cropped image.
    // uCrop activity result: the cropped output is uploaded directly.
    val cropLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            val outputUri = data?.let { UCrop.getOutput(it) }
            if (outputUri != null) {
                scope.launch {
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(outputUri)?.use { it.readBytes() }
                    }
                    if (bytes != null && bytes.isNotEmpty()) {
                        viewModel.uploadPhoto(bytes, "image/jpeg")
                    }
                }
            } else if (data != null && UCrop.getError(data) != null) {
                scope.launch {
                    snackbarHostState.showErrorSnackbar(cropFailedMessage)
                }
            }
        }
    }
    val launchCrop: (Uri) -> Unit = { sourceUri ->
        cropLauncher.launch(ucropIntent(context, sourceUri))
    }
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val resolver = context.contentResolver
            // Probe the provider's declared size BEFORE reading anything — a
            // photo picker can offer a multi-GB video that would OOM the app
            // before a post-read size check ever ran (mirrors VcfImportScreen).
            val size = withContext(Dispatchers.IO) { queryPhotoSize(resolver, uri) }
            if (size != null && size > ContactDetailViewModel.MAX_PHOTO_SIZE_BYTES) {
                snackbarHostState.showSnackbar(photoTooLargeMessage)
                return@launch
            }
            val bytes = withContext(Dispatchers.IO) { readPhotoBytes(resolver, uri) }
            if (bytes.isEmpty()) return@launch
            // Backstop for providers that report no size: never feed a file
            // the server would reject with its own 400 into the crop step.
            if (bytes.size > ContactDetailViewModel.MAX_PHOTO_SIZE_BYTES) {
                snackbarHostState.showSnackbar(photoTooLargeMessage)
                return@launch
            }
            withContext(
                Dispatchers.IO
            ) { writePhotoBytes(context, bytes) }?.let { launchCrop(Uri.fromFile(it)) }
        }
    }
    var photoSourceChooserOpen by remember { mutableStateOf(false) }
    var immichPickerOpen by remember { mutableStateOf(false) }
    // Issue #236: the Paperless/Seafile/Nextcloud create/link pickers — open/close is
    // local UI state, exactly like immichPickerOpen; the data behind each dialog lives
    // in the ViewModel.
    var paperlessPickerOpen by remember { mutableStateOf(false) }
    var seafilePickerOpen by remember { mutableStateOf(false) }
    var nextcloudPickerOpen by remember { mutableStateOf(false) }
    val onUploadProfilePicture = {
        if (state.immichConfigured) {
            photoSourceChooserOpen = true
        } else {
            photoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }
    }

    // M24: action failures (delete/archive/export/membership writes) set `state.error`, which
    // the EmptyState branch already shows when there is no contact to render. For a loaded
    // contact the error had no surface at all — show it as a snackbar there (mirroring
    // ContactFormScreen/ContactListScreen), and leave the EmptyState to handle load failures.
    val errorMessage = state.error?.localizedMessage()
    LaunchedEffect(errorMessage) {
        val message = errorMessage
        if (message != null && state.contact != null) {
            snackbarHostState.showErrorSnackbar(message)
            viewModel.onErrorShown()
        }
    }

    // Drives the collapsing app bar: at the top the bar is transparent so the
    // large photo + name (the first list item) sit on the bone surface; as the
    // user scrolls, the name cross-fades out of the content and into the bar
    // while it turns green (Android Contacts / iOS-style interactive gesture —
    // the transition tracks the scroll position continuously, not a binary
    // show/hide).
    //
    // The fade spans the window between the two previous behaviors: it starts
    // at 120dp (where a 96dp threshold felt "too aggressive" — it switched
    // while the photo was still dominant) and completes at 180dp (where waiting
    // for the whole ~204dp header block felt "too delayed"). Midpoint is 150dp
    // — the point where the name reaches the top edge (24dp padding + 120dp
    // photo + 8dp spacing), so the transfer reads as seamless.
    val listState = rememberLazyListState()
    val collapseStartPx = with(LocalDensity.current) { HeaderFadeStartDp.toPx() }
    val collapseEndPx = with(LocalDensity.current) { HeaderFadeEndDp.toPx() }
    val collapseProgress by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) {
                1f
            } else {
                (
                    (listState.firstVisibleItemScrollOffset - collapseStartPx) /
                        (collapseEndPx - collapseStartPx)
                    ).coerceIn(0f, 1f)
            }
        }
    }
    // Icon color: dark over the bone surface at the top, white once the green
    // bar collapses in — lerped continuously so the tint follows the drag.
    // #3114: the collapsed bar is the brand bar (light-palette primary in both modes).
    val brandBar = LocalBrandBarColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val barIconColor = lerp(onSurface, brandBar.content, collapseProgress)
    // Status-bar icons follow the luminance of what is actually behind the bar (see
    // statusBarBackdrop), never the theme mode.
    val pageSurface = MaterialTheme.colorScheme.background

    // Edge-to-edge: the app draws behind a transparent status bar, so the
    // collapsing TopAppBar (transparent at the top, green once collapsed) is
    // the bar's background now that Window.statusBarColor is a no-op on API
    // 35+. Only the icon appearance needs updating. The window's status bar is the
    // brand container (the light palette's primary, #3114) in both the expanded and
    // collapsed states, so the icon tone follows its luminance, not the mode.
    // While the navigation drawer is open, the app-level scaffold owns the
    // status bar, so this screen stays out of the way and re-applies its own
    // state when the drawer closes.
    val drawerOpen = LocalDrawerOpen.current
    val window = (LocalContext.current as android.app.Activity).window
    LaunchedEffect(drawerOpen, pageSurface, brandBar.container) {
        if (drawerOpen) return@LaunchedEffect
        snapshotFlow { collapseProgress <= 0.5f }
            .collect { expanded ->
                val backdrop = statusBarBackdrop(
                    Build.VERSION.SDK_INT,
                    expanded,
                    pageSurface,
                    brandBar.container
                )
                WindowCompat.getInsetsController(window, window.decorView)
                    .isAppearanceLightStatusBars = systemBarNeedsDarkIcons(backdrop)
            }
    }
    // Restore the app-wide default (green app bar) when leaving this screen,
    // so the always-green sub-screens (life events, gifts, ...) get the right
    // status-bar icons rather than inheriting this screen's last state.
    //
    // Only restores if the drawer isn't open at dispose time: MainScaffold's
    // own effect already owns (and has already applied) the correct bar state
    // for that case, and writing here too would race with, and could stomp,
    // that effect -- this used to hardcode "drawer closed" unconditionally,
    // which was wrong whenever this screen was disposed while the drawer was
    // open. This effect must stay keyed on Unit (it should fire only on
    // unmount, not on every drawer/theme change while still on screen), so it
    // needs rememberUpdatedState to see the *live* values at actual dispose
    // time rather than the stale ones captured at first composition.
    val latestDrawerOpen = rememberUpdatedState(drawerOpen)
    // Leaving restores the always-brand sub-screen bar: the collapsed backdrop.
    val restoreDarkIcons = rememberUpdatedState(
        systemBarNeedsDarkIcons(
            statusBarBackdrop(Build.VERSION.SDK_INT, false, pageSurface, brandBar.container)
        )
    )
    DisposableEffect(Unit) {
        onDispose {
            if (latestDrawerOpen.value) return@onDispose
            WindowCompat.getInsetsController(window, window.decorView)
                .isAppearanceLightStatusBars = restoreDarkIcons.value
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            // Transparent at the top (the large header shows through); green
            // with a small avatar + name once collapsed.
            TopAppBar(
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.focusRing(shape = CircleShape)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = barIconColor
                        )
                    }
                },
                title = {
                    // Always composed so it can cross-fade in with the scroll;
                    // the alpha tracks collapseProgress (0 = hidden over the
                    // bone surface, 1 = fully shown once the bar is green).
                    state.contact?.let { contact ->
                        val card = contact.card
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.graphicsLayer { alpha = collapseProgress }
                        ) {
                            ContactAvatar(
                                photoUri = card?.photoUri ?: contact.photoThumbnail,
                                contentDescription = stringResource(
                                    R.string.contacts_photo_description,
                                    card?.displayName.orEmpty()
                                ),
                                size = 36.dp,
                                seed = contact.id.toString(),
                                name = card?.displayName,
                                onClick = onUploadProfilePicture,
                                onClickLabel = stringResource(R.string.contacts_photo_change)
                            )
                            Text(
                                text = card?.displayName ?: stringResource(
                                    R.string.contact_title_fallback
                                ),
                                style = MaterialTheme.typography.titleLarge,
                                color = barIconColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    state.contact?.let { contact ->
                        IconButton(
                            onClick = { onEdit(contact.id) },
                            modifier = Modifier.focusRing(shape = CircleShape)
                        ) {
                            Icon(
                                Icons.Outlined.Edit,
                                contentDescription = stringResource(R.string.contact_edit),
                                tint = barIconColor
                            )
                        }
                        // M24: the top-level action menu (archive/unarchive, export, stay in
                        // touch, share/prep stubs, delete). Wrapped in a Box so the
                        // DropdownMenu anchors to the ⋮ button rather than the whole bar.
                        var menuExpanded by remember { mutableStateOf(false) }
                        // Issue #1763: the two export variants live in a submenu off the
                        // "Export" item, so the sharing group stays compact.
                        var exportExpanded by remember { mutableStateOf(false) }
                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                modifier = Modifier.focusRing(shape = CircleShape)
                            ) {
                                Icon(
                                    Icons.Outlined.MoreVert,
                                    contentDescription = stringResource(
                                        R.string.contact_actions_menu
                                    ),
                                    tint = barIconColor
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = {
                                    menuExpanded = false
                                    exportExpanded = false
                                }
                            ) {
                                // Issue #1763: grouped navigation, sharing and state actions,
                                // each with a leading icon; Delete is isolated after a divider.
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.contact_prep_view)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.Lightbulb,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onViewPrep(contact.id)
                                    },
                                    modifier = Modifier.menuItemFocusRing()
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.contact_network)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.Hub,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onExploreConnections(contact.id)
                                    },
                                    modifier = Modifier.menuItemFocusRing()
                                )
                                // Issue #1763: merge is an action, not a data section — it was
                                // previously listed among the drill-downs below.
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.contact_merge)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.AutoMirrored.Outlined.CallMerge,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onMerge(contact.id)
                                    },
                                    modifier = Modifier.menuItemFocusRing()
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.contact_share)) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.Share,
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onShareContact(contact.uid.orEmpty())
                                    },
                                    modifier = Modifier.menuItemFocusRing()
                                )
                                Box {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(R.string.contact_export_menu)
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.FileDownload,
                                                contentDescription = null
                                            )
                                        },
                                        trailingIcon = {
                                            Icon(
                                                Icons.AutoMirrored.Outlined.ArrowForward,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = { exportExpanded = true },
                                        modifier = Modifier.menuItemFocusRing()
                                    )
                                    DropdownMenu(
                                        expanded = exportExpanded,
                                        onDismissRequest = { exportExpanded = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(R.string.contact_export_vcf4)
                                                )
                                            },
                                            onClick = {
                                                exportExpanded = false
                                                menuExpanded = false
                                                viewModel.exportVcf()
                                            },
                                            modifier = Modifier.menuItemFocusRing()
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(R.string.contact_export_vcf3)
                                                )
                                            },
                                            onClick = {
                                                exportExpanded = false
                                                menuExpanded = false
                                                viewModel.exportVcf(version = 3)
                                            },
                                            modifier = Modifier.menuItemFocusRing()
                                        )
                                        // Issue #3358: the Markdown export, as a share sheet
                                        // hand-off or a Storage Access Framework save.
                                        // A v1.8.x server has no export.md (MARKDOWN_EXPORT).
                                        if (markdownExportSupported) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            R.string.contact_export_markdown_share
                                                        )
                                                    )
                                                },
                                                onClick = {
                                                    exportExpanded = false
                                                    menuExpanded = false
                                                    viewModel.exportMarkdown(
                                                        MarkdownExportMode.Share
                                                    )
                                                },
                                                modifier = Modifier.menuItemFocusRing()
                                            )
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        stringResource(
                                                            R.string.contact_export_markdown_save
                                                        )
                                                    )
                                                },
                                                onClick = {
                                                    exportExpanded = false
                                                    menuExpanded = false
                                                    viewModel.exportMarkdown(
                                                        MarkdownExportMode.Save
                                                    )
                                                },
                                                modifier = Modifier.menuItemFocusRing()
                                            )
                                        }
                                    }
                                }
                                HorizontalDivider()
                                if (!contact.archived) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(R.string.contact_stay_in_touch)
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.Schedule,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onStayInTouch(contact)
                                        },
                                        modifier = Modifier.menuItemFocusRing()
                                    )
                                }
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(
                                                if (contact.archived) R.string.contact_unarchive else R.string.contact_archive
                                            )
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            if (contact.archived) {
                                                Icons.Outlined.Unarchive
                                            } else {
                                                Icons.Outlined.Archive
                                            },
                                            contentDescription = null
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        if (contact.archived) {
                                            showUnarchiveConfirm = true
                                        } else {
                                            showArchiveConfirm =
                                                true
                                        }
                                    },
                                    modifier = Modifier.menuItemFocusRing()
                                )
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            stringResource(R.string.contact_delete),
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Outlined.Delete,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        showDeleteConfirm = true
                                    },
                                    modifier = Modifier.menuItemFocusRing()
                                )
                                if (!contact.archived && (!isMe || unmarkMeSupported)) {
                                    // T90 / issue #831 + #2206: web parity for Mark as Me /
                                    // Unmark as Me — last in the menu, below Delete behind a
                                    // divider (matching web), and confirmed before it applies.
                                    // Hidden for an archived contact, and unmark below the
                                    // SELF_CONTACT_CLEAR floor (#4027).
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (isMe) R.string.contact_unmark_as_me else R.string.contact_mark_as_me
                                                )
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Outlined.Person,
                                                contentDescription = null
                                            )
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            showMeConfirm = true
                                        },
                                        modifier = Modifier.menuItemFocusRing()
                                    )
                                }
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    // Transparent at the top, brand green once collapsed —
                    // lerped continuously so the color follows the drag rather
                    // than snapping. The nav/title/action icons are tinted
                    // explicitly from the same continuous progress.
                    containerColor = lerp(
                        Color.Transparent,
                        brandBar.container,
                        collapseProgress
                    ),
                    scrolledContainerColor = brandBar.container,
                    navigationIconContentColor = barIconColor,
                    titleContentColor = barIconColor,
                    actionIconContentColor = barIconColor
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            when {
                // Only a first load shows the skeleton. The ON_RESUME reload
                // after returning from a drill-down keeps the current content
                // (and its scroll position) on screen while it refreshes;
                // swapping in the skeleton lost the user's place and flashed the
                // page (and raced the skills drill-down E2E, #1893).
                state.isLoading && state.contact == null -> LoadingSkeleton()

                state.contact == null && (state.errorRes != null || state.error != null) ->
                    EmptyState(
                        state.errorRes?.let {
                            stringResource(
                                it
                            )
                        } ?: state.error?.localizedMessage().orEmpty()
                    )

                state.contact == null -> EmptyState(stringResource(R.string.contact_not_found))

                else -> {
                    val contact = state.contact!!
                    // Issue #2629: a read the repository answered from the offline mirror.
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (contact.servedFromCache) {
                            SavedDataBanner(onRetry = viewModel::load)
                        }
                        ContactDetailContent(
                            modifier = Modifier.weight(1f),
                            contact = contact,
                            listState = listState,
                            headerContentAlpha = 1f - collapseProgress,
                            deviceLookupKey = state.deviceLookupKey,
                            dateFormat = state.dateFormat,
                            accountEnabledFields = state.resolvedEnabledFields,
                            hideEmpty = state.resolvedHideEmpty,
                            revealedFields = revealedFields,
                            onRevealField = { revealedFields = revealedFields + it },
                            onCustomizeFields = { showFieldVisibilityDialog = true },
                            onEdit = onEdit,
                            fieldDefinitions = state.fieldDefinitions,
                            fieldValuesByDefinitionId = state.fieldValuesByDefinitionId,
                            savingFieldDefinitionId = state.savingFieldDefinitionId,
                            onSaveFieldValue = viewModel::saveFieldValue,
                            fieldValuesLoaded = state.fieldValuesLoaded,
                            fieldValuesError = state.fieldValuesError,
                            onRetryFieldValues = viewModel::loadFieldValues,
                            allCircles = state.allCircles,
                            contactCircles = state.contactCircles,
                            allTags = state.allTags,
                            contactTags = state.contactTags,
                            onAddCircle = viewModel::addCircle,
                            onRemoveCircle = viewModel::removeCircle,
                            onAddTag = viewModel::addTag,
                            onRemoveTag = viewModel::removeTag,
                            onOpenInContacts = onOpenInContacts,
                            onViewActivities = onViewActivities,
                            onAddToActivity = { showAddToActivities = true },
                            onAddActivity = { onAddActivity(contact.id) },
                            onViewNotes = onViewNotes,
                            onViewReminders = onViewReminders,
                            onViewAttachments = onViewAttachments,
                            onViewPhotos = onViewPhotos,
                            onViewRelationships = onViewRelationships,
                            onViewCadence = onViewCadence,
                            onViewLifeEvents = onViewLifeEvents,
                            onViewGifts = onViewGifts,
                            onViewPreferences = onViewPreferences,
                            onViewOccasions = onViewOccasions,
                            onViewSkills = onViewSkills,
                            onViewWork = onViewWork,
                            onViewEntities = onViewEntities,
                            households = state.contactHouseholds,
                            onOpenHousehold = onOpenHousehold,
                            onOpenContact = onOpenContact,
                            onViewAnniversaries = onViewAnniversaries,
                            onViewAgenda = onViewAgenda,
                            onViewTimeline = onViewTimeline,
                            onEditActivity = onEditActivity,
                            onEditNote = onEditNote,
                            onEditReminder = onEditReminder,
                            onCompleteReminder = viewModel::completeReminder,
                            completions = state.completions,
                            unsent = state.unsent,
                            onUnsentClick = { selectedUnsent = it },
                            onUndoCompletion = { id -> pendingUndoCompletionId = id },
                            onUploadProfilePicture = onUploadProfilePicture,
                            // Issue #212: the header star toggle (web #173).
                            onToggleFavorite = viewModel::toggleFavorite,
                            // T90 / issue #831: the header "You" badge (web parity).
                            isMe = isMe,
                            // Issue #383 (ADR-0023): the relationship health score badge.
                            score = state.score,
                            // Issue #1798: the target picker/offer flow.
                            onSetTargetCloseness = viewModel::setTargetCloseness,
                            cadencePolicyOffer = state.cadencePolicyOffer,
                            onAcceptCadenceOffer = viewModel::acceptCadenceOffer,
                            onDismissCadenceOffer = viewModel::dismissCadenceOffer,
                            externalIdentities = state.externalIdentities,
                            immichSummary = state.immichSummary,
                            onDeleteExternalIdentity = { pendingExternalLinkDelete = it },
                            onUnlinkImmich = { pendingImmichUnlink = true },
                            // Issue #836: sync-now has no confirmation dialog (web parity).
                            immichSyncing = state.immichSyncing,
                            onSyncImmich = viewModel::syncImmich,
                            externalActivities = state.externalActivities,
                            // Issue #236: the "Add link" entry points, gated per system.
                            paperlessConfigured = state.paperlessConfigured,
                            seafileConfigured = state.seafileConfigured,
                            nextcloudConfigured = state.nextcloudConfigured,
                            lifeEventCount = state.lifeEventCount,
                            giftCount = state.giftRowCount,
                            entityCount = state.entityCount,
                            occasionCount = state.occasionCount,
                            photoCount = state.photoCount,
                            preferenceCount = state.preferenceCount,
                            agendaCount = state.agendaCount,
                            relationshipCount = state.relationshipCount,
                            attachmentCount = state.attachmentCount,
                            cadenceCount = state.cadenceCount,
                            projectedEntityNames = state.projectedEntityNames,
                            linkFieldTypes = state.linkFieldTypes,
                            onAddPaperlessLink = {
                                paperlessPickerOpen = true
                                viewModel.loadPaperlessDocuments()
                            },
                            onAddSeafileLink = {
                                seafilePickerOpen = true
                                viewModel.loadSeafileLibraries()
                            },
                            onAddNextcloudLink = {
                                nextcloudPickerOpen = true
                                viewModel.loadNextcloudDir()
                            }
                        )
                    }
                }
            }
        }
    }

    // M24: confirm-before-destructive-action dialogs. Delete and archive match web's
    // confirmation semantics (soft-delete per /CLAUDE.md); unarchive is confirmed too, since
    // the ticket calls for confirmation on both directions.
    val contact = state.contact
    if (showFieldVisibilityDialog) {
        ContactFieldVisibilityDialog(
            visibility = state.fieldVisibility,
            saving = state.fieldVisibilitySaving,
            error = state.fieldVisibilityError?.localizedMessage(),
            onDismiss = {
                showFieldVisibilityDialog = false
                viewModel.onFieldVisibilityErrorShown()
            },
            onSave = viewModel::saveFieldVisibility,
            onReset = viewModel::resetFieldVisibility,
            loadError = state.fieldVisibilityLoadError?.localizedMessage(),
            onRetry = viewModel::loadFieldVisibility
        )
    }
    if (showDeleteConfirm && contact != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.contact_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.contact_delete_confirm,
                        contact.card?.displayName.orEmpty()
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.isMutating,
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteContact()
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDeleteConfirm = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
    if (showMeConfirm && contact != null) {
        // Issue #2206 (web #2192): the mark text must describe the ambient flag the server sets.
        val marking = !isMe
        AlertDialog(
            onDismissRequest = { showMeConfirm = false },
            title = {
                Text(
                    stringResource(
                        if (marking) R.string.contact_me_mark_title else R.string.contact_me_unmark_title
                    )
                )
            },
            text = {
                Text(
                    stringResource(
                        if (marking) R.string.contact_me_mark_body else R.string.contact_me_unmark_body
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.isMutating,
                    onClick = {
                        showMeConfirm = false
                        viewModel.toggleMe()
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(
                        stringResource(
                            if (marking) R.string.contact_me_mark_confirm else R.string.contact_me_unmark_confirm
                        )
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showMeConfirm = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
    if (state.conflict) {
        WriteConflictDialog(
            onLoadLatest = viewModel::onConflictLoadLatest,
            onKeep = viewModel::onConflictDismissed,
            messageRes = R.string.conflict_message_delete,
            keepLabelRes = R.string.conflict_dismiss
        )
    }
    if (showArchiveConfirm && contact != null) {
        AlertDialog(
            onDismissRequest = { showArchiveConfirm = false },
            title = { Text(stringResource(R.string.contact_archive_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.contact_archive_confirm,
                        contact.card?.displayName.orEmpty()
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.isMutating,
                    onClick = {
                        showArchiveConfirm = false
                        viewModel.setArchived(archived = true)
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.contact_archive))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showArchiveConfirm = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
    if (showUnarchiveConfirm && contact != null) {
        AlertDialog(
            onDismissRequest = { showUnarchiveConfirm = false },
            title = { Text(stringResource(R.string.contact_unarchive_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.contact_unarchive_confirm,
                        contact.card?.displayName.orEmpty()
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.isMutating,
                    onClick = {
                        showUnarchiveConfirm = false
                        viewModel.setArchived(archived = false)
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.contact_unarchive))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showUnarchiveConfirm = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
    pendingUndoCompletionId?.let { completionId ->
        AlertDialog(
            onDismissRequest = { pendingUndoCompletionId = null },
            title = { Text(stringResource(R.string.reminder_completion_undo_title)) },
            text = { Text(stringResource(R.string.reminder_completion_undo_confirm)) },
            confirmButton = {
                TextButton(
                    enabled = !state.isMutating,
                    onClick = {
                        pendingUndoCompletionId = null
                        viewModel.undoCompletion(completionId)
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(
                        stringResource(R.string.reminder_completion_undo),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingUndoCompletionId = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Issue #219/#220: the profile-photo source chooser (gallery / Immich) —
    // shown only when Immich is configured, mirroring web's upload dialog
    // (the Immich entry point appears only when configured).
    if (photoSourceChooserOpen) {
        AlertDialog(
            onDismissRequest = { photoSourceChooserOpen = false },
            title = { Text(stringResource(R.string.profile_picture_source_title)) },
            text = {
                Column {
                    TextButton(
                        modifier = Modifier.fillMaxWidth().buttonFocusRing(),
                        onClick = {
                            photoSourceChooserOpen = false
                            photoPicker.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        }
                    ) {
                        Text(stringResource(R.string.profile_picture_source_gallery))
                    }
                    TextButton(
                        modifier = Modifier.fillMaxWidth().buttonFocusRing(),
                        onClick = {
                            photoSourceChooserOpen = false
                            immichPickerOpen = true
                        }
                    ) {
                        Text(stringResource(R.string.profile_picture_source_immich))
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = { photoSourceChooserOpen = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Issue #220: external-link delete / Immich unlink confirms (M17 —
    // delete-is-confirmed-first, matching web's `window.confirm`).
    pendingExternalLinkDelete?.let { identity ->
        AlertDialog(
            onDismissRequest = { pendingExternalLinkDelete = null },
            title = { Text(stringResource(R.string.external_links_remove_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.external_links_remove_confirm,
                        identity.system.orEmpty(),
                        identity.externalId
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !state.isExternalLinkMutating,
                    onClick = {
                        pendingExternalLinkDelete = null
                        viewModel.deleteExternalIdentity(identity.id)
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(
                        stringResource(R.string.action_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingExternalLinkDelete = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
    if (pendingImmichUnlink) {
        AlertDialog(
            onDismissRequest = { pendingImmichUnlink = false },
            title = { Text(stringResource(R.string.immich_unlink_title)) },
            text = { Text(stringResource(R.string.immich_unlink_confirm)) },
            confirmButton = {
                TextButton(
                    enabled = !state.isExternalLinkMutating,
                    onClick = {
                        pendingImmichUnlink = false
                        viewModel.unlinkImmichPerson()
                    },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(
                        stringResource(R.string.immich_unlink),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingImmichUnlink = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Issue #219/#220: the "choose from Immich" profile-photo picker.
    if (immichPickerOpen) {
        val contactUid = state.contact?.uid.orEmpty()
        ImmichPhotoPickerDialog(
            contactUid = contactUid,
            isLinked =
                state.immichSummary != null ||
                    state.externalIdentities.any { it.system == ExternalSystems.IMMICH },
            people = state.immichPeople,
            peopleLoading = state.immichPeopleLoading,
            assets = state.immichAssets,
            assetsLoading = state.immichAssetsLoading,
            onLoadPeople = viewModel::loadImmichPeople,
            onLinkPerson = viewModel::linkImmichPerson,
            onLoadAssets = viewModel::loadImmichAssets,
            onPick = { assetId ->
                viewModel.pickImmichAsset(assetId) { bytes ->
                    scope.launch {
                        withContext(
                            Dispatchers.IO
                        ) { writePhotoBytes(context, bytes) }?.let { launchCrop(Uri.fromFile(it)) }
                    }
                }
            },
            onDismiss = { immichPickerOpen = false }
        )
    }

    // Issue #236: the Paperless/Seafile/Nextcloud create/link pickers. Tapping an item
    // closes the dialog immediately and fires the link call — success refreshes the
    // panel, failure surfaces via the screen's existing error snackbar (see the
    // ViewModel's doc comment on this section).
    if (paperlessPickerOpen) {
        PaperlessDocumentPickerDialog(
            documents = state.paperlessDocuments,
            loading = state.paperlessDocumentsLoading,
            onSelect = { document ->
                paperlessPickerOpen = false
                viewModel.linkPaperlessDocument(document)
            },
            onDismiss = { paperlessPickerOpen = false }
        )
    }
    if (seafilePickerOpen) {
        SeafileFilePickerDialog(
            libraries = state.seafileLibraries,
            browseRepoId = state.seafileBrowseRepoId,
            browsePath = state.seafileBrowsePath,
            browseItems = state.seafileBrowseItems,
            loading = state.seafileBrowseLoading,
            onEnterLibrary = { repoId -> viewModel.enterSeafileDir(repoId) },
            onEnterDir = { path ->
                viewModel.enterSeafileDir(
                    state.seafileBrowseRepoId.orEmpty(),
                    path
                )
            },
            onBack = viewModel::backSeafileDir,
            onSelect = { item ->
                seafilePickerOpen = false
                viewModel.linkSeafileItem(item)
            },
            onDismiss = { seafilePickerOpen = false }
        )
    }
    if (nextcloudPickerOpen) {
        NextcloudFilePickerDialog(
            browsePath = state.nextcloudBrowsePath,
            browseItems = state.nextcloudBrowseItems,
            loading = state.nextcloudBrowseLoading,
            onEnterDir = viewModel::loadNextcloudDir,
            onSelect = { item ->
                nextcloudPickerOpen = false
                viewModel.linkNextcloudItem(item)
            },
            onDismiss = { nextcloudPickerOpen = false }
        )
    }
}

@Composable
@OptIn(
    ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)
fun ContactDetailContent(
    contact: ContactRecordResponse,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    /** 0→1 as the name fades out of the content into the collapsing app bar. */
    headerContentAlpha: Float = 1f,
    deviceLookupKey: String? = null,
    /** The signed-in user's `date_format` preference; falls back to "eu" when absent. */
    dateFormat: String? = null,
    /**
     * Issue #832 (web parity): the settings screen's enabled-fields toggle set. Every
     * gated section below checks `key in enabledFields` before rendering. Defaults to
     * [DEFAULT_ENABLED_CONTACT_FIELDS] so a caller that doesn't pass this (tests, previews)
     * sees the same fields Android showed before this feature existed.
     */
    accountEnabledFields: Set<ContactFieldKey> = DEFAULT_ENABLED_CONTACT_FIELDS,
    /** Issue #1997: whether empty enabled fields are suppressed on this detail view. */
    hideEmpty: Boolean = true,
    /** Fields the user revealed in this visit, so hide-empty keeps them visible. */
    revealedFields: Set<ContactFieldKey> = emptySet(),
    onRevealField: (ContactFieldKey) -> Unit = {},
    onCustomizeFields: () -> Unit = {},
    /** Opens the full edit form (the placeholder rows' "Add" action). */
    onEdit: (Int) -> Unit = {},
    /** The user's custom field definitions and this contact's values (issue #830: editable). */
    fieldDefinitions: List<FieldDefinition> = emptyList(),
    fieldValuesByDefinitionId: Map<String, Any?> = emptyMap(),
    /** The one field definition currently being saved, or null — see ContactDetailViewModel. */
    savingFieldDefinitionId: String? = null,
    onSaveFieldValue: (String, Any?) -> Unit = { _, _ -> },
    /** Issue #4207: false shows the field names without edit controls. */
    fieldValuesLoaded: Boolean = true,
    fieldValuesError: ApiError? = null,
    onRetryFieldValues: () -> Unit = {},
    // M24: inline circle/tag editors. `all*` back the add menus, `contact*` are the currently
    // applied memberships derived from the join rows.
    allCircles: List<Circle> = emptyList(),
    contactCircles: List<Circle> = emptyList(),
    allTags: List<Tag> = emptyList(),
    contactTags: List<Tag> = emptyList(),
    onAddCircle: (Circle) -> Unit = {},
    onRemoveCircle: (Circle) -> Unit = {},
    onAddTag: (Tag) -> Unit = {},
    onRemoveTag: (Tag) -> Unit = {},
    onOpenInContacts: (String) -> Unit = {},
    onViewActivities: (Int) -> Unit = {},
    // Issue #2136: opens the "Add to existing activity" picker.
    onAddToActivity: () -> Unit = {},
    // Issue #3831: opens a new activity preselected to this contact.
    onAddActivity: () -> Unit = {},
    onViewNotes: (Int) -> Unit = {},
    onViewReminders: (Int) -> Unit = {},
    // N7: the contact-attachments sub-screen (issue #710, web parity).
    onViewAttachments: (Int) -> Unit = {},
    // ADR 0040 slice c: the contact photo gallery (web Photos section parity).
    onViewPhotos: (Int) -> Unit = {},
    onViewRelationships: (Int) -> Unit = {},
    onViewCadence: (Int) -> Unit = {},
    onViewLifeEvents: (Int) -> Unit = {},
    onViewGifts: (Int) -> Unit = {},
    onViewPreferences: (Int) -> Unit = {},
    onViewOccasions: (Int) -> Unit = {},
    // Issue #1728: skills/interests, work and anniversaries moved out of the
    // edit form into their own contact-page drill-downs.
    onViewSkills: (Int) -> Unit = {},
    onViewWork: (Int) -> Unit = {},
    // Issue #2302 (ADR 0043): the "Organisations, places & pets" section.
    onViewEntities: (Int) -> Unit = {},
    households: List<ContactHouseholdBlock> = emptyList(),
    onOpenHousehold: (String) -> Unit = {},
    onOpenContact: (Int) -> Unit = {},
    onViewAnniversaries: (Int) -> Unit = {},
    onViewAgenda: (Int) -> Unit = {},
    onViewTimeline: (Int) -> Unit = {},
    onEditActivity: (Int) -> Unit = {},
    onEditNote: (Int) -> Unit = {},
    onEditReminder: (Int) -> Unit = {},
    onCompleteReminder: (Int) -> Unit = {},
    completions: List<ReminderCompletion> = emptyList(),
    unsent: List<UnsentItem> = emptyList(),
    onUnsentClick: (UnsentItem) -> Unit = {},
    onUndoCompletion: (Int) -> Unit = {},
    /**
     * Issue #219: opens the profile-photo upload flow. The large avatar is the
     * entry point (web's `ContactHeader`); null renders the avatar plain.
     */
    onUploadProfilePicture: (() -> Unit)? = null,
    // Issue #212: the header star toggle (web #173) — optimistic in the
    // ViewModel with a rollback on failure.
    onToggleFavorite: () -> Unit = {},
    // T90 / issue #831: whether this contact is the caller's self-contact
    // pointer — drives the header "You" badge (web parity).
    isMe: Boolean = false,
    // Issue #220: the External Links panel (ExternalIdentity substrate). The
    // Immich link renders as a rich row (thumbnail, person name, photo count)
    // via [immichSummary]; other systems render generically.
    externalIdentities: List<ExternalIdentity> = emptyList(),
    immichSummary: ImmichPersonSummary? = null,
    onDeleteExternalIdentity: (ExternalIdentity) -> Unit = {},
    onUnlinkImmich: () -> Unit = {},
    // Issue #836: the Immich "sync now" trigger and the ExternalActivity
    // events merged into the unified timeline below.
    immichSyncing: Boolean = false,
    onSyncImmich: () -> Unit = {},
    externalActivities: List<ExternalActivity> = emptyList(),
    // Issue #236: whether each file/document integration is configured — gates
    // its "Add link" row below, mirroring web's FileLinksPanel.
    paperlessConfigured: Boolean = false,
    seafileConfigured: Boolean = false,
    nextcloudConfigured: Boolean = false,
    onAddPaperlessLink: () -> Unit = {},
    onAddSeafileLink: () -> Unit = {},
    onAddNextcloudLink: () -> Unit = {},
    // Issue #383 (ADR-0023): the relationship health score header badge. Null
    // (loading, fetch failure, or a contact with no computable score) simply
    // omits the badge — never errors the screen (ContactScoreRepository's own
    // doc comment: server-computed, nothing to mirror or retry locally here).
    score: ContactScoreResponse? = null,
    // Issue #1798 (ADR 0023 amendment): the target picker inside the score
    // dialog writes through its own route; these thread the ViewModel actions.
    onSetTargetCloseness: (String?) -> Unit = {},
    /**
     * Issue #1798: the pending cadence-policy offer returned by a target write.
     * Non-null shows the offer dialog; accepting creates the policy, dismissing
     * leaves the target set with no policy (a server no-op).
     */
    cadencePolicyOffer: CadencePolicyInput? = null,
    onAcceptCadenceOffer: () -> Unit = {},
    onDismissCadenceOffer: () -> Unit = {},
    // Issue #1763: drill-down trailing counts (null until loaded / on fetch failure).
    lifeEventCount: Int? = null,
    giftCount: Int? = null,
    entityCount: Int? = null,
    occasionCount: Int? = null,
    photoCount: Int? = null,
    preferenceCount: Int? = null,
    agendaCount: Int? = null,
    relationshipCount: Int? = null,
    attachmentCount: Int? = null,
    cadenceCount: Int? = null,
    // Issue #2646: link id -> entity name, for the "from <name>" chip on projected rows.
    projectedEntityNames: Map<String, String> = emptyMap(),
    /** Issue #3875: the link-field-type registry used by the online-service rows. */
    linkFieldTypes: List<LinkFieldType> = emptyList()
) {
    val card = contact.card
    // Issue #1997: per-contact overrides and hide-empty are applied here so a
    // caller that passes only the account set still gets the resolved view.
    val enabledFields = contact.renderedFieldKeys(accountEnabledFields, hideEmpty, revealedFields)
    val hiddenEmptyFields =
        contact.hiddenEmptyFieldKeys(accountEnabledFields, hideEmpty, revealedFields)
    // Issue #1763: counts for the three drill-downs whose rows are already
    // preloaded on the contact record. The other seven arrive via the
    // ViewModel's independent, best-effort count loads (null = not loaded).
    val activityCount = contact.activities.orEmpty().count { !it.deleted }
    val noteCount = contact.notes.orEmpty().count { !it.deleted }
    val reminderCount = contact.reminders.orEmpty().size
    // Issue #1728: the three moved-out groups are also preloaded on the record.
    val personalInfoCount = card?.personalInfo.orEmpty().size
    // Issue #2647: count only what the Work screen lists, i.e. the subsections still enabled.
    val workOrganizations =
        if (ContactFieldKey.ORGANIZATIONS in
            enabledFields
        ) {
            card?.organizations.orEmpty().size
        } else {
            0
        }
    val workTitles =
        if (ContactFieldKey.TITLES in enabledFields) card?.titles.orEmpty().size else 0
    val hasWorkInformation = ContactFieldKey.WORK_INFORMATION in enabledFields &&
        !contact.crm?.workInformation.isNullOrBlank()
    val workCount = workOrganizations + workTitles + (if (hasWorkInformation) 1 else 0)
    // Issue #383: local dialog visibility only — the data itself lives in
    // ContactDetailUiState.score, loaded once by the ViewModel and passed in
    // as [score]. Kept local (rather than hoisted to ContactDetailScreen like
    // the delete/archive confirmations) since opening/closing this dialog has
    // no side effect to drive through the ViewModel.
    var showScoreDetails by remember { mutableStateOf(false) }
    val entitiesSupported = isServerFeatureSupported(ServerFeature.ENTITIES)
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("contact-detail-list"),
        state = listState
    ) {
        item {
            // Large photo + name header on the bone surface. It sits under the
            // transparent app bar; scrolling collapses the app bar over it
            // (Android Contacts pattern).
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 24.dp)
                    // Cross-fade the large header out as the name transfers
                    // into the collapsing app bar (mirrors the bar-title alpha).
                    .graphicsLayer { alpha = headerContentAlpha },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ContactAvatar(
                    photoUri = card?.photoUri ?: contact.photoThumbnail,
                    contentDescription = stringResource(
                        R.string.contacts_photo_description,
                        card?.displayName.orEmpty()
                    ),
                    size = 120.dp,
                    seed = contact.id.toString(),
                    name = card?.displayName,
                    onClick = onUploadProfilePicture,
                    onClickLabel = stringResource(R.string.contacts_photo_change)
                )
                // #208: the contact name is the de facto page heading but
                // carried no heading semantics, so TalkBack's heading
                // navigation skipped it. The favorite star sits beside it
                // (web's ContactHeader), kept out of the heading's semantics.
                // Issue #1193: Card.Anniversaries[kind=death] IS the deceased
                // state -- no separate flag (web ContactHeader parity).
                val deathAnniversary = card?.anniversaries?.firstOrNull { it.kind == "death" }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Issue #1922: focus/announce the contact name on entry,
                    // including a cold-start deep link (the collapsed app-bar
                    // title is transparent at the top, so the large header is
                    // the visible page title).
                    ScreenTitle(
                        text = card?.displayName ?: stringResource(R.string.contact_title_fallback),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    if (deathAnniversary != null) {
                        // Issue #1193: neutral, non-interactive chip -- same
                        // pattern as the "You" badge below, web ContactHeader
                        // parity (Archived/Deceased are states, not warnings).
                        AssistChip(
                            onClick = {},
                            enabled = false,
                            label = { Text(stringResource(R.string.contact_deceased_badge)) },
                            modifier = Modifier.testTag("deceased-badge").focusRing()
                        )
                    }
                    if (isMe) {
                        // T90 / issue #831: being yourself is not a status condition —
                        // a neutral, non-interactive chip (web ContactHeader parity).
                        AssistChip(
                            onClick = {},
                            enabled = false,
                            label = { Text(stringResource(R.string.contact_you_badge)) },
                            modifier = Modifier.testTag("you-badge").focusRing()
                        )
                    }
                    // Issue #383 (ADR-0023): the relationship health score badge.
                    // Absent (null) score simply omits the badge.
                    if (score != null) {
                        HealthScoreBadge(
                            score = score.score,
                            band = score.band,
                            onClick = { showScoreDetails = true }
                        )
                        // Issue #1798: "Target: close · drifting", tinted by the
                        // target status band. Tapping opens the same breakdown.
                        val target = score.target
                        if (target != null) {
                            AssistChip(
                                onClick = { showScoreDetails = true },
                                label = {
                                    Text(
                                        text = stringResource(
                                            R.string.target_closeness_chip,
                                            targetTierLabel(target.tier),
                                            targetStatusLabel(target.status)
                                        ),
                                        color = healthBandColor(targetStatusBand(target.status))
                                    )
                                },
                                modifier = Modifier.testTag("target-closeness-chip").focusRing()
                            )
                        }
                    }
                    // Issue #212: the always-visible star toggle, mirroring web
                    // ContactHeader — optimistic flip + rollback in the
                    // ViewModel so the star never silently disagrees with the DB.
                    AccessibleIconButton(onClick = onToggleFavorite) {
                        Icon(
                            imageVector = if (contact.isFavorite) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            contentDescription = stringResource(
                                if (contact.isFavorite) R.string.contacts_unfavorite_contact else R.string.contacts_favorite_contact,
                                card?.displayName.orEmpty()
                            ),
                            tint = if (contact.isFavorite) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    // Issue #3831: quick add-activity action beside the avatar/name,
                    // mirroring web's ContactHeader button.
                    AccessibleIconButton(onClick = onAddActivity) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.EventNote,
                            contentDescription = stringResource(
                                R.string.contact_add_activity_quick
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                val nickname = card?.nicknames?.firstOrNull()?.name
                val birthday = card?.anniversaries?.firstOrNull {
                    it.kind == "birth"
                }?.date?.partial
                if (nickname != null && ContactFieldKey.NICKNAME in enabledFields) {
                    Text(
                        text = "\"$nickname\"",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (ContactFieldKey.BIRTHDAY in enabledFields) {
                    Text(
                        text = if (birthday != null) {
                            stringResource(
                                R.string.contact_birthday_label,
                                birthday.display(dateFormat ?: DateFormat.EU)
                            )
                        } else {
                            stringResource(R.string.contact_birthday_not_set)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                val dateOfDeath = deathAnniversary?.date?.partial
                if (dateOfDeath != null) {
                    Text(
                        text = stringResource(
                            R.string.contact_deceased_date_label,
                            dateOfDeath.display(dateFormat ?: DateFormat.EU)
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                // Issue #832: crm.gender — free text, shown alongside nickname/birthday
                // rather than in its own SectionCard (matches web's compact header treatment).
                val gender = contact.crm?.gender
                if (ContactFieldKey.GENDER in enabledFields) {
                    Text(
                        text = gender?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.contact_gender_not_set),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            ContactFieldToolbar(
                hiddenEmptyFields = hiddenEmptyFields,
                onReveal = onRevealField,
                onCustomize = onCustomizeFields
            )
        }
        // Issue #3172 (#3163 parity): "Lives at" cards, nothing when the contact is in no household.
        contactHouseholdItems(households, onOpenHousehold, onOpenContact)
        // Issue #1728: non-birth anniversaries moved to their own drill-down
        // (the header's birthday entry stays above). Kept here only for the
        // drill-down row's count.
        val otherAnniversaries = card?.anniversaries.orEmpty().filter { it.kind != "birth" }
        val pronouns = card?.speakToAs?.pronouns.orEmpty()
        val grammaticalGenders = card?.speakToAs?.grammaticalGenders.orEmpty()
        if (ContactFieldKey.SPEAK_TO_AS in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_speak_to_as)
                SectionCard(sectionTitle) {
                    if (pronouns.isEmpty() && grammaticalGenders.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        pronouns.forEach { p -> p.pronouns?.let { InfoRow(it) } }
                        grammaticalGenders.forEach { g -> g.value?.let { InfoRow(it) } }
                    }
                }
            }
        }
        // Issue #1728: personal info (skills & interests) moved to its own drill-down.
        if (ContactFieldKey.KEYWORDS in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_keywords)
                SectionCard(sectionTitle) {
                    val keywords = card?.keywords.orEmpty()
                    if (keywords.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        InfoRow(keywords.joinToString(", "))
                    }
                }
            }
        }
        if (ContactFieldKey.PREFERRED_LANGUAGES in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_preferred_languages)
                SectionCard(sectionTitle) {
                    val languages = card?.preferredLanguages.orEmpty()
                    if (languages.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        languages.forEach { pref -> pref.language?.let { InfoRow(it) } }
                    }
                }
            }
        }
        if (ContactFieldKey.PHONES in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_phone)
                SectionCard(sectionTitle) {
                    val phones = card?.phones.orEmpty()
                    if (phones.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        phones.forEach { PhoneRow(it) }
                    }
                }
            }
        }
        if (ContactFieldKey.ADDRESSES in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_address)
                SectionCard(sectionTitle) {
                    val addresses = card?.addresses.orEmpty()
                    if (addresses.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        addresses.forEach { address ->
                            AddressRow(
                                address,
                                entityLinkIdFromElementId(
                                    address.id
                                )?.let { projectedEntityNames[it] }
                            )
                        }
                    }
                }
            }
        }
        if (ContactFieldKey.EMAILS in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_email)
                SectionCard(sectionTitle) {
                    val emails = card?.emails.orEmpty()
                    if (emails.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        emails.forEach { EmailRow(it) }
                    }
                }
            }
        }
        // Issue #832: each sub-list is gated independently before concatenation — this is
        // one merged UI section for three separate ContactFieldKeys, so disabling e.g.
        // socialProfiles must not hide impp/otherOnlineServices entries.
        val onlineSections = listOf(
            ContactFieldKey.IMPP_ADDRESSES to card?.imppAddresses.orEmpty(),
            ContactFieldKey.SOCIAL_PROFILES to card?.socialProfiles.orEmpty(),
            ContactFieldKey.OTHER_ONLINE_SERVICES to card?.otherOnlineServices.orEmpty()
        ).filter { (key, _) -> key in enabledFields }
        if (onlineSections.isNotEmpty()) {
            val onlineServices = onlineSections.flatMap { it.second }
            item {
                val sectionTitle = stringResource(R.string.contact_online_services)
                SectionCard(sectionTitle) {
                    if (onlineServices.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        onlineServices.forEach { OnlineServiceRow(it, linkFieldTypes) }
                    }
                }
            }
        }
        if (ContactFieldKey.LINKS in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_links)
                SectionCard(sectionTitle) {
                    val links = card?.links.orEmpty()
                    if (links.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        links.forEach { link ->
                            val uri = link.uri.orEmpty()
                            LinkRow(
                                uri = uri,
                                label = link.label ?: uri,
                                linkType = MobileLinkRegistry.forProtocol(link.label)
                            )
                        }
                    }
                }
            }
        }
        // Issue #1728: organizations, titles and work_information moved to the
        // Work drill-down; how_we_met/contact_information stay inline.
        val howWeMet = contact.crm?.howWeMet
        if (ContactFieldKey.HOW_WE_MET in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_how_we_met)
                SectionCard(sectionTitle) {
                    if (howWeMet.isNullOrBlank()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        InfoRow(howWeMet)
                    }
                }
            }
        }
        val contactInformation = contact.crm?.contactInformation
        if (ContactFieldKey.CONTACT_INFORMATION in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_contact_information)
                SectionCard(sectionTitle) {
                    if (contactInformation.isNullOrBlank()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        InfoRow(contactInformation)
                    }
                }
            }
        }
        if (ContactFieldKey.CARD_NOTES in enabledFields) {
            item {
                val sectionTitle = stringResource(R.string.contact_notes)
                SectionCard(sectionTitle) {
                    val notes = card?.notes.orEmpty()
                    if (notes.isEmpty()) {
                        EmptyFieldRow(fieldName = sectionTitle, onAdd = { onEdit(contact.id) })
                    } else {
                        notes.forEach { note -> note.note?.let { InfoRow(it) } }
                    }
                }
            }
        }
        // M24: circles and tags are now editable inline from the detail page (previously
        // circles were a read-only comma-joined string and tags weren't displayed at all).
        item {
            SectionCard(stringResource(R.string.contact_circles)) {
                ChipEditorRow(
                    items = contactCircles,
                    allItems = allCircles,
                    label = { it.name },
                    isApplied = { c -> contactCircles.any { it.id == c.id } },
                    onAdd = onAddCircle,
                    onRemove = onRemoveCircle,
                    emptyText = stringResource(R.string.contact_circles_empty),
                    addLabel = stringResource(R.string.contact_circles_add)
                )
            }
        }
        item {
            SectionCard(stringResource(R.string.contact_tags)) {
                ChipEditorRow(
                    items = contactTags,
                    allItems = allTags,
                    label = { it.name },
                    isApplied = { t -> contactTags.any { it.id == t.id } },
                    onAdd = onAddTag,
                    onRemove = onRemoveTag,
                    emptyText = stringResource(R.string.contact_tags_empty),
                    addLabel = stringResource(R.string.contact_tags_add)
                )
            }
        }
        // One row per definition, iterated over the definitions list rather than the values map
        // — this is what makes a value whose definition was deleted since it was set
        // (definitions and values are fetched independently and can disagree) simply
        // unreachable rather than something that needs a special-case skip.
        if (fieldDefinitions.isNotEmpty()) {
            item {
                // Issue #1731: one drill-down row per group instead of every definition inline.
                // Hide-empty deliberately does not apply to custom fields (web parity: they are
                // not in HIDE_EMPTY_FIELD_KEYS), so a definition with no value still renders.
                CustomFieldGroupsCard(
                    definitions = fieldDefinitions,
                    values = fieldValuesByDefinitionId,
                    savingDefinitionId = savingFieldDefinitionId,
                    onSaveValue = onSaveFieldValue,
                    valuesLoaded = fieldValuesLoaded,
                    valuesError = fieldValuesError,
                    onRetryValues = onRetryFieldValues
                )
            }
        }
        if (externalIdentities.isNotEmpty() || paperlessConfigured || seafileConfigured ||
            nextcloudConfigured
        ) {
            item {
                // Issue #220: the External Links panel (ExternalIdentity
                // substrate). Rendered when there's a link to show OR a
                // configured system to add one for (issue #236 widened the
                // guard so the "Add link" rows are reachable before any link
                // exists — mirrors web's FileLinksPanel `configured.<system>`
                // gate). The Immich link is a rich row (thumbnail + person
                // name + photo count); other systems render as
                // system/external_id with open+delete.
                SectionCard(stringResource(R.string.external_links_title)) {
                    externalIdentities.forEach { identity ->
                        if (identity.system == ExternalSystems.IMMICH) {
                            ImmichLinkRow(
                                identity = identity,
                                summary = immichSummary,
                                contactUid = contact.uid,
                                onUnlink = onUnlinkImmich,
                                syncing = immichSyncing,
                                onSync = onSyncImmich
                            )
                        } else {
                            GenericExternalLinkRow(
                                identity,
                                onDelete = { onDeleteExternalIdentity(identity) }
                            )
                        }
                    }
                    if (paperlessConfigured) {
                        AddExternalLinkRow(
                            stringResource(R.string.external_links_add_paperless),
                            onAddPaperlessLink
                        )
                    }
                    if (seafileConfigured) {
                        AddExternalLinkRow(
                            stringResource(R.string.external_links_add_seafile),
                            onAddSeafileLink
                        )
                    }
                    if (nextcloudConfigured) {
                        AddExternalLinkRow(
                            stringResource(R.string.external_links_add_nextcloud),
                            onAddNextcloudLink
                        )
                    }
                }
            }
        }
        item {
            // Unified timeline: the contact's activities/notes/reminders merged
            // newest-first (Phase 2 item 10). Tapping a row routes to its edit form.
            // Issue #1401 (web T78 parity): a bounded preview of the most recent events
            // (TimelineSection caps it) with "View all" opening the paged explorer —
            // shown regardless of how many events exist, like web.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                SectionTitle(stringResource(R.string.contact_timeline))
                TextButton(
                    onClick = { onViewTimeline(contact.id) },
                    modifier = Modifier.padding(end = 8.dp).buttonFocusRing()
                ) {
                    Text(stringResource(R.string.timeline_view_all))
                }
            }
            TimelineSection(
                items = contact.toTimelineItems(completions, externalActivities),
                onEditActivity = onEditActivity,
                onEditNote = onEditNote,
                onEditReminder = onEditReminder,
                onCompleteReminder = onCompleteReminder,
                onUndoCompletion = onUndoCompletion,
                unsent = unsent,
                onUnsentClick = onUnsentClick,
                onShowAllUnsent = { onViewTimeline(contact.id) }
            )
        }
        if (deviceLookupKey != null) {
            item {
                androidx.compose.material3.ListItem(
                    trailingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRing(placement = FocusRingPlacement.Inside)
                        .clickable { onOpenInContacts(deviceLookupKey) }
                ) {
                    Text(
                        stringResource(R.string.contact_open_in_contacts),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
        }
        // Issue #1763: drill-down rows are grouped by what they are for, each
        // with a leading icon and a trailing count so content is discoverable
        // without opening every screen. Merge is an action and lives in the
        // overflow menu instead of here.
        item { DrillDownGroupHeader(stringResource(R.string.contact_section_history)) }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_activities),
                icon = Icons.Outlined.History,
                count = activityCount,
                onClick = { onViewActivities(contact.id) }
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.add_to_activities_action),
                icon = Icons.Outlined.History,
                count = null,
                onClick = onAddToActivity,
                tag = "add-to-activity"
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_notes),
                icon = Icons.Outlined.EditNote,
                count = noteCount,
                onClick = { onViewNotes(contact.id) }
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_life_events),
                icon = Icons.Outlined.Celebration,
                count = lifeEventCount,
                onClick = { onViewLifeEvents(contact.id) }
            )
        }
        item { DrillDownGroupHeader(stringResource(R.string.contact_section_planning)) }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_reminders),
                icon = Icons.Outlined.Notifications,
                count = reminderCount,
                onClick = { onViewReminders(contact.id) }
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_cadence),
                icon = Icons.Outlined.Schedule,
                count = cadenceCount,
                onClick = { onViewCadence(contact.id) }
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_agenda),
                icon = Icons.Outlined.Forum,
                count = agendaCount,
                onClick = { onViewAgenda(contact.id) }
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_gifts),
                icon = Icons.Outlined.CardGiftcard,
                count = giftCount,
                onClick = { onViewGifts(contact.id) }
            )
        }
        item { DrillDownGroupHeader(stringResource(R.string.contact_section_about)) }
        // Issue #1728: the groups that left the edit form each get a row here.
        if (ContactFieldKey.PERSONAL_INFO in enabledFields) {
            item {
                DrillDownRow(
                    label = stringResource(R.string.contact_skills_interests),
                    icon = Icons.Outlined.Lightbulb,
                    count = personalInfoCount,
                    onClick = { onViewSkills(contact.id) },
                    tag = "drill-down-skills"
                )
            }
        }
        if (ContactFieldKey.ORGANIZATIONS in enabledFields ||
            ContactFieldKey.TITLES in enabledFields ||
            ContactFieldKey.WORK_INFORMATION in enabledFields
        ) {
            item {
                DrillDownRow(
                    label = stringResource(R.string.contact_work),
                    icon = Icons.Outlined.Work,
                    count = workCount,
                    onClick = { onViewWork(contact.id) },
                    tag = "drill-down-work"
                )
            }
        }
        // Issue #2302: shared organisations, places and pets this contact is linked to. Always
        // shown (it is not a Card field, so the enabled-fields setting does not gate it).
        // Issue #2527: `/entities` needs a v1.7.0 server, so the row is hidden before that.
        if (entitiesSupported) {
            item {
                DrillDownRow(
                    label = stringResource(R.string.contact_entities),
                    icon = Icons.Outlined.Business,
                    count = entityCount,
                    onClick = { onViewEntities(contact.id) },
                    tag = "drill-down-entities"
                )
            }
        }
        if (ContactFieldKey.ANNIVERSARIES in enabledFields) {
            item {
                DrillDownRow(
                    label = stringResource(R.string.contact_anniversaries),
                    icon = Icons.Outlined.Celebration,
                    count = otherAnniversaries.size,
                    onClick = { onViewAnniversaries(contact.id) },
                    tag = "drill-down-anniversaries"
                )
            }
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_preferences),
                icon = Icons.Outlined.Tune,
                count = preferenceCount,
                onClick = { onViewPreferences(contact.id) }
            )
        }
        // ADR 0024 (issue #2521): standing card/gift/invite obligations for this contact.
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_occasions),
                icon = Icons.Outlined.Event,
                count = occasionCount,
                onClick = { onViewOccasions(contact.id) },
                tag = "drill-down-occasions"
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_relationships),
                icon = Icons.Outlined.People,
                count = relationshipCount,
                onClick = { onViewRelationships(contact.id) }
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_images_title),
                icon = Icons.Outlined.PhotoLibrary,
                count = photoCount,
                onClick = { onViewPhotos(contact.id) }
            )
        }
        item {
            DrillDownRow(
                label = stringResource(R.string.contact_attachments),
                icon = Icons.Outlined.AttachFile,
                count = attachmentCount,
                onClick = { onViewAttachments(contact.id) }
            )
        }
        item { Box(modifier = Modifier.size(32.dp)) }
    }

    // Issue #383 (ADR-0023): the facet breakdown behind the header badge —
    // the score is never a black box. Every facet renders verbatim from the
    // server response; nothing here is recomputed on-device.
    if (showScoreDetails && score != null) {
        AlertDialog(
            onDismissRequest = { showScoreDetails = false },
            title = { Text(stringResource(R.string.health_score_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Issue #1734: an ambient contact's recency/frequency come from the flag or
                    // household, not from logged activity -- say so before the facets.
                    if (score.ambient) {
                        AmbientExplanation(
                            reason = score.ambientReason,
                            modifier = Modifier.testTag("health-score-ambient")
                        )
                    }
                    ScoreFacetRow(
                        stringResource(R.string.health_score_facet_recency),
                        score.recency
                    )
                    ScoreFacetRow(
                        stringResource(R.string.health_score_facet_frequency),
                        score.frequency
                    )
                    ScoreFacetRow(
                        stringResource(R.string.health_score_facet_closeness),
                        score.closeness
                    )
                    ScoreFacetRow(
                        stringResource(R.string.health_score_facet_reach_out),
                        score.reachOut
                    )
                    ScoreFacetRow(
                        stringResource(R.string.health_score_facet_last_updated),
                        score.lastUpdated
                    )
                    // Issue #1798: the target-closeness picker + the server's
                    // plain-language explanation of the current status.
                    HorizontalDivider()
                    Text(
                        text = stringResource(R.string.target_closeness_label),
                        style = MaterialTheme.typography.titleSmall
                    )
                    TargetClosenessPicker(
                        selected = contact.crm?.targetCloseness,
                        onSelect = onSetTargetCloseness
                    )
                    val target = score.target
                    if (target != null) {
                        Text(
                            text = scoreReasonText(
                                target.reasonCode,
                                target.reasonParams,
                                target.reason
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("target-closeness-reason")
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showScoreDetails = false },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_close))
                }
            }
        )
    }

    // Issue #1798 (ADR 0023 amendment, decision 1): setting a target on a
    // contact with no cadence policy offers to create one at the tier's
    // default interval. Accepting creates it; dismissing is a server no-op,
    // leaving the target set without a policy.
    if (cadencePolicyOffer != null) {
        val contactName = card?.displayName ?: stringResource(R.string.contact_title_fallback)
        AlertDialog(
            onDismissRequest = onDismissCadenceOffer,
            modifier = Modifier.testTag("target-closeness-offer"),
            title = { Text(stringResource(R.string.target_closeness_offer_title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.target_closeness_offer_body,
                        cadencePolicyOffer.targetIntervalDays,
                        contactName,
                        cadencePolicyOffer.targetIntervalDays
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = onAcceptCadenceOffer, modifier = Modifier.buttonFocusRing()) {
                    Text(stringResource(R.string.target_closeness_offer_accept))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCadenceOffer, modifier = Modifier.buttonFocusRing()) {
                    Text(stringResource(R.string.target_closeness_offer_dismiss))
                }
            }
        )
    }
}

/**
 * Issue #1798: the target-closeness dropdown in the score breakdown. "No
 * target" plus the four tier tokens; the selected value is the contact's
 * current `crm.target_closeness`. Selecting writes through the ViewModel's
 * dedicated target-closeness route (the contact PUT never writes it).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TargetClosenessPicker(selected: String?, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = selected?.let { targetTierLabel(it) }
        ?: stringResource(R.string.target_closeness_none)
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        ThemedOutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            label = { Text(stringResource(R.string.target_closeness_label)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .testTag("target-closeness-picker")
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.target_closeness_none)) },
                onClick = {
                    onSelect(null)
                    expanded = false
                },
                modifier = Modifier.menuItemFocusRing()
            )
            TargetClosenessTier.ALL.forEach { tier ->
                DropdownMenuItem(
                    text = { Text(targetTierLabel(tier)) },
                    onClick = {
                        onSelect(tier)
                        expanded = false
                    },
                    modifier = Modifier.menuItemFocusRing()
                )
            }
        }
    }
}

/**
 * One weighted facet row in the [ContactDetailContent] score-breakdown
 * dialog: its label, its 0-100 sub-score + weight, and its explanation,
 * rendered in the UI language from [ContactScoreFacet.reasonCode].
 */
@Composable
private fun ScoreFacetRow(label: String, facet: ContactScoreFacet) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = label, style = MaterialTheme.typography.titleSmall)
            Text(
                text = stringResource(
                    R.string.health_score_facet_value,
                    facet.value.roundToInt(),
                    facet.weight.roundToInt()
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = scoreReasonText(facet.reasonCode, facet.reasonParams, facet.reason),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Issue #1763: a section heading above a group of contact drill-down rows. */
@Composable
private fun DrillDownGroupHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { heading() }
    )
}

/**
 * Issue #1763: one drill-down row — a leading icon, the section label with its
 * trailing count ("Notes · 2"), and a forward arrow. A null [count] means the
 * independent count fetch hasn't succeeded, so only the label renders.
 */
@Composable
private fun DrillDownRow(
    label: String,
    icon: ImageVector,
    count: Int?,
    onClick: () -> Unit,
    tag: String? = null
) {
    androidx.compose.material3.ListItem(
        leadingContent = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingContent = {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowForward,
                contentDescription = null
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .focusRing(placement = FocusRingPlacement.Inside)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = if (count != null) {
                stringResource(R.string.contact_drilldown_count, label, count)
            } else {
                label
            },
            style = MaterialTheme.typography.bodyLarge
        )
    }
}

@Composable
internal fun SectionCard(title: String, content: @Composable () -> Unit) {
    AppCard(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            // T63 Android port: field-group captions ("Phone", "Address",
            // "Email", ...) get IBM Plex Mono, mirroring the web's
            // EditableField/EditableArrayField caption treatment (contrast
            // against the sans/mono field values below). labelLarge itself
            // stays global-sans (it's also the Button/NavigationDrawerItem
            // default) -- scoped here via .copy(fontFamily = ...) instead.
            // #208: section titles carried no heading semantics, so
            // TalkBack's heading navigation skipped every card on this
            // screen. One fix here covers all SectionCard call sites.
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontFamily = MycorrhizalFonts.mono
                ),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .semantics { heading() }
            )
            content()
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    // T63 Android port: see SectionCard's matching comment above.
    // #208: see SectionCard's matching comment above.
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge.copy(fontFamily = MycorrhizalFonts.mono),
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .semantics { heading() }
    )
}

@Composable
private fun InfoRow(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    )
}

/**
 * Issue #830: one custom-field row on the contact detail page — a read-only display of the
 * current value plus a pencil-toggled inline editor, direct port of web's `CustomFieldValueRow`
 * (`frontend/src/components/CustomFieldValueRow.tsx`). [onSave] receives the raw wire value to
 * send (or null to remove this definition's value) — the empty-check and editor→wire conversion
 * happen here, mirroring `CustomFieldValueRow.tsx`'s own `handleSave`.
 */
@Composable
internal fun CustomFieldValueRow(
    definition: FieldDefinition,
    value: Any?,
    saving: Boolean,
    onSave: (Any?) -> Unit,
    /** False while the stored values are not loaded: the value is shown read-only (issue #4376). */
    editable: Boolean = true
) {
    var editing by remember(definition.id) { mutableStateOf(false) }
    var editorValue by remember(
        definition.id,
        value
    ) { mutableStateOf(wireToEditorValue(definition, value)) }

    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = definition.label.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            if (!editing && editable) {
                AccessibleIconButton(
                    onClick = {
                        editorValue = wireToEditorValue(definition, value)
                        editing = true
                    }
                ) {
                    Icon(
                        Icons.Outlined.Edit,
                        contentDescription = stringResource(
                            R.string.contact_custom_field_edit_named,
                            definition.label.orEmpty()
                        ),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        if (editing) {
            CustomFieldValueEditor(
                definition = definition,
                value = editorValue,
                onChange = { editorValue = it }
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(
                    onClick = {
                        editorValue = wireToEditorValue(definition, value)
                        editing = false
                    },
                    enabled = !saving,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = {
                        val next = if (isEditorValueEmpty(definition, editorValue)) {
                            null
                        } else {
                            editorToWireValue(definition, editorValue)
                        }
                        onSave(next)
                        editing = false
                    },
                    enabled = !saving,
                    modifier = Modifier.buttonFocusRing()
                ) {
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp).padding(end = 8.dp)
                        )
                    }
                    Text(stringResource(R.string.action_save))
                }
            }
        } else {
            // "—" mirrors the web app's own hardcoded no-value placeholder
            // (CustomFieldValueRow.tsx) — a punctuation glyph, not translated text.
            val display = fieldValueDisplay(definition, value).ifBlank { "—" }
            Text(
                text = display,
                style = MaterialTheme.typography.bodyMedium,
                color = if (display ==
                    "—"
                ) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )
        }
    }
}

/**
 * Issue #830: the per-[FieldDefinition.type] input, direct port of web's `FieldValueEditor`
 * (`frontend/src/components/FieldValueEditor.tsx`). [value] is editor state (see
 * [wireToEditorValue]'s doc comment), not a raw wire value — a `String` for every scalar type
 * except boolean (`Boolean`) and multi (`List<String>`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomFieldValueEditor(
    definition: FieldDefinition,
    value: Any,
    onChange: (Any) -> Unit
) {
    if (isMulti(definition)) {
        val rows = (value as? List<*>)?.mapNotNull { it as? String } ?: emptyList()
        Column {
            rows.forEachIndexed { index, row ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.weight(1f)) {
                        CustomFieldScalarEditor(
                            definition = definition,
                            value = row,
                            onChange = { next ->
                                onChange(rows.toMutableList().also { it[index] = next.toString() })
                            }
                        )
                    }
                    AccessibleIconButton(
                        onClick = { onChange(rows.toMutableList().also { it.removeAt(index) }) }
                    ) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.action_delete)
                        )
                    }
                }
            }
            TextButton(onClick = { onChange(rows + "") }, modifier = Modifier.buttonFocusRing()) {
                Icon(
                    Icons.Outlined.Add,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 4.dp)
                )
                Text(stringResource(R.string.action_add))
            }
        }
    } else {
        CustomFieldScalarEditor(
            definition = definition,
            value = value.toString(),
            onChange = onChange
        )
    }
}

/** One scalar (non-multi) editor for [definition]'s type — boolean/enum get dedicated controls,
 *  every other type is a plain [OutlinedTextField] with a type-appropriate keyboard, mirroring
 *  web's own choice to keep date/datetime/uri/email/phone as plain typed text fields. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomFieldScalarEditor(
    definition: FieldDefinition,
    value: String,
    onChange: (Any) -> Unit
) {
    when (definition.type) {
        "boolean" -> {
            val checked = value == "true"
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .focusRing(placement = FocusRingPlacement.Row)
                    .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Switch(checked = checked, onCheckedChange = null, modifier = Modifier.focusRing())
                Text(stringResource(R.string.contact_custom_field_value_label))
            }
        }

        "enum" -> {
            var expanded by remember { mutableStateOf(false) }
            val options = definition.constraints?.values.orEmpty()
            ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                ThemedOutlinedTextField(
                    value = value,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(stringResource(R.string.contact_custom_field_value_label)) },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(
                            expanded = expanded
                        )
                    },
                    modifier = Modifier.fillMaxWidth().menuAnchor(
                        ExposedDropdownMenuAnchorType.PrimaryNotEditable
                    )
                )
                ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    options.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option) },
                            onClick = {
                                onChange(option)
                                expanded = false
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
            }
        }

        "number" -> ThemedOutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(stringResource(R.string.contact_custom_field_value_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        "date" -> DateField(
            value = value,
            onValueChange = { onChange(it) },
            label = stringResource(R.string.contact_custom_field_value_label),
            mode = DateFieldMode.DATE_ONLY,
            allowClear = true,
            testTag = "custom-field-date-${definition.id}",
            modifier = Modifier.fillMaxWidth()
        )

        "datetime" -> DateField(
            value = value,
            onValueChange = { onChange(it) },
            label = stringResource(R.string.contact_custom_field_value_label),
            mode = DateFieldMode.DATE_TIME_OPTIONAL,
            allowClear = true,
            testTag = "custom-field-datetime-${definition.id}",
            modifier = Modifier.fillMaxWidth()
        )

        "text" -> ThemedOutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(stringResource(R.string.contact_custom_field_value_label)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth()
        )

        "email" -> ThemedOutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(stringResource(R.string.contact_custom_field_value_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        "phone" -> ThemedOutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(stringResource(R.string.contact_custom_field_value_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        "uri" -> ThemedOutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(stringResource(R.string.contact_custom_field_value_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        else -> ThemedOutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(stringResource(R.string.contact_custom_field_value_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/**
 * Issue #1756: a two-line value + type block (M3 two-line list item). The value sits on
 * line 1 (single line, ellipsised; the Text semantics still carry the full value) and the translated type
 * label below it, so a long address can never run into the label and the block survives
 * font scale 2.0. The value and the type are separate nodes.
 */
@Composable
internal fun ValueWithType(value: String, typeToken: String?, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = value,
            style = AppTypography.mono,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!typeToken.isNullOrBlank()) {
            Text(
                text = typeOptionLabel(typeToken),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmailRow(email: Email) {
    val context = LocalContext.current
    val address = email.address.orEmpty()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // M7: the type is `contexts[0]` (web parity — the form's type dropdown writes
        // there), with `label` as a fallback for legacy flat-Type data (backend's
        // buildEmails maps ContactEmail.Type -> Email.Label).
        Column(modifier = Modifier.weight(1f)) {
            ValueWithType(
                value = address,
                typeToken = email.contexts?.firstOrNull() ?: email.label,
                modifier = Modifier.fillMaxWidth()
            )
            // Issue #2377: informational only, so a malformed imported/synced
            // address is easy to spot and fix by hand. Nothing is changed.
            if (!looksLikeEmail(address)) {
                Text(
                    text = stringResource(R.string.contact_email_looks_invalid),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        if (address.isNotBlank()) {
            IconButton(
                onClick = { context.startActivity(FieldActions.emailIntent(address)) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.Outlined.Email,
                    contentDescription = stringResource(R.string.cd_compose_email),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = { FieldActions.copyText(context, "email", address) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_email),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun PhoneRow(phone: Phone) {
    val context = LocalContext.current
    val number = phone.number.orEmpty()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // M7: the type is `features[0] ?: contexts[0]` (web parity), matching what
        // the form's type dropdown reads. `label` is X-ABLabel, not the type.
        // #3205: '+' numbers show formatted; the dial/SMS/copy actions keep the stored value.
        ValueWithType(
            value = PhoneDisplay.format(number),
            typeToken = phone.features?.firstOrNull() ?: phone.contexts?.firstOrNull(),
            modifier = Modifier.weight(1f)
        )
        if (number.isNotBlank()) {
            IconButton(
                onClick = { context.startActivity(FieldActions.dialIntent(number)) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.Outlined.Call,
                    contentDescription = stringResource(R.string.cd_call),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            // SMS for mobile numbers (T34 phone detection). Mirrors the web
            // app's `phoneHasToken` (ContactInformation.tsx): a phone is SMS-able
            // if `features`, `contexts`, or the type/label carries a cell/mobile
            // token. The backend populates `features` only on vCard import —
            // CRM-created contacts carry the type in `label`, so checking only
            // `features` (as this did) hid the SMS button for those.
            if (phone.isMobile()) {
                IconButton(
                    onClick = { context.startActivity(FieldActions.smsIntent(number)) },
                    modifier = Modifier.focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.Message,
                        contentDescription = stringResource(R.string.cd_text),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            IconButton(
                onClick = { FieldActions.copyText(context, "phone", number) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_phone),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

/** T34 phone-feature detection, mirroring the web app's `phoneHasToken`. */
private fun Phone.isMobile(): Boolean {
    val tokens = (features.orEmpty() + contexts.orEmpty() + listOfNotNull(label))
        .map { it.trim().lowercase() }
    return tokens.any { it == "cell" || it == "mobile" }
}

@Composable
private fun AddressRow(address: Address, projectedEntityName: String?) {
    val context = LocalContext.current
    // #3205: laid out by the country's shared format; `full` and unknown kinds still win/show.
    val locale = LocalConfiguration.current.locales[0]
    val text = address.displayText(AddressFormats.load(context), locale)
    // ADR 0043: a projected `ent-` address is the linked place's value, shown with its source chip.
    val projected = isProjectedElementId(address.id)
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = text, style = MaterialTheme.typography.bodyLarge)
            if (projected) ProjectedFromChip(entityName = projectedEntityName)
        }
        if (text.isNotBlank()) {
            IconButton(
                onClick = { context.startActivity(FieldActions.mapIntent(text)) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.Outlined.Map,
                    contentDescription = stringResource(R.string.cd_open_maps),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(
                onClick = { FieldActions.copyText(context, "address", text) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(R.string.cd_copy_address),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun OnlineServiceRow(service: OnlineService, linkFieldTypes: List<LinkFieldType>) {
    val context = LocalContext.current
    val handle = if (!service.uri.isNullOrBlank()) {
        service.uri.orEmpty()
    } else {
        service.user.orEmpty()
    }
    val serviceName = service.service ?: service.label.orEmpty()
    val type = OnlineServiceLinks.findType(linkFieldTypes, service.service)
    val openLink: (() -> Unit)? = OnlineServiceLinks.resolve(service, linkFieldTypes)?.let { url ->
        {
            try {
                context.startActivity(FieldActions.browserIntent(url))
            } catch (_: ActivityNotFoundException) {
                // No browser installed: the row stays inert instead of crashing.
            }
        }
    }
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = MdiLinkIcons.vectorFor(type?.icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(modifier = Modifier.weight(1f)) {
                if (serviceName.isNotBlank()) {
                    Text(
                        text = serviceName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (handle.isNotBlank()) {
                    Text(
                        text = handle,
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (openLink != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            Color.Unspecified
                        },
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = if (openLink != null) {
                            Modifier.focusRing().clickable(role = Role.Button, onClick = openLink)
                        } else {
                            Modifier
                        }
                    )
                }
            }
            if (openLink != null) {
                IconButton(
                    onClick = openLink,
                    modifier = Modifier.focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = stringResource(R.string.cd_open_link),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            if (handle.isNotBlank()) {
                IconButton(
                    onClick = { FieldActions.copyText(context, "url", handle) },
                    modifier = Modifier.focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.cd_copy_link),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        // Item 12 (§7.6) enrichment: the service (e.g. "Signal") maps to a
        // registry protocol, whose actions show once the app is detected.
        MobileLinkRegistry.forProtocol(serviceName)?.let { linkType ->
            if (handle.isNotBlank()) {
                MobileLinkActions(linkType = linkType, handle = handle)
            }
        }
    }
}

@Composable
private fun LinkRow(uri: String, label: String, linkType: MobileLinkType?) {
    val context = LocalContext.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (uri.isNotBlank()) {
                IconButton(
                    onClick = { context.startActivity(FieldActions.browserIntent(uri)) },
                    modifier = Modifier.focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = stringResource(R.string.cd_open_link),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(
                    onClick = { FieldActions.copyText(context, "url", uri) },
                    modifier = Modifier.focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.cd_copy_link),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        if (linkType != null) {
            MobileLinkActions(linkType = linkType, handle = uri)
        }
    }
}

/**
 * Item 12 (§7.6) enrichment chips for a known-protocol link. Requests
 * READ_CONTACTS inline (not at startup, per §8.3) so the resolver can query
 * ContactsContract.Data for the installed-app MIMETYPEs; a denied permission
 * degrades to nothing (the caller already shows the plain link + copy row).
 */
@Composable
private fun MobileLinkActions(linkType: MobileLinkType, handle: String) {
    val context = LocalContext.current
    var availableActions by remember { mutableStateOf<List<MobileLinkAction>>(emptyList()) }
    var permissionAsked by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionAsked = true
        if (granted) {
            scope.launch {
                val resolver = MobileLinkActionResolver(context.contentResolver)
                availableActions = resolver.resolveAvailableActions(linkType, handle)
            }
        }
    }

    LaunchedEffect(linkType, handle) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            val resolver = MobileLinkActionResolver(context.contentResolver)
            availableActions = try {
                resolver.resolveAvailableActions(linkType, handle)
            } catch (_: SecurityException) {
                emptyList()
            }
        } else if (!permissionAsked) {
            permissionLauncher.launch(Manifest.permission.READ_CONTACTS)
        }
    }

    if (availableActions.isNotEmpty()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 4.dp)
        ) {
            availableActions.forEach { action ->
                AssistChip(
                    onClick = {
                        try {
                            context.startActivity(action.intentBuilder(handle))
                        } catch (_: Exception) {
                            // No handler for the deep link — fall back to the browser.
                            context.startActivity(FieldActions.browserIntent(handle))
                        }
                    },
                    label = { Text(stringResource(action.label)) },
                    leadingIcon = {
                        Icon(
                            imageVector = when (action.kind) {
                                MobileActionKind.MESSAGE -> Icons.AutoMirrored.Outlined.Message
                                MobileActionKind.VOICE_CALL -> Icons.Outlined.Call
                                MobileActionKind.VIDEO_CALL -> Icons.Outlined.Videocam
                                MobileActionKind.APP_OPEN -> Icons.AutoMirrored.Outlined.OpenInNew
                                MobileActionKind.APP_CALL -> Icons.Outlined.Call
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    modifier = Modifier.height(32.dp).focusRing()
                )
            }
        }
    }
}

// --- M24: inline circle/tag chip editor -------------------------------------

/**
 * A chip list with an "add" overflow menu. `items` are the currently applied entities
 * (rendered as removable chips); the add menu lists `allItems` minus the applied ones.
 * Generic over the entity type so circles and tags share one implementation.
 */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
internal fun <T> ChipEditorRow(
    items: List<T>,
    allItems: List<T>,
    label: (T) -> String,
    isApplied: (T) -> Boolean,
    onAdd: (T) -> Unit,
    onRemove: (T) -> Unit,
    emptyText: String,
    addLabel: String
) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (items.isEmpty()) {
            Text(
                text = emptyText,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp)
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items.forEach { item ->
                // #2624: an applied chip is a "remove" button, not a checked toggle — an
                // InputChip(selected = true) is announced as a checked checkbox. A plain chip is
                // a Role.Button; the description names what activating it does, and the 48dp
                // minimum height makes the whole chip (close glyph included) the touch target.
                val removeLabel = stringResource(R.string.contact_chip_remove_named, label(item))
                AssistChip(
                    onClick = { onRemove(item) },
                    label = { Text(label(item)) },
                    trailingIcon = {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = removeLabel }.focusRing()
                )
            }
        }
        val addable = allItems.filter { !isApplied(it) }
        if (addable.isNotEmpty()) {
            var menuExpanded by remember { mutableStateOf(false) }
            Box(modifier = Modifier.padding(top = 4.dp)) {
                AssistChip(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.heightIn(min = 48.dp).focusRing(),
                    label = { Text(addLabel) },
                    leadingIcon = {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    addable.forEach { item ->
                        DropdownMenuItem(
                            text = { Text(label(item)) },
                            onClick = {
                                menuExpanded = false
                                onAdd(item)
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
            }
        }
    }
}

/**
 * Writes an exported vCard to the cache and hands it to the share sheet via FileProvider, so
 * the user can save the file (Files) or send it to any app. `version` null → vCard 4.0;
 * 3 → vCard 3.0 (filename suffix).
 */
private fun shareExportedVcf(
    context: Context,
    contact: ContactRecordResponse?,
    version: Int?,
    bytes: ByteArray
) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val safeName = contact?.card?.displayName
        ?.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        ?: "contact"
    val suffix = if (version == 3) "-v3" else ""
    val file = File(dir, "$safeName$suffix.vcf")
    file.writeBytes(bytes)

    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/vcard"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(
            Intent.createChooser(intent, context.getString(R.string.contact_export_share_title))
        )
    } catch (_: Exception) {
        // No activity can handle the share — nothing to do.
    }
}

/**
 * Issue #219: the picked image's declared byte size, read only from the
 * provider's cursor (never the file contents), so an oversized pick can be
 * rejected without allocating it. null when the provider omits the column.
 */
private fun queryPhotoSize(resolver: ContentResolver, uri: Uri): Long? {
    var size: Long? = null
    resolver.query(uri, null, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
        }
    }
    return size
}

/** Reads the picked image's bytes off the main thread (post-size-probe). */
private fun readPhotoBytes(resolver: ContentResolver, uri: Uri): ByteArray =
    resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)

/** Writes photo bytes to a cache temp file (the uCrop source), or null on IO failure. */
private fun writePhotoBytes(context: Context, bytes: ByteArray): File? {
    val dir = File(context.cacheDir, "photos").apply { mkdirs() }
    return try {
        File(dir, "photo_${System.currentTimeMillis()}.jpg").apply { writeBytes(bytes) }
    } catch (_: Exception) {
        null
    }
}

/**
 * Issue #219: the uCrop intent for the profile-photo crop step (web's
 * react-easy-crop equivalent). Circular 1:1 crop with a 400px result — the
 * backend's `processAndSavePhoto` caps stored photos at 400x400, so the crop
 * output matches what the server would produce itself.
 */
private fun ucropIntent(context: Context, sourceUri: Uri): Intent {
    val dir = File(context.cacheDir, "crops").apply { mkdirs() }
    val dest = File(dir, "crop_${System.currentTimeMillis()}.jpg")
    val options = UCrop.Options().apply {
        setCircleDimmedLayer(true)
        setCompressionFormat(Bitmap.CompressFormat.JPEG)
        setCompressionQuality(90)
    }
    return UCrop.of(sourceUri, Uri.fromFile(dest))
        .withAspectRatio(1f, 1f)
        .withMaxResultSize(400, 400)
        .withOptions(options)
        .getIntent(context)
}

/**
 * Issue #220: the Immich row of the External Links panel. The linked person's
 * thumbnail (proxied through the backend, rendered via Coil's auth stack),
 * person name, photo count, open-in-Immich, and an unlink action. Unlinking
 * keeps the person's ExternalActivity history (web parity) — it is not the
 * generic external-identity delete.
 */
@Composable
private fun ImmichLinkRow(
    identity: ExternalIdentity,
    summary: ImmichPersonSummary?,
    contactUid: String?,
    onUnlink: () -> Unit,
    syncing: Boolean = false,
    onSync: () -> Unit = {}
) {
    val context = LocalContext.current
    val serverOrigin = LocalServerUrl.current
    val personName = summary?.personName
        ?: (identity.metadata?.get("person_name") as? String)
        ?: stringResource(R.string.immich_linked_person)
    val safeUrl = identity.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (contactUid != null) {
            AsyncImage(
                model = resolvePhotoUri(
                    "/api/v1/immich/contacts/$contactUid/thumbnail",
                    serverOrigin
                ),
                contentDescription = stringResource(R.string.immich_link_thumbnail_desc),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                personName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                pluralStringResource(
                    R.plurals.immich_photo_count,
                    summary?.photoCount ?: 0,
                    summary?.photoCount ?: 0
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (safeUrl != null) {
            IconButton(
                onClick = { context.startActivity(FieldActions.browserIntent(safeUrl)) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = stringResource(R.string.cd_open_link),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        AccessibleIconButton(
            onClick = onSync,
            enabled = !syncing,
            modifier = Modifier.testTag("immich-sync-button")
        ) {
            if (syncing) {
                CircularProgressIndicator(modifier = Modifier.padding(4.dp), strokeWidth = 2.dp)
            } else {
                Icon(
                    Icons.Outlined.Sync,
                    contentDescription = stringResource(R.string.immich_sync_now),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        IconButton(onClick = onUnlink, modifier = Modifier.focusRing(shape = CircleShape)) {
            Icon(
                Icons.Outlined.Delete,
                // #205: the row action names the linked person so TalkBack
                // doesn't read a bare "Remove link" on every row.
                contentDescription = stringResource(
                    R.string.external_links_remove_named,
                    personName
                ),
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}

/**
 * Issue #220: a generic ExternalIdentity row (any system except Immich):
 * system + external_id, open-link when the URL is http(s) (an unsafe URL is
 * shown as text, never as a launchable link — web's T41 render-time guard),
 * and a delete action.
 */
@Composable
private fun GenericExternalLinkRow(identity: ExternalIdentity, onDelete: () -> Unit) {
    val context = LocalContext.current
    val safeUrl = identity.url?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                identity.system.orEmpty(),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                identity.externalId,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (safeUrl != null) {
            IconButton(
                onClick = { context.startActivity(FieldActions.browserIntent(safeUrl)) },
                modifier = Modifier.focusRing(shape = CircleShape)
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = stringResource(R.string.cd_open_link),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        IconButton(onClick = onDelete, modifier = Modifier.focusRing(shape = CircleShape)) {
            Icon(
                Icons.Outlined.Delete,
                // #205: the row action names the linked system so TalkBack
                // doesn't read a bare "Remove link" on every row.
                contentDescription = stringResource(
                    R.string.external_links_remove_named,
                    identity.system.orEmpty()
                ),
                tint = MaterialTheme.colorScheme.error
            )
        }
    }
}

/**
 * Issue #236: one "Add <system> link" row in the External Links panel, shown
 * only when that system is configured (mirrors web's FileLinksPanel gate).
 */
@Composable
private fun AddExternalLinkRow(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp).buttonFocusRing()
    ) {
        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
        Text(label)
    }
}

/**
 * Issue #1997: the two display affordances above a contact's fields.
 * "Add a field" lists exactly the enabled fields hide-empty is suppressing
 * (nothing when there are none); "Customize fields" opens the per-contact
 * show/hide dialog. Cosmetic controls only.
 */
@Composable
private fun ContactFieldToolbar(
    hiddenEmptyFields: List<ContactFieldKey>,
    onReveal: (ContactFieldKey) -> Unit,
    onCustomize: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hiddenEmptyFields.isNotEmpty()) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { expanded = true }, modifier = Modifier.buttonFocusRing()) {
                    Icon(
                        Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        stringResource(R.string.contact_field_visibility_add_field),
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    hiddenEmptyFields.forEach { key ->
                        DropdownMenuItem(
                            text = { Text(contactFieldLabel(key)) },
                            onClick = {
                                expanded = false
                                onReveal(key)
                            },
                            modifier = Modifier.menuItemFocusRing()
                        )
                    }
                }
            }
        }
        TextButton(onClick = onCustomize, modifier = Modifier.buttonFocusRing()) {
            Icon(
                Icons.Outlined.Tune,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Text(
                stringResource(R.string.contact_field_visibility_customize),
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

/**
 * A muted placeholder for an enabled field with no value (hide-empty off).
 *
 * [fieldName] is the section's own title, so the row's action is announced as
 * "Add Phone", "Add Email", … rather than a bare "Add". Without it, every empty
 * row on the detail screen exposed the same speakable text, and ATF's
 * `DuplicateSpeakableTextCheck` flagged the screen (the same fix #1724 made for
 * the multi-value editors' "Add email").
 */
@Composable
internal fun EmptyFieldRow(fieldName: String, onAdd: () -> Unit) {
    Row(
        // #2625: the same 16dp inset as a filled InfoRow, so "Not set" lines up with values.
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.contact_field_not_set),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onAdd, modifier = Modifier.buttonFocusRing()) {
            Text(stringResource(R.string.contact_add_named, fieldName))
        }
    }
}
