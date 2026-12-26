package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Bottom inset that keeps the last row of a [BrandFab]-bearing list scrollable
 * clear of the FAB: the 56dp button, its 16dp margin, and 16dp of breathing
 * room. Scaffold already supplies the navigation-bar inset, so this is
 * additive to the content padding rather than a replacement for it.
 */
val FabListBottomPadding = 88.dp

/** Convenience contentPadding for a list whose FAB floats over its rows. */
val FabListContentPadding = PaddingValues(bottom = FabListBottomPadding)

/**
 * #3218 (WCAG 2.2 SC 2.4.11 Focus Not Obscured): the contentPadding above only
 * lets the *last* row scroll clear of the FAB when the list is dragged to its
 * end. Keyboard focus landing on a control in a row that is still underneath the
 * FAB does not scroll at all, so the focused control stays hidden. Apply this to
 * a row's trailing focusable controls: when the control gains focus it asks its
 * scrollable ancestors to reveal it plus [FabListBottomPadding] below it, which
 * is exactly the strip the FAB occupies.
 */
// composed is deliberate: the modifier needs per-instance remembered focus/size state and a
// BringIntoViewRequester, and it is applied to a handful of row controls, not hot paths.
@Suppress("ModifierComposed")
fun Modifier.keepClearOfFabOnFocus(): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var focused by remember { mutableStateOf(false) }
    val clearancePx = with(LocalDensity.current) { FabListBottomPadding.toPx() }
    LaunchedEffect(focused, size) {
        if (focused) {
            requester.bringIntoView(Rect(0f, 0f, size.width.toFloat(), size.height + clearancePx))
        }
    }
    this
        .onSizeChanged { size = it }
        .onFocusEvent { focused = it.hasFocus }
        .bringIntoViewRequester(requester)
}

/**
 * Brand FAB: a circular button in the mycelium green with a light (bone)
 * icon — the tappable "create" affordance across the app, matching the web's
 * contained-action color. M3's default FAB is `primaryContainer` (parchment)
 * with dark content, which reads as non-tappable here.
 */
@Composable
fun BrandFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    FloatingActionButton(
        onClick = { if (enabled) onClick() },
        modifier = modifier
            .semantics { if (!enabled) disabled() }
            .focusRing(CircleShape),
        containerColor = if (enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (enabled) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        shape = CircleShape,
        elevation = if (enabled) {
            FloatingActionButtonDefaults.elevation(
                defaultElevation = 4.dp,
                pressedElevation = 8.dp
            )
        } else {
            FloatingActionButtonDefaults.elevation(
                defaultElevation = 0.dp,
                pressedElevation = 0.dp
            )
        }
    ) {
        content()
    }
}
