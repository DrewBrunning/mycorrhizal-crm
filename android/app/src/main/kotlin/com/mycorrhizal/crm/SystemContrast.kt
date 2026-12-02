package com.mycorrhizal.crm

import android.annotation.SuppressLint
import android.app.UiModeManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOf

/**
 * #3111: the system contrast level (0 standard, 0.5 medium, 1 high). `UiModeManager.getContrast`
 * exists from Android 14 (API 34); below that the level is always standard.
 */
// NewApi: the API 34 calls are guarded by the injectable [sdk] parameter, which lint cannot see.
@SuppressLint("NewApi")
internal fun systemContrast(context: Context, sdk: Int = Build.VERSION.SDK_INT): Float =
    if (sdk >= 34) context.getSystemService(UiModeManager::class.java).contrast else 0f

/**
 * The current contrast level, then every change. The listener is removed when collection stops,
 * so collecting with `collectAsStateWithLifecycle` unregisters it on stop. Below API 34 it emits
 * a single standard level and registers nothing.
 */
// NewApi: the API 34 calls are guarded by the injectable [sdk] parameter, which lint cannot see.
@SuppressLint("NewApi")
internal fun systemContrastFlow(context: Context, sdk: Int = Build.VERSION.SDK_INT): Flow<Float> {
    if (sdk < 34) return flowOf(0f)
    val manager = context.getSystemService(UiModeManager::class.java)
    return callbackFlow {
        trySend(manager.contrast)
        val listener = UiModeManager.ContrastChangeListener { trySend(it) }
        manager.addContrastChangeListener(context.mainExecutor, listener)
        awaitClose { manager.removeContrastChangeListener(listener) }
    }
}
