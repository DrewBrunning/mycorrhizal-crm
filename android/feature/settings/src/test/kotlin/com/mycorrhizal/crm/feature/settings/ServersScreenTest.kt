package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.mycorrhizal.crm.data.queue.NetworkStatus
import com.mycorrhizal.crm.data.session.DataLossGate
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.data.session.SwitchProfileResult
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import com.mycorrhizal.crm.domain.repository.DataAtRisk
import com.mycorrhizal.crm.model.LeftBehind
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ServersScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val profiles = MutableStateFlow<List<ServerProfile>>(emptyList())
    private val active = MutableStateFlow<ServerProfile?>(null)
    private val session = mockk<SessionManager>(relaxed = true) {
        coEvery { dataAtRisk() } returns DataAtRisk(0, 0, 0)
        coEvery { token() } returns null
        every { observeProfiles() } returns profiles
        every { observeActiveProfile() } returns active
    }

    private fun profile(id: String, label: String, url: String = "https://$id.example") =
        ServerProfile(id = id, kind = ServerProfileKind.Remote(url), label = label)

    private var attachClicks = 0

    private var localOnlyClicks = 0

    private fun setScreen(localModeEnabled: Boolean = false) {
        val viewModel = ServersViewModel(
            session,
            mockk(relaxed = true),
            mockk(relaxed = true),
            DataLossGate(session, NetworkStatus { false })
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                ServersScreen(
                    onBack = {},
                    localModeEnabled = localModeEnabled,
                    onUseLocalOnly = { localOnlyClicks++ },
                    onAttachToServer = { attachClicks++ },
                    viewModel = viewModel
                )
            }
        }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `renders each profile and marks the active one`() {
        profiles.value = listOf(profile("p1", "Home"), profile("p2", "Work"))
        active.value = profile("p1", "Home")
        setScreen()

        composeTestRule.onNodeWithText("Home").assertIsDisplayed()
        composeTestRule.onNodeWithText("Work").assertIsDisplayed()
        composeTestRule.onNodeWithText("Active").assertIsDisplayed()
    }

    @Test
    fun `adding a server sends the label and url to the view model`() {
        coEvery { session.addRemoteProfile("Work", "https://work.example.com") } returns
            profile("p9", "Work", "https://work.example.com")
        coEvery { session.switchProfile("p9", false) } returns SwitchProfileResult.Switched
        setScreen()

        composeTestRule.onNodeWithContentDescription("Add server").performClick()
        composeTestRule.onNodeWithTag("servers-add-label").performTextInput("Work")
        composeTestRule.onNodeWithTag(
            "servers-add-url"
        ).performTextInput("https://work.example.com")
        composeTestRule.onNodeWithTag("servers-add-confirm").performClick()
        composeTestRule.waitForIdle()

        coVerify { session.addRemoteProfile("Work", "https://work.example.com") }
    }

    @Test
    fun `a switch blocked by unsent activity names the count`() {
        profiles.value = listOf(profile("p1", "Home"), profile("p2", "Work"))
        active.value = profile("p1", "Home")
        coEvery {
            session.switchProfile(
                "p2",
                false
            )
        } returns SwitchProfileResult.NeedsConfirmation(DataAtRisk(0, 5, 0))
        setScreen()

        composeTestRule.onNodeWithTag("server-row-p2").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("5 calls and texts not synced").assertIsDisplayed()
        composeTestRule.onNodeWithText("Switch server").assertIsNotEnabled()
    }

    @Test
    fun `removing the active server with unsent data lists it after the usual question`() {
        profiles.value = listOf(profile("p1", "Home"))
        active.value = profile("p1", "Home")
        coEvery { session.activeProfileId() } returns "p1"
        coEvery { session.dataAtRisk() } returns DataAtRisk(1, 0, 0)
        setScreen()

        composeTestRule.onNodeWithContentDescription("Remove Home").performClick()
        composeTestRule.onNodeWithText("Remove").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("1 unsent note or activity").assertIsDisplayed()
        composeTestRule.onNodeWithText("Remove").assertIsNotEnabled()
        coVerify(exactly = 0) { session.removeProfile(any()) }
    }

    @Test
    fun `the local-only entry is hidden unless the build flag is on`() {
        setScreen(localModeEnabled = false)
        composeTestRule.onAllNodesWithText("Use on this device only").assertCountEquals(0)
    }

    @Test
    fun `the local-only entry is shown when the build flag is on`() {
        setScreen(localModeEnabled = true)
        composeTestRule.onNodeWithText("Use on this device only").assertIsDisplayed()
    }

    // Issue #1398: a zero-height node still passes assertExists(), so these assert
    // assertIsDisplayed() — a full-height LazyColumn above the button hid it.
    @Test
    fun `the local-only entry is displayed and clickable below one profile`() {
        profiles.value = listOf(profile("p1", "Home"))
        active.value = profile("p1", "Home")
        setScreen(localModeEnabled = true)

        composeTestRule.onNodeWithText("Home").assertIsDisplayed()
        composeTestRule.onNodeWithText("Use on this device only").assertIsDisplayed().performClick()
        assertTrue(localOnlyClicks == 1)
    }

    @Test
    fun `the local-only entry is displayed and clickable below several profiles`() {
        profiles.value = listOf(profile("p1", "Home"), profile("p2", "Work"), profile("p3", "Lab"))
        active.value = profile("p1", "Home")
        setScreen(localModeEnabled = true)

        composeTestRule.onNodeWithText("Use on this device only").assertIsDisplayed().performClick()
        assertTrue(localOnlyClicks == 1)
    }

    @Test
    fun `the local-only entry is absent with profiles when the flag is off`() {
        profiles.value = listOf(profile("p1", "Home"))
        active.value = profile("p1", "Home")
        setScreen(localModeEnabled = false)

        composeTestRule.onAllNodesWithText("Use on this device only").assertCountEquals(0)
    }

    @Test
    fun `the local-only entry stays displayed with an error banner and a profile`() {
        profiles.value = listOf(profile("p1", "Home"))
        active.value = profile("p1", "Home")
        setScreen(localModeEnabled = true)

        composeTestRule.onNodeWithContentDescription("Add server").performClick()
        composeTestRule.onNodeWithTag("servers-add-label").performTextInput("Bad")
        composeTestRule.onNodeWithTag("servers-add-url").performTextInput("not a url")
        composeTestRule.onNodeWithTag("servers-add-confirm").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Use on this device only").assertIsDisplayed()
    }

    // --- Issue #1265: attach-to-remote entry + archived state -----------------------

    private fun localProfile(archived: Boolean = false) =
        ServerProfile("loc", ServerProfileKind.Local, "On this device", archived = archived)

    @Test
    fun `the active writable Local profile offers Move this data to a server`() {
        profiles.value = listOf(localProfile(), profile("p1", "Home"))
        active.value = localProfile()
        setScreen()

        composeTestRule.onNodeWithTag("server-attach-loc").assertIsDisplayed()
        composeTestRule.onNodeWithTag("server-attach-loc").performClick()

        assertTrue(attachClicks == 1)
    }

    @Test
    fun `an inactive Local profile does not offer the move - it must be the running one`() {
        profiles.value = listOf(localProfile(), profile("p1", "Home"))
        active.value = profile("p1", "Home")
        setScreen()

        composeTestRule.onAllNodesWithText("Move this data to a server").assertCountEquals(0)
    }

    @Test
    fun `a Remote profile never offers the move`() {
        profiles.value = listOf(profile("p1", "Home"))
        active.value = profile("p1", "Home")
        setScreen()

        composeTestRule.onAllNodesWithText("Move this data to a server").assertCountEquals(0)
    }

    @Test
    fun `an archived Local profile is labelled read-only, cannot be moved again, and offers a persistent delete`() {
        profiles.value = listOf(localProfile(archived = true), profile("p1", "Home"))
        active.value = profile("p1", "Home")
        setScreen()

        composeTestRule.onNodeWithTag("server-archived-loc", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithText("Delete archived local data").assertExists()
        composeTestRule.onAllNodesWithText("Move this data to a server").assertCountEquals(0)
    }

    @Test
    fun `an active archived Local profile does not offer the move either`() {
        profiles.value = listOf(localProfile(archived = true))
        active.value = localProfile(archived = true)
        setScreen()

        composeTestRule.onAllNodesWithText("Move this data to a server").assertCountEquals(0)
        composeTestRule.onNodeWithText("Delete archived local data").assertExists()
    }

    @Test
    fun `deleting the archive is a typed confirmation and only then deletes`() {
        profiles.value = listOf(localProfile(archived = true), profile("p1", "Home"))
        active.value = profile("p1", "Home")
        val host = mockk<com.mycorrhizal.crm.data.local.LocalServerHost>(relaxed = true)
        val viewModel = ServersViewModel(
            session,
            host,
            mockk(relaxed = true),
            DataLossGate(session, NetworkStatus { false })
        )
        composeTestRule.setContent {
            MycorrhizalTheme { ServersScreen(onBack = {}, viewModel = viewModel) }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("server-delete-archive-loc").performClick()
        composeTestRule.onNodeWithText("Delete local data?").assertIsDisplayed()
        coVerify(exactly = 0) { host.deleteLocalData() }
        composeTestRule.onNodeWithTag(
            "delete-local-data-confirm"
        ).performTextInput("On this device")
        composeTestRule.onNodeWithText("Delete local data").performClick()
        composeTestRule.waitForIdle()

        coVerify { host.deleteLocalData() }
        coVerify { session.removeProfile("loc") }
    }

    // --- Issue #4339: deleting an archive says what exists only there ---

    private fun openDelete(local: ServerProfile, tag: String) {
        profiles.value = listOf(local, profile("p1", "Home"))
        active.value = if (local.archived) profile("p1", "Home") else local
        setScreen()
        composeTestRule.onNodeWithTag(tag).performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Delete local data?").assertIsDisplayed()
    }

    private val deleteWarning get() = composeTestRule.onNodeWithTag("delete-left-behind")

    @Test
    fun `deleting an archive names what was left behind`() {
        openDelete(
            localProfile(archived = true).copy(leftBehind = LeftBehind(12, 0, 3)),
            "server-delete-archive-loc"
        )

        deleteWarning.assertIsDisplayed().assertTextContains(
            "Only on this device: 12 attachments and 3 images. Deleting removes them for good."
        )
        composeTestRule.onNodeWithTag("delete-local-data-confirm").assertExists()
    }

    @Test
    fun `an archive with unknown counts still warns about attachments`() {
        openDelete(localProfile(archived = true), "server-delete-archive-loc")

        deleteWarning.assertTextContains(
            "Attachments were not moved to the server. " +
                "If you added any, they exist only on this device."
        )
    }

    @Test
    fun `an unknown attachment count keeps the warning next to the known ones`() {
        openDelete(
            localProfile(archived = true).copy(leftBehind = LeftBehind(null, 0, 3)),
            "server-delete-archive-loc"
        )

        deleteWarning.assertTextContains("3 images", substring = true)
        deleteWarning.assertTextContains("Attachments were not moved", substring = true)
    }

    @Test
    fun `an archive that left nothing behind has no warning`() {
        openDelete(
            localProfile(archived = true).copy(leftBehind = LeftBehind(0, 0, 0)),
            "server-delete-archive-loc"
        )

        deleteWarning.assertDoesNotExist()
    }

    @Test
    fun `deleting an archive does not claim there is no server copy`() {
        openDelete(
            localProfile(archived = true).copy(leftBehind = LeftBehind(0, 0, 0)),
            "server-delete-archive-loc"
        )

        composeTestRule.onNodeWithText("There is no server copy", substring = true)
            .assertDoesNotExist()
        composeTestRule.onNodeWithText(
            "This permanently deletes the archived copy of “On this device” on this device. " +
                "What you moved to the server stays there."
        ).assertIsDisplayed()
    }

    @Test
    fun `deleting a profile that was never moved still says there is no other copy`() {
        profiles.value = listOf(localProfile())
        active.value = localProfile()
        setScreen()
        composeTestRule.onNodeWithContentDescription("Remove On this device").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("There is no server copy and no backup.", substring = true)
            .assertIsDisplayed()
        deleteWarning.assertDoesNotExist()
    }
}
