package com.mycorrhizal.crm.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * True when the session was signed in with an API token (`SessionState.isApiToken`), provided at the
 * app root. The server refuses its credential routes to such a session (issue #4449).
 */
val LocalIsApiTokenSession = staticCompositionLocalOf { false }
