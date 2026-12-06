package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceGrantsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun device(
        id: Long = 1,
        label: String = "Pixel 8a",
        createdAt: String? = "2026-11-01T10:00:00Z",
        lastUsedAt: String? = null
    ) = DeviceGrantSummary(
        id = id,
        label = label,
        createdAt = createdAt,
        lastUsedAt = lastUsedAt,
        revokedAt = null
    )

    private fun setScreen(viewModel: DeviceGrantsViewModel) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                DeviceGrantsScreen(onBack = {}, viewModel = viewModel)
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `the empty state explains where enrolled devices appear`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returns Result.success(emptyList())

        setScreen(DeviceGrantsViewModel(repository))

        composeTestRule.onNodeWithText("No enrolled devices").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Devices enrolled for biometric sign-in appear here.")
            .assertIsDisplayed()
    }

    @Test
    fun `the list shows the device label and enrolled date`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returns Result.success(listOf(device()))

        setScreen(DeviceGrantsViewModel(repository))

        composeTestRule.onNodeWithText("Pixel 8a").assertIsDisplayed()
        composeTestRule
            .onAllNodesWithText("Enrolled", substring = true)
            .assertCountEquals(2)
        composeTestRule.onNodeWithText("Last used Never").assertIsDisplayed()
    }

    @Test
    fun `revoking one device calls the repository`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returnsMany listOf(
            Result.success(listOf(device())),
            Result.success(emptyList())
        )
        coEvery { repository.revokeDeviceGrant(1L) } returns Result.success(Unit)

        setScreen(DeviceGrantsViewModel(repository))
        composeTestRule.onNodeWithText("Revoke").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        coVerify { repository.revokeDeviceGrant(1L) }
        composeTestRule.onNodeWithText("No enrolled devices").assertIsDisplayed()
    }

    @Test
    fun `revoke all is confirmed before calling the repository`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returnsMany listOf(
            Result.success(listOf(device())),
            Result.success(emptyList())
        )
        coEvery { repository.revokeAllDeviceGrants() } returns Result.success(Unit)

        setScreen(DeviceGrantsViewModel(repository))
        composeTestRule.onNodeWithText("Revoke all devices").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Revoke all devices?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Revoke all").performClick()
        composeTestRule.waitForIdle()

        coVerify { repository.revokeAllDeviceGrants() }
    }
}
