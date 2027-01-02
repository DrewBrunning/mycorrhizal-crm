package com.mycorrhizal.crm.feature.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mycorrhizal.crm.domain.repository.DeviceGrantRepository
import com.mycorrhizal.crm.domain.repository.DeviceGrantSummary
import com.mycorrhizal.crm.model.AppVersion
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.LocalServerVersion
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

    private fun setScreen(viewModel: DeviceGrantsViewModel, serverVersion: AppVersion? = null) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalServerVersion provides serverVersion) {
                MycorrhizalTheme {
                    DeviceGrantsScreen(onBack = {}, viewModel = viewModel)
                }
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
        coEvery { repository.revokeAllDeviceGrants() } returns Result.success(1)

        setScreen(DeviceGrantsViewModel(repository))
        composeTestRule.onNodeWithText("Revoke all devices").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Revoke all devices?").assertIsDisplayed()
        // Issue #4049: an unknown server version is not said to sign the devices out.
        composeTestRule.onNodeWithText("have to sign in with a password again", substring = true)
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Revoke all").performClick()
        composeTestRule.waitForIdle()

        coVerify { repository.revokeAllDeviceGrants() }
    }

    // Issue #4430: a failed load must not look like "no device can sign in".
    @Test
    fun `4430 a failed first load shows the error with a working Retry, not the empty state`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returnsMany listOf(
            Result.failure(ApiError.Client(400, "Grants are unavailable")),
            Result.success(listOf(device()))
        )

        setScreen(DeviceGrantsViewModel(repository))

        composeTestRule.onNodeWithText("No enrolled devices").assertDoesNotExist()
        composeTestRule.onNodeWithText("Retry").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Pixel 8a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").assertDoesNotExist()
    }

    @Test
    fun `4430 the server's revoke-all count is shown above the empty list`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returnsMany listOf(
            Result.success(listOf(device())),
            Result.success(emptyList())
        )
        coEvery { repository.revokeAllDeviceGrants() } returns Result.success(4)

        setScreen(DeviceGrantsViewModel(repository))
        composeTestRule.onNodeWithText("Revoke all devices").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Revoke all").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("4 devices revoked").assertIsDisplayed()
        composeTestRule.onNodeWithText("No enrolled devices").assertIsDisplayed()
    }

    @Test
    fun `4430 a failed refresh keeps the devices it already showed`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returnsMany listOf(
            Result.success(listOf(device())),
            Result.failure(ApiError.Server(500, "boom"))
        )
        val viewModel = DeviceGrantsViewModel(repository)
        setScreen(viewModel)

        composeTestRule.runOnIdle { viewModel.load() }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Pixel 8a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Server error", substring = true).assertIsDisplayed()
    }

    @Test
    fun `4049 revoke all on a v1_10_0 server says the other devices are signed out`() {
        val repository = mockk<DeviceGrantRepository>(relaxed = true)
        coEvery { repository.listDeviceGrants() } returns
            Result.success(listOf(DeviceGrantSummary(1L, "Pixel", null, null, null)))

        setScreen(DeviceGrantsViewModel(repository), serverVersion = AppVersion(1, 10, 0))
        composeTestRule.onNodeWithText("Revoke all devices").performScrollTo().performClick()

        composeTestRule.onNodeWithText("will be signed out", substring = true).assertIsDisplayed()
    }

    // Issue #4599: each Revoke button says which device it revokes.
    @Test
    fun `revoke buttons name their device and stay unique when names collide`() {
        val repository = mockk<DeviceGrantRepository>()
        coEvery { repository.listDeviceGrants() } returns
            Result.success(listOf(device(id = 1), device(id = 2), device(id = 3, label = "Tab")))

        setScreen(DeviceGrantsViewModel(repository))

        composeTestRule.onNodeWithContentDescription("Revoke Pixel 8a, last used Never")
            .performScrollTo().assertHasClickAction()
        composeTestRule
            .onNodeWithContentDescription("Revoke Pixel 8a, last used Never (device 2)")
            .performScrollTo().assertHasClickAction()
        composeTestRule.onNodeWithContentDescription("Revoke Tab, last used Never")
            .performScrollTo().assertHasClickAction()
    }
}
