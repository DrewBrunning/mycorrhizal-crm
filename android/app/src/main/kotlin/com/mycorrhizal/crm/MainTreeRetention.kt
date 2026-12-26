package com.mycorrhizal.crm

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner

/**
 * Issue #4040: keeps the main tree's navigation state while another root surface (the lock
 * screen) replaces it, without composing any of it there. While [shown] is false, [content]
 * leaves the composition; its saved state (the NavController's back stack included) is held
 * here and restored when it returns, and the ViewModels stay in [retention]'s stores.
 *
 * [sessionEnded] discards all of it, as does a server switch while the tree is not shown.
 */
@Composable
internal fun RetainedMainTree(
    shown: Boolean,
    sessionEnded: Boolean,
    retention: ActiveProfileViewModel,
    content: @Composable () -> Unit
) {
    val holder = rememberSaveableStateHolder()
    val generation = retention.generation
    if (sessionEnded) {
        LaunchedEffect(retention) { retention.discardMainTree() }
    }
    LaunchedEffect(generation) { repeat(generation, holder::removeState) }
    if (shown) {
        holder.SaveableStateProvider(generation) {
            DisposableEffect(retention) {
                retention.onMainTreeShown(true)
                onDispose { retention.onMainTreeShown(false) }
            }
            content()
        }
    }
}

/** Gives a NavHost in [content] its ViewModels from [store], so that they can be discarded. */
@Composable
internal fun WithViewModelStore(store: ViewModelStore, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalViewModelStoreOwner provides rememberProfileScopedOwner(store),
        content = content
    )
}
