package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.testing.MainDispatcherRule
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

class UnsentViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val unsent = FakeUnsentRepository(
        unsentNote("old", ann, date = "2026-01-01T00:00:00Z"),
        unsentNote("new", date = "2026-02-01T00:00:00Z")
    )
    private val recovery = FakeRecoveryRepository(lostNote("l", ann, seen = false))

    private fun test(body: suspend kotlinx.coroutines.test.TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    private fun model() = UnsentViewModel(unsent, recovery, FakeHeldRepository())

    private suspend fun UnsentViewModel.loaded() = state.filterNotNull().first()

    @Test
    fun `it lists the unsent items and the losses`() = test {
        val state = model().loaded()

        assertEquals(listOf("old", "new"), state.items.map { it.localId })
        assertEquals(listOf("l"), state.losses.entries.map { it.id })
        assertEquals(true, state.available)
    }

    @Test
    fun `changes go to the repository`() = test {
        val model = model()

        model.markSeen()
        model.remove("l")
        model.removeAll()
        model.retryOpen()
        model.deleteUnreadable()
        advanceUntilIdle()

        assertEquals(
            listOf("markSeen", "remove:l", "removeAll", "retryOpen", "deleteUnreadable"),
            recovery.calls
        )
    }

    @Test
    fun `a delete that fails leaves the screen saying unavailable`() = test {
        recovery.available.value = false
        recovery.deleteFails = true
        val model = model()

        model.deleteUnreadable()
        advanceUntilIdle()

        assertFalse(model.loaded().available)
    }
}
