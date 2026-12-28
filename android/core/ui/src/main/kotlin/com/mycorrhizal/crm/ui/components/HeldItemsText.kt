package com.mycorrhizal.crm.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.ui.R
import kotlinx.coroutines.delay

const val HELD_ANSWER_DELAY_MS = 600L

/** Issue #4327: what was held, for which address, and where the user is signed in now. */
@Composable
fun heldItemsBody(held: HeldGroup): String {
    val oldServerUrl = held.oldServerUrl
    return if (oldServerUrl == null) {
        pluralStringResource(
            R.plurals.held_items_body_unknown,
            held.count,
            held.count,
            held.newServerUrl
        )
    } else {
        pluralStringResource(
            R.plurals.held_items_body,
            held.count,
            held.count,
            oldServerUrl,
            held.newServerUrl
        )
    }
}

/**
 * One answer per group, and the next group takes answers only after a moment, so a double tap
 * cannot settle a group the user has not read.
 */
@Stable
class AnswerGuard internal constructor(private val current: () -> Any, first: Any) {
    internal var answerable by mutableStateOf<Any?>(first)

    fun answer(action: () -> Unit) {
        if (answerable != current()) return
        answerable = null
        action()
    }
}

@Composable
fun rememberAnswerGuard(question: Any): AnswerGuard {
    val latest = remember { mutableStateOf(question) }
    latest.value = question
    val guard = remember { AnswerGuard({ latest.value }, question) }
    LaunchedEffect(question) {
        if (guard.answerable != question) {
            delay(HELD_ANSWER_DELAY_MS)
            guard.answerable = question
        }
    }
    return guard
}
