package com.mycorrhizal.crm.ui.components

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult

/**
 * Shows an error that stays until the user dismisses it (WCAG 3.0 draft 2.5.1
 * Error messages persistent, issue #3238). Material's default short/long
 * durations can hide an error before a screen-reader or low-vision user has
 * read it; success and informational snackbars keep their own durations.
 *
 * The dismiss action gives sighted users the same explicit way out as the web
 * snackbar's close button. A newer snackbar replaces this one.
 */
suspend fun SnackbarHostState.showErrorSnackbar(
    message: String,
    actionLabel: String? = null
): SnackbarResult = showSnackbar(
    message = message,
    actionLabel = actionLabel,
    withDismissAction = true,
    duration = SnackbarDuration.Indefinite
)
