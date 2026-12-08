package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #830. Mirrors `TagsViewModelTest`'s shape. */
class FieldDefinitionsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<FieldDefinitionRepository>()

    @Test
    fun `load loads definitions`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(
                FieldDefinition(id = "d1", label = "Coffee order"),
                FieldDefinition(id = "d2", label = "T-shirt size")
            )
        )

        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(2, vm.uiState.value.definitions.size)
        assertEquals("Coffee order", vm.uiState.value.definitions[0].label)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `load failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list(includeRetired = true) } returns
            Result.failure(ApiError.Client(500, "boom"))

        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
    }

    @Test
    fun `move swaps adjacent definitions and persists the full order`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(
                FieldDefinition(id = "d1", label = "A", position = 0),
                FieldDefinition(id = "d2", label = "B", position = 1)
            )
        )
        coEvery { repository.reorder(listOf("d2", "d1")) } returns Result.success(
            listOf(
                FieldDefinition(id = "d2", label = "B", position = 0),
                FieldDefinition(id = "d1", label = "A", position = 1)
            )
        )

        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        vm.move("d1", 1)
        advanceUntilIdle()

        assertEquals(listOf("d2", "d1"), vm.uiState.value.definitions.map { it.id })
        assertFalse(vm.uiState.value.isReordering)
        coVerify { repository.reorder(listOf("d2", "d1")) }
    }

    @Test
    fun `move at a list boundary is a no-op`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(FieldDefinition(id = "d1", label = "A"))
        )
        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        vm.move("d1", -1)
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.reorder(any()) }
        assertEquals(listOf("d1"), vm.uiState.value.definitions.map { it.id })
    }

    @Test
    fun `move failure surfaces the error and keeps the order`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(
                FieldDefinition(id = "d1", label = "A", position = 0),
                FieldDefinition(id = "d2", label = "B", position = 1)
            )
        )
        coEvery { repository.reorder(any()) } returns Result.failure(ApiError.Client(400, "boom"))

        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        vm.move("d1", 1)
        advanceUntilIdle()

        assertEquals("boom", vm.uiState.value.error?.message)
        assertEquals(listOf("d1", "d2"), vm.uiState.value.definitions.map { it.id })
    }

    @Test
    fun `a second move call is ignored while one is already in flight`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(
                FieldDefinition(id = "d1", label = "A", position = 0),
                FieldDefinition(id = "d2", label = "B", position = 1)
            )
        )
        val gate = CompletableDeferred<Unit>()
        coEvery { repository.reorder(any()) } coAnswers {
            gate.await()
            Result.success(
                listOf(
                    FieldDefinition(id = "d2", label = "B", position = 0),
                    FieldDefinition(id = "d1", label = "A", position = 1)
                )
            )
        }

        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        vm.move("d1", 1)
        advanceUntilIdle() // isReordering flips true and the coroutine suspends on the gate
        assertTrue(vm.uiState.value.isReordering)

        vm.move("d1", 1) // ignored while the first is in flight

        gate.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { repository.reorder(any()) }
    }

    @Test
    fun `moveBy moves a definition multiple positions and persists the full order`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(
                FieldDefinition(id = "d1", label = "A", position = 0),
                FieldDefinition(id = "d2", label = "B", position = 1),
                FieldDefinition(id = "d3", label = "C", position = 2)
            )
        )
        coEvery { repository.reorder(listOf("d2", "d3", "d1")) } returns Result.success(
            listOf(
                FieldDefinition(id = "d2", label = "B", position = 0),
                FieldDefinition(id = "d3", label = "C", position = 1),
                FieldDefinition(id = "d1", label = "A", position = 2)
            )
        )

        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        vm.moveBy("d1", 2)
        advanceUntilIdle()

        assertEquals(listOf("d2", "d3", "d1"), vm.uiState.value.definitions.map { it.id })
        coVerify { repository.reorder(listOf("d2", "d3", "d1")) }
    }

    @Test
    fun `moveBy past the end clamps to the last position`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(
                FieldDefinition(id = "d1", label = "A"),
                FieldDefinition(id = "d2", label = "B")
            )
        )
        coEvery { repository.reorder(listOf("d2", "d1")) } returns Result.success(
            listOf(
                FieldDefinition(id = "d2", label = "B"),
                FieldDefinition(id = "d1", label = "A")
            )
        )

        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        vm.moveBy("d1", 9)
        advanceUntilIdle()

        assertEquals(listOf("d2", "d1"), vm.uiState.value.definitions.map { it.id })
        coVerify { repository.reorder(listOf("d2", "d1")) }
    }

    @Test
    fun `moveBy at a boundary is a no-op`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(
            listOf(FieldDefinition(id = "d1", label = "A"))
        )
        val vm = FieldDefinitionsViewModel(repository)
        vm.load()
        advanceUntilIdle()

        vm.moveBy("d1", -3)
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.reorder(any()) }
    }

    private val retiredDef = FieldDefinition(
        id = "r1",
        label = "Old field",
        key = "old_field",
        retiredAt = "2026-12-01T00:00:00Z"
    )

    private fun loaded(vararg defs: FieldDefinition) {
        coEvery { repository.list(includeRetired = true) } returns Result.success(defs.toList())
    }

    @Test
    fun `load asks for retired rows and splits them from the active list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(FieldDefinition(id = "a", label = "A"), retiredDef)

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()

            assertEquals(listOf("a"), vm.uiState.value.definitions.map { it.id })
            assertEquals(listOf("r1"), vm.uiState.value.retired.map { it.id })
            coVerify { repository.list(includeRetired = true) }
        }

    @Test
    fun `reorder sends only active ids and keeps the retired section`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(FieldDefinition(id = "a"), FieldDefinition(id = "b"), retiredDef)
            coEvery { repository.reorder(listOf("b", "a")) } returns
                Result.success(listOf(FieldDefinition(id = "b"), FieldDefinition(id = "a")))

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.move("a", 1)
            advanceUntilIdle()

            assertEquals(listOf("b", "a"), vm.uiState.value.definitions.map { it.id })
            assertEquals(listOf("r1"), vm.uiState.value.retired.map { it.id })
        }

    @Test
    fun `restore moves the definition to the end of the active list and announces it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(FieldDefinition(id = "a"), retiredDef)
            coEvery { repository.restore("r1") } returns
                Result.success(retiredDef.copy(retiredAt = null))

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.restore("r1")
            advanceUntilIdle()

            assertEquals(listOf("a", "r1"), vm.uiState.value.definitions.map { it.id })
            assertTrue(vm.uiState.value.retired.isEmpty())
            assertEquals(
                FieldLifecycleNotice.Restored("Old field"),
                vm.uiState.value.notice
            )
            assertNull(vm.uiState.value.busyId)
        }

    @Test
    fun `restore failure keeps the field retired and surfaces the error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(retiredDef)
            coEvery { repository.restore("r1") } returns
                Result.failure(ApiError.Client(500, "boom"))

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.restore("r1")
            advanceUntilIdle()

            assertEquals(listOf("r1"), vm.uiState.value.retired.map { it.id })
            assertEquals("boom", vm.uiState.value.error?.message)
            assertNull(vm.uiState.value.busyId)
        }

    @Test
    fun `purge with the exact key deletes and removes the row`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(retiredDef)
            coEvery { repository.purge("r1", "old_field") } returns Result.success(Unit)

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.purge("r1", "  old_field ")
            advanceUntilIdle()

            assertTrue(vm.uiState.value.retired.isEmpty())
            assertEquals(FieldLifecycleNotice.Purged("Old field"), vm.uiState.value.notice)
            coVerify(exactly = 1) { repository.purge("r1", "old_field") }
        }

    @Test
    fun `purge with a mismatched key never calls the server`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(retiredDef)

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.purge("r1", "OLD_FIELD")
            vm.purge("r1", "")
            advanceUntilIdle()

            assertEquals(listOf("r1"), vm.uiState.value.retired.map { it.id })
            coVerify(exactly = 0) { repository.purge(any(), any()) }
        }

    @Test
    fun `purge of an active definition is refused client-side`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(FieldDefinition(id = "a", key = "a_key"))

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.purge("a", "a_key")
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.purge(any(), any()) }
        }

    @Test
    fun `purge failure keeps the row and surfaces the error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(retiredDef)
            coEvery { repository.purge("r1", "old_field") } returns
                Result.failure(ApiError.Client(409, "conflict"))

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.purge("r1", "old_field")
            advanceUntilIdle()

            assertEquals(listOf("r1"), vm.uiState.value.retired.map { it.id })
            assertEquals(409, (vm.uiState.value.error as ApiError.Client).code)
            assertNull(vm.uiState.value.notice)
        }

    @Test
    fun `a second lifecycle action is ignored while one is in flight`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val other = retiredDef.copy(id = "r2", key = "other")
            loaded(retiredDef, other)
            val gate = CompletableDeferred<Result<FieldDefinition>>()
            coEvery { repository.restore("r1") } coAnswers { gate.await() }

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.restore("r1")
            vm.restore("r2")
            vm.purge("r2", "other")
            advanceUntilIdle()

            assertEquals("r1", vm.uiState.value.busyId)
            coVerify(exactly = 0) { repository.restore("r2") }
            coVerify(exactly = 0) { repository.purge(any(), any()) }
            gate.complete(Result.success(retiredDef.copy(retiredAt = null)))
            advanceUntilIdle()
            assertNull(vm.uiState.value.busyId)
        }

    @Test
    fun `restoring or purging an unknown id is a no-op and notice can be cleared`() =
        runTest(mainDispatcherRule.testDispatcher) {
            loaded(retiredDef)
            coEvery { repository.restore("r1") } returns
                Result.success(retiredDef.copy(retiredAt = null))

            val vm = FieldDefinitionsViewModel(repository)
            vm.load()
            advanceUntilIdle()
            vm.restore("nope")
            vm.purge("nope", "x")
            vm.restore("r1")
            advanceUntilIdle()
            assertTrue(vm.uiState.value.notice != null)
            vm.onNoticeShown()

            assertNull(vm.uiState.value.notice)
            coVerify(exactly = 0) { repository.restore("nope") }
        }
}
