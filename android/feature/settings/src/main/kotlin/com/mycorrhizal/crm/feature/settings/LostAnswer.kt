package com.mycorrhizal.crm.feature.settings

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.buttonFocusRing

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
            TextButton(onClick = onDismiss, modifier = Modifier.buttonFocusRing()) {
                Text(stringResource(R.string.settings_lost_answer_ok))
            }
        }
    )
}
