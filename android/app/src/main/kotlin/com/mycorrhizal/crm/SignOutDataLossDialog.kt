package com.mycorrhizal.crm

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mycorrhizal.crm.domain.repository.DataLossChoice
import com.mycorrhizal.crm.domain.repository.DataLossPrompt
import com.mycorrhizal.crm.ui.R
import com.mycorrhizal.crm.ui.components.DataLossDialog

/** ADR 0052: the data-loss dialog for the "Log out" buttons outside Settings. */
@Composable
internal fun SignOutDataLossDialog(prompt: DataLossPrompt, onChoice: (DataLossChoice) -> Unit) {
    DataLossDialog(
        prompt = prompt,
        confirmLabel = stringResource(R.string.settings_log_out),
        plainTitle = stringResource(R.string.settings_log_out_title),
        onChoice = onChoice,
        plainBody = stringResource(R.string.settings_log_out_body)
    )
}

/** ADR 0052: the data-loss dialog for "Use on this device only"; never shown with nothing at risk. */
@Composable
internal fun LocalOnlyDataLossDialog(prompt: DataLossPrompt, onChoice: (DataLossChoice) -> Unit) {
    DataLossDialog(
        prompt = prompt,
        confirmLabel = stringResource(R.string.login_use_local_only),
        plainTitle = stringResource(R.string.data_loss_switch_server_title),
        onChoice = onChoice
    )
}
