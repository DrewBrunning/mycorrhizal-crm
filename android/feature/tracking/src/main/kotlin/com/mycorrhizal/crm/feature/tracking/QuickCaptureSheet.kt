package com.mycorrhizal.crm.feature.tracking

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.AppCard
import com.mycorrhizal.crm.ui.components.ThemedOutlinedTextField
import com.mycorrhizal.crm.ui.components.buttonFocusRing
import com.mycorrhizal.crm.ui.components.focusRing
import com.mycorrhizal.crm.ui.components.localizedMessage

/**
 * M5 §6.5 (issue #151): the in-overlay quick-capture form. Rendered inside the
 * SYSTEM_ALERT_WINDOW overlay (no ViewModelStoreOwner, no Scaffold), so it is
 * a plain Card bound to a [QuickCaptureFormState]. Saving goes through the
 * offline queue (ADR 0052): an interaction is logged without leaving the call
 * screen, and kept on the phone when the server cannot be reached. [resolving] is true while the caller's number is being matched to a
 * contact.
 *
 * [onFirstInteraction] is #201 (WCAG 2.2.1 Timing Adjustable): the overlay
 * auto-dismisses on a timer, and once the user has engaged the form (typed in
 * any field — which [QuickCaptureFormState] reports — or simply focused one,
 * which a TalkBack/switch-access user does when swiping through) the timer
 * must be cancelled. Detected on the content [Column] via [onFocusChanged] so
 * every field and button inside counts; focus leaving the sheet never matters
 * because the callback only removes the timeout and is idempotent.
 */
@Composable
fun QuickCaptureSheet(
    state: QuickCaptureFormState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onFirstInteraction: () -> Unit = {},
    resolving: Boolean = false
) {
    val currentOnDismiss = rememberUpdatedState(onDismiss)
    if (state.saved) {
        // The application context: the toast outlives the dismissed sheet.
        val appContext = LocalContext.current.applicationContext
        val queuedMessage = stringResource(R.string.unsent_saved_on_phone)
        LaunchedEffect(Unit) {
            if (state.queued) {
                Toast.makeText(appContext, queuedMessage, Toast.LENGTH_LONG).show()
            }
            currentOnDismiss.value()
        }
    }

    // #207: a failed save previously reported its reason as a loose Text
    // below the note field — two controls away from the title field it was
    // actually about, silent (no live region), and never moved focus. Moving
    // focus to the title field on error is worth doing on its own merits: the
    // overlay auto-dismisses after 30s (tracked separately, #201), so making
    // the user hunt for the problem is expensive.
    val titleFocusRequester = remember { FocusRequester() }
    val queueFullMessage = stringResource(R.string.unsent_queue_full)
    val errorMessage = state.titleError
        ?: queueFullMessage.takeIf { state.queueFull }
        ?: state.error?.localizedMessage()
    LaunchedEffect(state.error, state.titleError, state.queueFull) {
        if (state.hasError) titleFocusRequester.requestFocus()
    }

    AppCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .onFocusChanged { focus -> if (focus.hasFocus) onFirstInteraction() },
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.quick_capture_sheet_title),
                    style = MaterialTheme.typography.titleMedium
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.focusRing(shape = CircleShape)
                ) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.action_cancel)
                    )
                }
            }

            Text(
                text = when {
                    resolving -> stringResource(R.string.quick_capture_resolving)

                    state.prefill.contactName != null ->
                        stringResource(
                            R.string.quick_capture_with_contact,
                            state.prefill.contactName
                        )

                    state.prefill.manual -> stringResource(R.string.quick_capture_no_contact)

                    else -> stringResource(R.string.quick_capture_unknown)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // #207: isError + supportingText give the field the platform's own
            // error affordances (visual treatment, not colour alone), and
            // semantics { error(...) } is what makes TalkBack say "invalid
            // entry" with the reason — none of that came from the old loose
            // Text below the note field.
            ThemedOutlinedTextField(
                value = state.title,
                onValueChange = state::onTitleChange,
                label = { Text(stringResource(R.string.quick_capture_title_label)) },
                singleLine = true,
                enabled = !state.isSaving,
                isError = state.hasError,
                supportingText = errorMessage?.let { message -> { Text(message) } },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(titleFocusRequester)
                    .semantics { errorMessage?.let { error(it) } }
            )
            ThemedOutlinedTextField(
                value = state.type,
                onValueChange = state::onTypeChange,
                label = { Text(stringResource(R.string.quick_capture_type_label)) },
                singleLine = true,
                enabled = !state.isSaving,
                modifier = Modifier.fillMaxWidth()
            )
            ThemedOutlinedTextField(
                value = state.description,
                onValueChange = state::onDescriptionChange,
                label = { Text(stringResource(R.string.quick_capture_note_label)) },
                minLines = 2,
                enabled = !state.isSaving,
                modifier = Modifier.fillMaxWidth()
            )

            val savingLabel = stringResource(R.string.a11y_state_saving)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onDismiss,
                    enabled = !state.isSaving,
                    modifier = Modifier.weight(1f).buttonFocusRing()
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Button(
                    onClick = state::save,
                    enabled = !state.isSaving,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { if (state.isSaving) stateDescription = savingLabel }.buttonFocusRing()
                ) {
                    if (state.isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.padding(end = 8.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    Text(stringResource(R.string.action_save))
                }
            }
        }
    }
}
