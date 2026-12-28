package com.mycorrhizal.crm.feature.timeline

import com.mycorrhizal.crm.testing.MainDispatcherRule
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class UnsentSheetViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(StandardTestDispatcher())

    private val repository = FakeUnsentRepository()

    @Test
    fun `an action that ends after another sheet opened does not close that sheet`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val model = UnsentSheetViewModel(repository)
            model.open("a", needsReview = false)
            model.tryAgain("a")

            model.open("b", needsReview = false)
            advanceUntilIdle()

            assertNull(model.state.value.result)
            assertEquals(listOf("tryAgain:a"), repository.calls)
        }

    @Test
    fun `a second tap while an action runs does nothing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val model = UnsentSheetViewModel(repository)
            model.open("a", needsReview = false)

            model.discard("a")
            model.discard("a")
            advanceUntilIdle()

            assertEquals(listOf("discard:a"), repository.calls)
            assertEquals(UnsentSheetResult.DONE, model.state.value.result)
        }
}
