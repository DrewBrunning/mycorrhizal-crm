package com.mycorrhizal.crm.data.queue

import android.database.SQLException
import android.util.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

/**
 * Issue #4417: a query that fails on an open queue emits [fallback] and ends, instead of throwing
 * in the collector. The next subscription, or the next session change, reads again.
 */
internal fun <T> Flow<T>.orOnQueryFailure(fallback: T, tag: String): Flow<T> = catch { e ->
    if (e !is SQLException) throw e
    // The type only: the message could carry queued content.
    Log.e(tag, "Reading unsent items failed: ${e.javaClass.name}")
    emit(fallback)
}
