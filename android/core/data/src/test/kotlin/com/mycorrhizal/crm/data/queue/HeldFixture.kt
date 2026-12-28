package com.mycorrhizal.crm.data.queue

import com.mycorrhizal.crm.data.session.FakeSessionPrefsStorage
import com.mycorrhizal.crm.data.session.FakeTokenStorage
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.repository.HeldInteractions
import com.mycorrhizal.crm.domain.repository.HeldRows
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** The held calls and texts of issue #4316, as the session manager publishes them. */
internal class FakeHeldOutbox {
    val rows = mutableListOf<HeldRows>()
    val calls = mutableListOf<String>()
}

/**
 * [HeldRepositoryImpl] over the harness's real session manager, with the held calls and texts
 * faked at the [SessionManager] boundary.
 */
internal class HeldFixture(private val h: QueueEngineHarness, private val outbox: FakeHeldOutbox) {
    private val interactions = MutableStateFlow<HeldInteractions?>(null)

    private fun publish() {
        interactions.update {
            outbox.rows.firstOrNull()?.let {
                HeldInteractions(it.count, it.serverUrl, QueueEngineHarness.URL)
            }
        }
    }

    private val session = object : SessionManager by h.manager {
        override fun observeHeldInteractions() = interactions
        override suspend fun resolveHeldInteractions(sameServer: Boolean) {
            val group = outbox.rows.removeAt(0)
            outbox.calls += "${if (sameServer) "release" else "delete"} ${group.serverUrl}"
            publish()
        }
    }

    val held = HeldRepositoryImpl(session, h.repository)

    suspend fun signIn() {
        h.signIn()
        publish()
    }
}
