package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.domain.repository.UnsentRepository
import com.mycorrhizal.crm.domain.repository.UnsentState
import com.mycorrhizal.crm.network.ApiError
import kotlinx.coroutines.flow.first

/** Why the server refused the item a save just sent, or null when it did not. */
internal suspend fun UnsentRepository.refusalOf(localId: String): ApiError? = observeItems()
    .first()
    .firstOrNull { it.localId == localId && it.state == UnsentState.FAILED }
    ?.let { it.failure ?: ApiError.Unknown(IllegalStateException("No stored reason")) }
