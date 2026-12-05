package com.mycorrhizal.crm.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription

/**
 * Exposes an import flow's current position to assistive technology (WCAG 3.0
 * draft 2.7.2 Current step indicated, issue #3239). Compose has no MUI-style
 * stepper here, so the number of steps and the active one are announced as the
 * content's state instead. No visual change.
 */
@Composable
fun Modifier.importStepSemantics(currentIndex: Int, total: Int): Modifier {
    if (currentIndex !in 0 until total) return this
    val description = stringResource(R.string.cd_import_step, currentIndex + 1, total)
    return semantics { stateDescription = description }
}
