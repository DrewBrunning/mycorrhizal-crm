package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Issue #4031: the two-pane contacts list lives outside the NavHost, so discarding saved
// stacks never reaches its ViewModel. It has a store of its own that a server switch replaces.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActiveProfileViewModelTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    class PaneViewModel : ViewModel() {
        var cleared = false
        override fun onCleared() {
            cleared = true
        }
    }

    private val active = MutableStateFlow<ServerProfile?>(profile("a"))
    private val activeProfile = ActiveProfileViewModel(
        mockk<SessionManager> { every { observeActiveProfile() } returns active }
    )
    private lateinit var pane: PaneViewModel

    private fun profile(id: String, label: String = id) =
        ServerProfile(id, ServerProfileKind.Remote("https://$id.example"), label)

    private fun showPane() {
        composeTestRule.setContent {
            val owner = rememberProfileScopedOwner(activeProfile.paneStore)
            val screen = viewModel<PaneViewModel>(owner)
            SideEffect { pane = screen }
            Text("pane")
        }
        composeTestRule.waitForIdle()
    }

    private fun emit(profile: ServerProfile?) {
        composeTestRule.runOnIdle { active.value = profile }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `a server switch gives the pane a new view model and clears the old one`() {
        showPane()
        val before = pane

        emit(profile("b"))

        assertNotSame(before, pane)
        assertTrue(before.cleared)
    }

    @Test
    fun `renaming the active profile keeps the pane's view model`() {
        showPane()
        val before = pane

        emit(profile("a", label = "Home"))

        assertSame(before, pane)
    }

    @Test
    fun `clearing the holder clears the pane's view model too`() {
        val activity = ViewModelStore().apply { put("activeProfile", activeProfile) }
        showPane()

        composeTestRule.runOnIdle { activity.clear() }

        assertTrue(pane.cleared)
    }
}
