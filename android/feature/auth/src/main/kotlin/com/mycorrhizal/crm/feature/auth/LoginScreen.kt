package com.mycorrhizal.crm.feature.auth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mycorrhizal.crm.data.passkey.PasskeyIssue
import com.mycorrhizal.crm.data.passkey.SecondFactorPrompt
import com.mycorrhizal.crm.data.passkey.offersPasskey
import com.mycorrhizal.crm.model.util.Validators
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AccessibleIconButton
import com.mycorrhizal.crm.ui.components.AutofillOutlinedTextField
import com.mycorrhizal.crm.ui.components.BiometricActionIcons
import com.mycorrhizal.crm.ui.components.BrandLogo
import com.mycorrhizal.crm.ui.components.FocusRingPlacement
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.brandTopAppBarColors
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage
import com.mycorrhizal.crm.ui.components.showErrorSnackbar

@Composable
fun LoginScreen(
    onLoggedIn: () -> Unit,
    onSignInWithSso: (String) -> Unit = {},
    // M26: links to the register and forgot-password flows.
    onRegisterClick: () -> Unit = {},
    onForgotPasswordClick: () -> Unit = {},
    // ADR 0028 Decision 1/2: the picker's "This device only" row creates/re-activates
    // the Local profile. Gated behind the app's LOCAL_MODE_ENABLED build flag (on
    // now that the embedded host #1262 and account-bundle backup #1264 have landed).
    localModeEnabled: Boolean = false,
    onUseLocalOnly: () -> Unit = {},
    // #203: the OIDC native-return failure (MainActivity) has no ViewModel of
    // its own to report through — it's a session-level event injected from
    // outside, shown through this screen's existing SnackbarHostState.
    oidcError: String? = null,
    onOidcErrorShown: () -> Unit = {},
    viewModel: LoginViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val currentOnLoggedIn = rememberUpdatedState(onLoggedIn)
    val autofillManager = LocalAutofillManager.current
    // Issue #1293: the provider UI launches from this Activity context (never retained).
    val context = LocalContext.current

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                LoginEvent.LoggedIn -> {
                    // Nothing tagged ContentType.NewUsername/NewPassword here
                    // (this is sign-in, not account creation — see
                    // RegisterScreen for that), so there's no "new credential"
                    // capture step. commit() is still what tells the platform
                    // the just-submitted Username/Password fields were used
                    // successfully, which is what triggers the "save to
                    // password manager" prompt for a first-time login.
                    //
                    // N8 (#814): LoggedIn is only emitted once the WHOLE flow
                    // succeeds — for a 2FA account that is after the code step,
                    // never after the password step alone (the server would
                    // have rejected a stale save anyway).
                    autofillManager?.commit()
                    currentOnLoggedIn.value()
                }

                LoginEvent.ServerUrlUpdated -> Unit
            }
        }
    }

    LoginScreenContent(
        uiState = state,
        onServerUrlChange = viewModel::onServerUrlChange,
        onSelectServer = viewModel::onSelectServer,
        onAddServer = viewModel::onAddServer,
        onForgetServer = viewModel::onForgetServer,
        onConfirmDiscardUnsent = viewModel::confirmDiscardUnsent,
        onCancelDiscardUnsent = viewModel::cancelDiscardUnsent,
        onModeChange = viewModel::onModeChange,
        onSubmit = viewModel::onSubmit,
        onTwoFactorSubmit = viewModel::onSubmitTwoFactorCode,
        onUsePasskey = { viewModel.onUsePasskey(context) },
        onUsePasswordlessPasskey = { viewModel.onUsePasswordlessPasskey(context) },
        onUseBiometric = { viewModel.onUseBiometric(context) },
        autoPromptBiometrics = true,
        onBackToCredentials = viewModel::onBackToCredentials,
        onSignInWithSso = onSignInWithSso,
        onRegisterClick = onRegisterClick,
        onForgotPasswordClick = onForgotPasswordClick,
        localModeEnabled = localModeEnabled,
        onUseLocalOnly = onUseLocalOnly,
        onErrorShown = viewModel::onErrorShown,
        oidcError = oidcError,
        onOidcErrorShown = onOidcErrorShown
    )
}

/**
 * Stateless login form — the screen's canonical states are testable directly
 * (ticket §10.4). Field text lives in local `remember` state; credentials
 * (password/API token/2FA code) are never saveable and are passed up on submit.
 * When [LoginUiState.twoFactorStep] is set the credentials form is replaced by
 * the two-factor code step (mirrors web LoginPage.tsx's step machine).
 */
@Composable
fun LoginScreenContent(
    uiState: LoginUiState,
    onServerUrlChange: (String) -> Unit,
    onModeChange: (LoginMode) -> Unit,
    onSubmit: (serverUrl: String, identifier: String, password: String, apiToken: String) -> Unit,
    modifier: Modifier = Modifier,
    onTwoFactorSubmit: (String) -> Unit = {},
    onUsePasskey: () -> Unit = {},
    onUsePasswordlessPasskey: () -> Unit = {},
    onUseBiometric: () -> Unit = {},
    // v1.8.0 follow-up: arriving with an enrolled device offers biometrics
    // immediately; the OS dialog's cancel is how the user reaches the fields.
    // Stateless callers (tests, screenshots) keep the old click-only behavior.
    autoPromptBiometrics: Boolean = false,
    onBackToCredentials: () -> Unit = {},
    onSignInWithSso: (String) -> Unit = {},
    onRegisterClick: () -> Unit = {},
    onForgotPasswordClick: () -> Unit = {},
    localModeEnabled: Boolean = false,
    onUseLocalOnly: () -> Unit = {},
    onErrorShown: () -> Unit = {},
    oidcError: String? = null,
    onOidcErrorShown: () -> Unit = {},
    onSelectServer: (String) -> Unit = {},
    onAddServer: () -> Unit = {},
    onForgetServer: (String) -> Unit = {},
    onConfirmDiscardUnsent: () -> Unit = {},
    onCancelDiscardUnsent: () -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnErrorShown = rememberUpdatedState(onErrorShown)
    val currentOnOidcErrorShown = rememberUpdatedState(onOidcErrorShown)
    val serverUrl = uiState.serverUrl

    // v1.8.0 follow-up: one automatic biometric prompt per arrival once the
    // enrollment check resolves. Cancelling the OS dialog must not re-open it
    // in a loop; the explicit "Sign in with biometrics" action stays below, and
    // a 2FA or in-flight step never gets a competing prompt.
    var biometricPrompted by rememberSaveable { mutableStateOf(false) }
    val currentOnUseBiometric = rememberUpdatedState(onUseBiometric)
    LaunchedEffect(autoPromptBiometrics, uiState.biometricAvailable) {
        if (!autoPromptBiometrics || biometricPrompted || !uiState.biometricAvailable) {
            return@LaunchedEffect
        }
        if (uiState.twoFactorStep || uiState.isLoading) return@LaunchedEffect
        biometricPrompted = true
        currentOnUseBiometric.value()
    }

    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var addingServer by rememberSaveable { mutableStateOf(false) }
    var addServerUrl by rememberSaveable { mutableStateOf("") }
    var addServerInvalid by rememberSaveable { mutableStateOf(false) }
    var forgetCandidate by remember { mutableStateOf<RememberedServer?>(null) }
    var identifier by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var apiToken by remember { mutableStateOf("") }
    var twoFactorCode by remember { mutableStateOf("") }

    fun closePicker() {
        pickerOpen = false
        addingServer = false
        addServerUrl = ""
        addServerInvalid = false
    }

    BackHandler(enabled = pickerOpen) {
        if (addingServer) {
            addingServer = false
            addServerUrl = ""
            addServerInvalid = false
        } else {
            pickerOpen = false
        }
    }
    // N8 (#814): a stale code must not survive leaving the step (a consumed
    // challenge is single-use, and the code is transient by design).
    LaunchedEffect(uiState.twoFactorStep) {
        if (!uiState.twoFactorStep) twoFactorCode = ""
    }

    forgetCandidate?.let { server ->
        AlertDialog(
            onDismissRequest = { forgetCandidate = null },
            title = { Text(stringResource(R.string.login_forget_server_title)) },
            text = { Text(stringResource(R.string.login_forget_server_body, server.label)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        forgetCandidate = null
                        onForgetServer(server.id)
                    },
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.login_forget_server_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { forgetCandidate = null },
                    modifier = Modifier.buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Issue #4316: shown whether or not the picker is open.
    uiState.pendingDiscard?.let { pending ->
        AlertDialog(
            onDismissRequest = onCancelDiscardUnsent,
            title = { Text(stringResource(R.string.settings_servers_switch_title)) },
            text = {
                Text(
                    pluralStringResource(
                        R.plurals.settings_servers_switch_body,
                        pending.count,
                        pending.count,
                        pending.serverLabel
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirmDiscardUnsent,
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.settings_servers_switch_confirm)) }
            },
            dismissButton = {
                TextButton(
                    onClick = onCancelDiscardUnsent,
                    modifier = Modifier.buttonFocusRing()
                ) { Text(stringResource(R.string.action_cancel)) }
            }
        )
    }

    if (pickerOpen) {
        ServerPickerContent(
            uiState = uiState,
            localModeEnabled = localModeEnabled,
            addingServer = addingServer,
            addServerUrl = addServerUrl,
            addServerInvalid = addServerInvalid,
            onAddServerUrlChange = {
                addServerUrl = it
                addServerInvalid = false
            },
            onAddServerBack = {
                addingServer = false
                addServerUrl = ""
                addServerInvalid = false
            },
            onAddServerConfirm = {
                val trimmed = addServerUrl.trim().trimEnd('/')
                if (!Validators.isValidServerUrl(trimmed)) {
                    addServerInvalid = true
                } else {
                    onAddServer()
                    onServerUrlChange(trimmed)
                    closePicker()
                }
            },
            onSelectServer = { id ->
                onSelectServer(id)
                closePicker()
            },
            onUseLocalOnly = {
                onUseLocalOnly()
                closePicker()
            },
            onStartAddServer = {
                addingServer = true
                addServerUrl = ""
                addServerInvalid = false
            },
            onForgetServer = { forgetCandidate = it },
            onBack = {
                if (addingServer) {
                    addingServer = false
                    addServerUrl = ""
                    addServerInvalid = false
                } else {
                    pickerOpen = false
                }
            },
            modifier = modifier
        )
    } else {
        Scaffold(
            modifier = modifier,
            // #203: Toast is announced inconsistently by TalkBack and can't be
            // re-read — an assertive live region on the SnackbarHost makes sure
            // both this screen's own errors and the injected oidcError below are
            // actually spoken when they appear.
            snackbarHost = {
                SnackbarHost(
                    snackbarHostState,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }
                )
            }
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                val scrollState = rememberScrollState()
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        // #3219 (WCAG 2.2 SC 2.4.11): shrink the scrollable column by
                        // the IME so a field focused with Tab is scrolled into the
                        // visible area instead of staying behind the keyboard.
                        .imePadding()
                        .padding(24.dp)
                        .verticalScroll(scrollState),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    BrandLogo(modifier = Modifier.size(96.dp))
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLarge
                    )

                    if (uiState.twoFactorStep) {
                        TwoFactorLoginStep(
                            code = twoFactorCode,
                            onCodeChange = { twoFactorCode = it },
                            onTwoFactorSubmit = { onTwoFactorSubmit(twoFactorCode) },
                            onBackToCredentials = onBackToCredentials,
                            isLoading = uiState.isLoading,
                            prompt = uiState.twoFactorPrompt,
                            passkeyIssue = uiState.passkeyIssue,
                            onUsePasskey = onUsePasskey
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.login_connect_to_server),
                            style = MaterialTheme.typography.bodyLarge
                        )

                        LoginServerRow(
                            activeRemote = uiState.servers.firstOrNull { it.active },
                            localProfileActive = uiState.localProfileActive,
                            onClick = {
                                pickerOpen = true
                                addingServer = false
                                addServerUrl = ""
                                addServerInvalid = false
                            }
                        )

                        val passwordShape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                        val tokenShape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = uiState.mode == LoginMode.PASSWORD,
                                onClick = { onModeChange(LoginMode.PASSWORD) },
                                shape = passwordShape,
                                modifier = Modifier.focusRing(
                                    passwordShape,
                                    FocusRingPlacement.Inside
                                )
                            ) { Text(stringResource(R.string.login_mode_password)) }
                            SegmentedButton(
                                selected = uiState.mode == LoginMode.API_TOKEN,
                                onClick = { onModeChange(LoginMode.API_TOKEN) },
                                shape = tokenShape,
                                modifier = Modifier.focusRing(tokenShape, FocusRingPlacement.Inside)
                            ) { Text(stringResource(R.string.login_api_token)) }
                        }

                        if (uiState.mode == LoginMode.PASSWORD) {
                            // The field accepts either a username or an email, so offer
                            // both content types — a password manager matches whichever
                            // it has saved for this site.
                            AutofillOutlinedTextField(
                                value = identifier,
                                onValueChange = { identifier = it },
                                label = stringResource(R.string.login_username_or_email),
                                contentType = ContentType.Username + ContentType.EmailAddress
                            )
                            AutofillOutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = stringResource(R.string.login_mode_password),
                                contentType = ContentType.Password,
                                visualTransformation = PasswordVisualTransformation()
                            )
                        } else {
                            ThemedOutlinedTextField(
                                value = apiToken,
                                onValueChange = { apiToken = it },
                                label = { Text(stringResource(R.string.login_api_token)) },
                                placeholder = {
                                    Text(
                                        stringResource(R.string.login_api_token_hint)
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        if (uiState.isLoading) {
                            // #203: no Button is present in this branch, so the
                            // stateDescription-on-a-Button pattern used elsewhere doesn't
                            // apply here — the spinner itself needs the name.
                            val savingLabel = stringResource(R.string.a11y_state_saving)
                            CircularProgressIndicator(
                                modifier = Modifier.semantics { contentDescription = savingLabel }
                            )
                        } else {
                            Button(
                                onClick = {
                                    onSubmit(serverUrl, identifier, password, apiToken)
                                },
                                modifier = Modifier.fillMaxWidth().buttonFocusRing()
                            ) {
                                Text(stringResource(R.string.login_sign_in))
                            }
                        }

                        // Discussion #2355: passwordless passkey sign-in from the
                        // credentials step. The server/device gate is re-checked when
                        // tapped, so this is intentionally an additive action beside the
                        // password form rather than a replacement.
                        if (uiState.passkeyAvailable && uiState.mode == LoginMode.PASSWORD) {
                            OutlinedButton(
                                onClick = onUsePasswordlessPasskey,
                                enabled = serverUrl.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().buttonFocusRing()
                            ) {
                                Text(stringResource(R.string.login_sign_in_with_passkey))
                            }
                        }

                        if (uiState.biometricAvailable && uiState.mode == LoginMode.PASSWORD) {
                            OutlinedButton(
                                onClick = onUseBiometric,
                                enabled = serverUrl.isNotBlank(),
                                modifier = Modifier.fillMaxWidth().buttonFocusRing()
                            ) {
                                BiometricActionIcons()
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.login_sign_in_with_biometrics))
                            }
                        }

                        // #1760: a disabled button says what enables it — visible helper
                        // text under it and the same sentence as its TalkBack state.
                        // #3747: a non-blank URL is not enough; the server's OIDC config
                        // must advertise SSO.
                        val hasServerUrl = serverUrl.isNotBlank()
                        val ssoEnabled = hasServerUrl && uiState.ssoEnabled
                        val ssoHint = stringResource(
                            if (hasServerUrl) {
                                R.string.login_sso_not_configured_hint
                            } else {
                                R.string.login_sso_disabled_hint
                            }
                        )
                        TextButton(
                            onClick = { onSignInWithSso(serverUrl) },
                            enabled = ssoEnabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics { if (!ssoEnabled) stateDescription = ssoHint }.buttonFocusRing()
                        ) {
                            Text(stringResource(R.string.login_sso))
                        }
                        if (!ssoEnabled) {
                            Text(
                                text = ssoHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().testTag("sso-disabled-hint")
                            )
                        }

                        // M26: account creation + password reset live on the same screen
                        // as sign-in on web (LoginPage.tsx links both), so Android keeps
                        // them together here too.
                        TextButton(
                            onClick = onRegisterClick,
                            modifier = Modifier.fillMaxWidth().buttonFocusRing()
                        ) {
                            Text(stringResource(R.string.login_no_account))
                        }
                        TextButton(
                            onClick = onForgotPasswordClick,
                            modifier = Modifier.fillMaxWidth().buttonFocusRing()
                        ) {
                            Text(stringResource(R.string.login_forgot_password))
                        }
                    }

                    val errorMessage = uiState.errorRes?.let {
                        stringResource(
                            it
                        )
                    } ?: uiState.error?.localizedMessage()
                    errorMessage?.let { message ->
                        LaunchedEffect(message) {
                            snackbarHostState.showErrorSnackbar(message)
                            currentOnErrorShown.value()
                        }
                    }

                    // #203: the OIDC native-return failure, injected from MainActivity
                    // — was a Toast, now shares this screen's own SnackbarHostState.
                    oidcError?.let { message ->
                        LaunchedEffect(message) {
                            snackbarHostState.showErrorSnackbar(message)
                            currentOnOidcErrorShown.value()
                        }
                    }
                }
                if (scrollState.canScrollForward) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(24.dp)
                            .testTag("login_scroll_cue")
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, MaterialTheme.colorScheme.background)
                                )
                            )
                    )
                }
            }
        }
    }
}

/**
 * Issue #3866: the signed-in/drilled-in server field on the login screen. It is
 * a read-only row showing the active profile (or the picker's prompt when none
 * is chosen); tapping the whole row opens the server picker.
 */
@Composable
private fun LoginServerRow(
    activeRemote: RememberedServer?,
    localProfileActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            // Before clip, which would cut the ring off, and before clickable, or it never draws.
            .focusRing(shape)
            .clip(shape)
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), shape)
            .testTag("login_server_row")
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.login_server),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                when {
                    activeRemote != null -> {
                        Text(
                            text = activeRemote.label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activeRemote.host != activeRemote.label) {
                            Text(
                                text = activeRemote.host,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    localProfileActive -> {
                        Text(
                            text = stringResource(R.string.login_this_device),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }

                    else -> {
                        Text(
                            text = stringResource(R.string.login_choose_server),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Issue #3866: the full-screen server picker reached from [LoginServerRow].
 * Lists remembered Remote profiles (with the active one marked selected and a
 * separate confirmed Forget action), the Local profile when the build enables
 * it, and Add a server which opens the URL entry.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServerPickerContent(
    uiState: LoginUiState,
    localModeEnabled: Boolean,
    addingServer: Boolean,
    addServerUrl: String,
    addServerInvalid: Boolean,
    onAddServerUrlChange: (String) -> Unit,
    onAddServerBack: () -> Unit,
    onAddServerConfirm: () -> Unit,
    onSelectServer: (String) -> Unit,
    onUseLocalOnly: () -> Unit,
    onStartAddServer: () -> Unit,
    onForgetServer: (RememberedServer) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.testTag("server_picker"),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(
                            if (addingServer) R.string.login_add_server else R.string.login_choose_server
                        ),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    AccessibleIconButton(
                        onClick = { if (addingServer) onAddServerBack() else onBack() }
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                colors = brandTopAppBarColors()
            )
        }
    ) { padding ->
        if (addingServer) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .imePadding()
                    .padding(24.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                ThemedOutlinedTextField(
                    value = addServerUrl,
                    onValueChange = onAddServerUrlChange,
                    label = { Text(stringResource(R.string.login_server_url)) },
                    placeholder = { Text(stringResource(R.string.login_server_url_hint)) },
                    singleLine = true,
                    isError = addServerInvalid,
                    supportingText = if (addServerInvalid) {
                        {
                            Text(
                                stringResource(R.string.login_error_valid_server_url),
                                modifier = Modifier.testTag("add_server_error")
                            )
                        }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().testTag("add_server_url")
                )
                Button(
                    onClick = onAddServerConfirm,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_server_confirm")
                        .buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_add))
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                uiState.servers.forEach { server ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PickerOptionRow(
                            label = server.label,
                            host = server.host.takeIf { it != server.label },
                            selected = server.active,
                            testTag = "remembered_server_${server.id}",
                            onClick = { onSelectServer(server.id) },
                            modifier = Modifier.weight(1f)
                        )
                        val forgetLabel = stringResource(
                            R.string.login_forget_server,
                            server.label
                        )
                        TextButton(
                            onClick = { onForgetServer(server) },
                            modifier = Modifier
                                .testTag("forget_server_${server.id}")
                                .semantics { contentDescription = forgetLabel }
                                .buttonFocusRing()
                        ) {
                            Text(stringResource(R.string.login_forget_server_confirm))
                        }
                    }
                }
                if (localModeEnabled) {
                    PickerOptionRow(
                        label = stringResource(R.string.login_this_device_only),
                        host = null,
                        selected = uiState.localProfileActive,
                        testTag = "local_server_row",
                        onClick = onUseLocalOnly
                    )
                }
                PickerOptionRow(
                    label = stringResource(R.string.login_add_server),
                    host = null,
                    selected = null,
                    testTag = "add_server",
                    onClick = onStartAddServer
                )
            }
        }
    }
}

@Composable
private fun PickerOptionRow(
    label: String,
    host: String?,
    selected: Boolean?,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            // Before clip, which would cut the ring off, and before clickable, or it never draws.
            .focusRing(shape)
            .clip(shape)
            .testTag(testTag)
            .then(
                if (selected != null) {
                    Modifier.semantics { this.selected = selected }
                } else {
                    Modifier
                }
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected == true) FontWeight.Medium else FontWeight.Normal
            )
            if (!host.isNullOrBlank()) {
                Text(
                    text = host,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (selected == true) {
            Icon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary
            )
        }
    }
}

/**
 * N8 (#814): step 2 of a two-factor login — a single code field (6-digit TOTP
 * or a XXXXX-XXXXX-XXXXX recovery code). Deliberately NOT a numeric-only
 * keyboard: recovery codes are alphanumeric and must be typeable, not just
 * pastable (the field stays paste-friendly for TOTP entry).
 */
@Composable
private fun TwoFactorLoginStep(
    code: String,
    onCodeChange: (String) -> Unit,
    onTwoFactorSubmit: () -> Unit,
    onBackToCredentials: () -> Unit,
    isLoading: Boolean,
    prompt: SecondFactorPrompt = SecondFactorPrompt.STANDARD,
    passkeyIssue: PasskeyIssue? = null,
    onUsePasskey: () -> Unit = {}
) {
    Column {
        Text(
            text = stringResource(R.string.login_two_factor_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() }
        )
        // Issue #1293 (ADR 0034 Decision 4): a passkey-only account on a build/server
        // that cannot run the ceremony is steered to a recovery code; the same code
        // field stays (it accepts a recovery code), so the path is always reachable.
        val recoveryOnly = prompt == SecondFactorPrompt.RECOVERY_CODE_ONLY ||
            prompt == SecondFactorPrompt.PASSKEY_OR_RECOVERY_CODE
        val descriptionRes = when (prompt) {
            SecondFactorPrompt.RECOVERY_CODE_ONLY -> when (passkeyIssue) {
                PasskeyIssue.NOT_ASSOCIATED -> R.string.login_two_factor_passkey_not_associated_only_description
                PasskeyIssue.NO_PROVIDER -> R.string.login_two_factor_passkey_no_provider_only_description
                null -> R.string.login_two_factor_passkey_only_description
            }

            SecondFactorPrompt.PASSKEY_OR_RECOVERY_CODE -> R.string.login_two_factor_passkey_or_recovery_description

            else -> R.string.login_two_factor_description
        }
        Text(
            text = stringResource(descriptionRes),
            style = MaterialTheme.typography.bodyLarge
        )
        if (prompt == SecondFactorPrompt.CODE_WITH_PASSKEY_NOTE) {
            Text(
                text = stringResource(
                    when (passkeyIssue) {
                        PasskeyIssue.NOT_ASSOCIATED -> R.string.login_two_factor_passkey_not_associated_note
                        PasskeyIssue.NO_PROVIDER -> R.string.login_two_factor_passkey_no_provider_note
                        null -> R.string.login_two_factor_passkey_unavailable_note
                    }
                ),
                style = MaterialTheme.typography.bodyMedium
            )
        }
        // Issue #1293: the passkey action sits ABOVE the code field but never replaces it.
        if (prompt.offersPasskey) {
            Button(
                onClick = onUsePasskey,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth().buttonFocusRing()
            ) {
                Text(stringResource(R.string.login_two_factor_use_passkey))
            }
        }
        ThemedOutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            label = {
                Text(
                    stringResource(
                        if (recoveryOnly) R.string.login_two_factor_recovery_code_label else R.string.login_two_factor_code_label
                    )
                )
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            modifier = Modifier.fillMaxWidth()
        )
        if (isLoading) {
            val savingLabel = stringResource(R.string.a11y_state_saving)
            CircularProgressIndicator(
                modifier = Modifier.semantics { contentDescription = savingLabel }
            )
        } else {
            Button(
                onClick = onTwoFactorSubmit,
                enabled = code.isNotBlank(),
                modifier = Modifier.fillMaxWidth().buttonFocusRing()
            ) {
                Text(stringResource(R.string.login_sign_in))
            }
            TextButton(
                onClick = onBackToCredentials,
                enabled = !isLoading,
                modifier = Modifier.fillMaxWidth().buttonFocusRing()
            ) {
                Text(stringResource(R.string.login_two_factor_back))
            }
        }
    }
}
