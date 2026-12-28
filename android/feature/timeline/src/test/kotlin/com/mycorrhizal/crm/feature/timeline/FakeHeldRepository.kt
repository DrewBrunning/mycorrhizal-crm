package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.domain.repository.HeldGroup
import com.mycorrhizal.crm.domain.repository.HeldRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

class FakeHeldRepository : HeldRepository {
    val group = MutableStateFlow<HeldGroup?>(null)
    val calls = mutableListOf<String>()

    override fun observeGroup(): Flow<HeldGroup?> = group

    override fun observeQuestion(): Flow<HeldGroup?> = group

    override suspend fun sameServer(group: HeldGroup) {
        calls += "same:${group.oldServerUrl}"
    }

    override suspend fun notTheSame() {
        calls += "notTheSame"
    }

    override suspend fun discardAll(group: HeldGroup) {
        calls += "discardAll:${group.oldServerUrl}"
    }
}
