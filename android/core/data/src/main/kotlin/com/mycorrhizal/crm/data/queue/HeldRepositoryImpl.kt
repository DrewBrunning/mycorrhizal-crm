package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.HeldRepository
import com.mycorrhizal.crm.domain.repository.UnsentRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

@Singleton
class HeldRepositoryImpl @Inject constructor(
    private val sessionManager: SessionManager,
    private val unsent: UnsentRepository
) : HeldRepository {

    override fun observeGroup(): Flow<HeldGroup?> = combine(
        sessionManager.observeHeldInteractions(),
        unsent.observeHeld()
    ) { calls, notes ->
        when {
            calls != null -> HeldGroup(
                oldServerUrl = calls.oldServerUrl,
                newServerUrl = calls.newServerUrl,
                items = notes?.takeIf { it.oldServerUrl == calls.oldServerUrl }?.items.orEmpty(),
                interactions = calls.count
            )

            notes != null -> HeldGroup(notes.oldServerUrl, notes.newServerUrl, notes.items)

            else -> null
        }
    }.distinctUntilChanged()

    override fun observeQuestion(): Flow<HeldGroup?> = combine(
        observeGroup(),
        sessionManager.observeHeldQuestionDismissed()
    ) { group, dismissed -> group.takeUnless { dismissed } }

    override suspend fun sameServer(group: HeldGroup) {
        // Both kinds or neither, however soon the screen that asked is left.
        withContext(NonCancellable) {
            val oldServerUrl = group.oldServerUrl
            if (oldServerUrl != null && group.items.isNotEmpty()) {
                unsent.releaseHeld(oldServerUrl, group.newServerUrl)
            }
            if (group.interactions > 0) sessionManager.resolveHeldInteractions(true)
        }
    }

    override suspend fun notTheSame() = sessionManager.dismissHeldQuestion()

    override suspend fun discardAll(group: HeldGroup) {
        withContext(NonCancellable) {
            group.items.forEach { unsent.discardHeld(it.localId) }
            if (group.interactions > 0) sessionManager.resolveHeldInteractions(false)
        }
    }
}
