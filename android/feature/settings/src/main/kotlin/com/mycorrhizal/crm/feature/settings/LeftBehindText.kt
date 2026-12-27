package com.mycorrhizal.crm.feature.settings

import android.icu.text.ListFormatter
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.ui.R

/**
 * Issue #4339: what exists only on this device, as text for the wizard and the delete
 * dialog. Null when there is nothing to say. An unknown attachment count (including no
 * record at all) adds [unknownRes], so silence never reads as "everything moved".
 */
@Composable
internal fun leftBehindText(
    leftBehind: LeftBehind?,
    @StringRes countsRes: Int,
    @StringRes unknownRes: Int
): String? {
    val counts = listOf(
        R.plurals.left_behind_attachments to leftBehind?.attachments,
        R.plurals.left_behind_photos to leftBehind?.photos,
        R.plurals.left_behind_images to leftBehind?.images
    ).mapNotNull { (plural, count) ->
        count?.takeIf { it > 0 }?.let { pluralStringResource(plural, it, it) }
    }
    val locale = LocalConfiguration.current.locales[0]
    val lines = listOfNotNull(
        counts.takeIf { it.isNotEmpty() }
            ?.let { stringResource(countsRes, ListFormatter.getInstance(locale).format(it)) },
        stringResource(unknownRes).takeIf { leftBehind?.attachments == null }
    )
    return lines.joinToString("\n").ifEmpty { null }
}
