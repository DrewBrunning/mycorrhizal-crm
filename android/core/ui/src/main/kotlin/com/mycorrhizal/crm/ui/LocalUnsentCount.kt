package com.mycorrhizal.crm.ui

import androidx.compose.runtime.compositionLocalOf

/**
 * ADR 0052: unsent notes and activities plus losses not yet seen, provided at the app root so the
 * drawer and the rail can badge the Data destination. A count only, never content.
 */
val LocalUnsentCount = compositionLocalOf { 0 }
