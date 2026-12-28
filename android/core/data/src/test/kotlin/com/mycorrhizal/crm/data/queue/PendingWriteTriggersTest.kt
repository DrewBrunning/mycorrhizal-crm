package com.mycorrhizal.crm.data.queue

import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PendingWriteTriggersTest {

    private val h = QueueEngineHarness()
    private val triggers = PendingWriteTriggers(h.manager, h.sender, h.appScope)

    @After
    fun tearDown() = h.close()

    @Test
    fun `a completed sign-in sends the queue`() = h.run {
        h.manager.init()
        h.insert(pendingWrite())
        triggers.start()
        advanceUntilIdle()
        assertEquals(0, h.sent.size)

        h.signIn()
        advanceUntilIdle()

        assertEquals(1, h.sent.size)
    }

    @Test
    fun `coming to the foreground sends the queue`() = h.run {
        h.signIn()
        h.insert(pendingWrite())

        triggers.onForeground()
        advanceUntilIdle()

        assertEquals(1, h.sent.size)
    }

    @Test
    fun `a pass that fails does not break the next one`() = h.run {
        h.signIn()
        h.insert(pendingWrite())
        io.mockk.coEvery { h.apiClient.getHealth() } throws IllegalStateException("boom")

        triggers.onForeground()
        advanceUntilIdle()
        triggers.onForeground()
        advanceUntilIdle()

        io.mockk.coVerify(exactly = 2) { h.apiClient.getHealth() }
    }
}
