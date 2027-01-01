package com.mycorrhizal.crm.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Whether times render 24-hour, resolved once at the app root from
 * [com.mycorrhizal.crm.model.util.TimeFormatPreference] and the device's
 * 12/24-hour setting (the account's `auto|12h|24h` `time_format` wins over the
 * device, issue #4442). Read it with `LocalIs24Hour.current`;
 * defaults to 24-hour in previews and tests.
 */
val LocalIs24Hour = staticCompositionLocalOf { true }
