package com.mycorrhizal.crm.feature.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.focusRing
import java.net.ConnectException
import java.net.UnknownHostException

/** The host was not found or refused the connection, so nothing was sent. */
internal fun ApiError.neverSent(): Boolean =
    this is ApiError.Network && (cause is UnknownHostException || cause is ConnectException)

/**
 * Whether the server may have acted on a write that failed like this. A refusal, or no
 * connection at all, proves that it changed nothing; anything else does not.
 */
internal fun ApiError.mayHaveBeenApplied(): Boolean =
    this !is ApiError.Client && this !is ApiError.ArchivedProfile && !neverSent()

/**
 * Warns that a secret may have been issued without being shown (issue #4039). A dialog, so it
 * is seen whether the list behind it is empty, loading or filled.
 */
@Composable
internal fun LostAnswerDialog(message: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_lost_answer_title)) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.focusRing()) {
                Text(stringResource(R.string.settings_lost_answer_ok))
            }
        }
    )
}
