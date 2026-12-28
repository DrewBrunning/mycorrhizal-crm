package com.mycorrhizal.crm.feature.timeline

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.UnsentItem
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import kotlinx.coroutines.launch

/**
 * ADR 0052: follows the queued items a screen shows. [onChange] gets the ones [keep] accepts;
 * [onItemLeft] then runs once when any of them has left the queue (sent or discarded), so the
 * screen can reload its server list and show the saved entry.
 */
fun ViewModel.observeUnsent(
    repository: UnsentRepository,
    keep: (UnsentItem) -> Boolean,
    onChange: (List<UnsentItem>) -> Unit,
    onItemLeft: () -> Unit
) {
    viewModelScope.launch {
        var shown = emptySet<String>()
        repository.observeItems().collect { all ->
            val items = all.filter(keep)
            val ids = items.mapTo(HashSet()) { it.localId }
            val left = !ids.containsAll(shown)
            shown = ids
            onChange(items)
            if (left) onItemLeft()
        }
    }
}

/** Newest entry date first, then newest creation. */
internal fun List<UnsentItem>.newestFirst(): List<UnsentItem> = sortedWith(
    compareByDescending<UnsentItem> { it.entryDate?.take(ISO_DAY).orEmpty() }
        .thenByDescending { it.createdAt }
)

private const val ISO_DAY = 10
