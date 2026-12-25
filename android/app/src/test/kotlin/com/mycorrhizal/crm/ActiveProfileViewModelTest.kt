package com.mycorrhizal.crm

import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Issue #4031: what the nav tree watches for a server switch. */
class ActiveProfileViewModelTest {

    @Test
    fun `emits the active profile's id, or null without one`() = runTest {
        val profile = ServerProfile("a", ServerProfileKind.Remote("https://a.example"), "A")
        val sessionManager = mockk<SessionManager> {
            every { observeActiveProfile() } returns flowOf(null, profile)
        }

        assertEquals(listOf(null, "a"), ActiveProfileViewModel(sessionManager).profileIds.toList())
    }
}
