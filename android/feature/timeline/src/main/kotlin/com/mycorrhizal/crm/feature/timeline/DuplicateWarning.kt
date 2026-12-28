package com.mycorrhizal.crm.feature.timeline

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.mycorrhizal.crm.ui.R

/** ADR 0052: shown on a form that may save something a second time. */
@Composable
internal fun DuplicateWarning(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.recovery_duplicate_warning),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = modifier
            .testTag("recovery-duplicate-warning")
            .semantics { liveRegion = LiveRegionMode.Polite }
    )
}
