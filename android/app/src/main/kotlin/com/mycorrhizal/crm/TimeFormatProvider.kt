package com.mycorrhizal.crm

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import com.mycorrhizal.crm.model.util.TimeFormatPreference
import com.mycorrhizal.crm.ui.LocalIs24Hour

/** Provides [LocalIs24Hour] for the account's `time_format` token [timeFormat] (issue #4442). */
@Composable
internal fun ProvideTimeFormat(timeFormat: String?, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalIs24Hour provides TimeFormatPreference.fromToken(timeFormat).is24Hour(
            DateFormat.is24HourFormat(LocalContext.current)
        ),
        content = content
    )
}
