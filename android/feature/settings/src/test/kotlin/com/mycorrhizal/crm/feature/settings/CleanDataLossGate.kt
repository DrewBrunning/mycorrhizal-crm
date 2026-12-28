package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import io.mockk.coEvery
import io.mockk.mockk

/** A gate with nothing at risk, for screens whose test is about something else. */
internal fun cleanDataLossGate(): DataLossGate = DataLossGate(
    mockk<SessionManager> {
        coEvery { dataAtRisk() } returns DataAtRisk(0, 0, 0)
        coEvery { token() } returns null
    },
    NetworkStatus { false }
)
