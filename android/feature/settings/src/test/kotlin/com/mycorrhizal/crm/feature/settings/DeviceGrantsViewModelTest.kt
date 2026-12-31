package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DeviceGrantsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<DeviceGrantRepository>()

    private fun device(id: Long, label: String = "Device $id") = DeviceGrantSummary(
        id = id,
        label = label,
        createdAt = "2026-11-01T10:00:00Z",
        lastUsedAt = null,
        revokedAt = null
    )

    @Test
    fun `load populates the enrolled device list`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.listDeviceGrants() } returns Result.success(
            listOf(device(1, "Pixel 8a"), device(2))
        )
        val vm = DeviceGrantsViewModel(repository)
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertEquals(2, state.devices.size)
        assertEquals("Pixel 8a", state.devices[0].label)
    }

    @Test
    fun `an empty list is not an error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.listDeviceGrants() } returns Result.success(emptyList())
        val vm = DeviceGrantsViewModel(repository)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.devices.isEmpty())
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `load failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.listDeviceGrants() } returns Result.failure(
            ApiError.Server(500, "boom")
        )
        val vm = DeviceGrantsViewModel(repository)
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
    }

    @Test
    fun `revoke removes the device from the refreshed list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.listDeviceGrants() } returnsMany listOf(
                Result.success(listOf(device(1, "Pixel 8a"), device(2))),
                Result.success(listOf(device(2)))
            )
            coEvery { repository.revokeDeviceGrant(1L) } returns Result.success(Unit)
            val vm = DeviceGrantsViewModel(repository)
            advanceUntilIdle()

            vm.revoke(device(1, "Pixel 8a"))
            advanceUntilIdle()

            coVerify { repository.revokeDeviceGrant(1L) }
            assertEquals(listOf(2L), vm.uiState.value.devices.map { it.id })
            assertNull(vm.uiState.value.revokingId)
        }

    @Test
    fun `revoke failure surfaces the error and leaves the list intact`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.listDeviceGrants() } returns Result.success(listOf(device(1)))
            coEvery { repository.revokeDeviceGrant(1L) } returns
                Result.failure(ApiError.Server(500, "boom"))
            val vm = DeviceGrantsViewModel(repository)
            advanceUntilIdle()

            vm.revoke(device(1))
            advanceUntilIdle()

            assertTrue(vm.uiState.value.error is ApiError.Server)
            assertEquals(1, vm.uiState.value.devices.size)
        }

    @Test
    fun `revoke all reports the count and reloads an empty list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.listDeviceGrants() } returnsMany listOf(
                Result.success(listOf(device(1), device(2))),
                Result.success(emptyList())
            )
            coEvery { repository.revokeAllDeviceGrants() } returns Result.success(2)
            val vm = DeviceGrantsViewModel(repository)
            advanceUntilIdle()

            vm.revokeAll()
            advanceUntilIdle()

            coVerify { repository.revokeAllDeviceGrants() }
            assertTrue(vm.uiState.value.devices.isEmpty())
            assertEquals(2, vm.uiState.value.revokedAllCount)
            assertFalse(vm.uiState.value.isRevokingAll)
        }

    // Issue #4430: the list may be stale, so the count is the server's, not the list's size.
    @Test
    fun `4430 revoke all reports the server's count, not the size of the list`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.listDeviceGrants() } returnsMany listOf(
                Result.success(listOf(device(1), device(2))),
                Result.success(emptyList())
            )
            coEvery { repository.revokeAllDeviceGrants() } returns Result.success(5)
            val vm = DeviceGrantsViewModel(repository)
            advanceUntilIdle()

            vm.revokeAll()
            advanceUntilIdle()

            // Still there after the reload that follows the revoke.
            assertTrue(vm.uiState.value.devices.isEmpty())
            assertEquals(5, vm.uiState.value.revokedAllCount)
        }

    @Test
    fun `revoke all failure surfaces the error`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.listDeviceGrants() } returns Result.success(listOf(device(1)))
        coEvery { repository.revokeAllDeviceGrants() } returns
            Result.failure(ApiError.Server(500, "boom"))
        val vm = DeviceGrantsViewModel(repository)
        advanceUntilIdle()

        vm.revokeAll()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is ApiError.Server)
        assertFalse(vm.uiState.value.isRevokingAll)
    }
}
