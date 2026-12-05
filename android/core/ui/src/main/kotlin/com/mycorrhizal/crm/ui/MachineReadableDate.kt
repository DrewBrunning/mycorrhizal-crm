package com.mycorrhizal.crm.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * Adds the ISO 8601 value of a displayed date to its accessible name (WCAG 3.0
 * draft 2.2.2 Numerical metadata available, issue #3235). Android has no
 * `<time>` element, so the machine-readable value is the raw ISO string that
 * TalkBack reads after the user's formatted date. No visual change.
 */
@Composable
fun Modifier.machineReadableDate(iso: String?, visibleText: String): Modifier {
    if (iso.isNullOrBlank() || visibleText.isBlank()) return this
    val description = stringResource(R.string.cd_machine_readable_date, visibleText, iso)
    return semantics { contentDescription = description }
}
