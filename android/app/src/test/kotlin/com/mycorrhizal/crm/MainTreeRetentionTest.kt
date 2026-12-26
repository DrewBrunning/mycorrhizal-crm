package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.mycorrhizal.crm.data.session.SessionManager
import com.mycorrhizal.crm.domain.profile.ServerProfile
import com.mycorrhizal.crm.domain.profile.ServerProfileKind
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Issue #4040: the lock screen replaces the main tree, which used to drop the NavController and
// with it the open screen and its view model. Logout and a server switch must still discard.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MainTreeRetentionTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    class ScreenViewModel : ViewModel() {
        var cleared = false
        override fun onCleared() {
            cleared = true
        }
    }

    private val active = MutableStateFlow<ServerProfile?>(profile("a"))
    private val retention = ActiveProfileViewModel(
        mockk<SessionManager> { every { observeActiveProfile() } returns active }
    )

    private var surface by mutableStateOf(RootSurface.Main)
    private lateinit var navController: NavHostController
    private lateinit var tokens: ScreenViewModel
    private var typed by mutableStateOf("")
    private var shownText = ""
    private var liveTrees = 0

    private fun profile(id: String) =
        ServerProfile(id, ServerProfileKind.Remote("https://$id.example"), id)

    private val content: @androidx.compose.runtime.Composable () -> Unit = {
        RetainedMainTree(
            shown = surface == RootSurface.Main,
            sessionEnded = surface == RootSurface.Auth,
            retention = retention
        ) {
            DisposableEffect(Unit) {
                liveTrees++
                onDispose { liveTrees-- }
            }
            val controller = rememberNavController()
            SideEffect { navController = controller }
            WithViewModelStore(retention.navStore) {
                NavHost(controller, startDestination = "home") {
                    composable("home") { Text("home screen") }
                    composable("api-tokens") {
                        val screen = viewModel<ScreenViewModel>()
                        var input by rememberSaveable { mutableStateOf("") }
                        SideEffect {
                            tokens = screen
                            shownText = input
                        }
                        if (typed.isNotEmpty()) input = typed
                        Text("tokens screen")
                    }
                }
            }
        }
        if (surface == RootSurface.AppLock) Text("locked")
    }

    private fun step(action: () -> Unit) {
        composeTestRule.runOnIdle(action)
        composeTestRule.waitForIdle()
    }

    private fun show(next: RootSurface) = step { surface = next }

    private fun openTokens() {
        step { navController.navigate("api-tokens") }
        step { typed = "draft" }
        step { typed = "" }
    }

    private fun currentRoute() = navController.currentBackStackEntry?.destination?.route

    private fun start() {
        composeTestRule.setContent(content)
        composeTestRule.waitForIdle()
        openTokens()
    }

    @Test
    fun `after lock and unlock the same screen and view model are shown`() {
        start()
        val before = tokens

        show(RootSurface.AppLock)
        show(RootSurface.Main)

        composeTestRule.onNodeWithText("tokens screen").assertExists()
        assertEquals("api-tokens", currentRoute())
        assertSame(before, tokens)
        assertFalse(before.cleared)
        assertEquals("draft", shownText)
    }

    @Test
    fun `nothing of the main tree is composed while locked`() {
        start()

        show(RootSurface.AppLock)

        composeTestRule.onNodeWithText("locked").assertExists()
        composeTestRule.onNodeWithText("tokens screen").assertDoesNotExist()
        composeTestRule.onNodeWithText("home screen").assertDoesNotExist()
        assertEquals(0, liveTrees)
    }

    @Test
    fun `after logout the old state does not come back`() {
        start()
        val before = tokens
        val pane = retention.paneStore

        show(RootSurface.AppLock)
        show(RootSurface.Auth)
        show(RootSurface.Main)

        assertEquals("home", currentRoute())
        assertTrue(before.cleared)
        assertNotSame(pane, retention.paneStore)
        openTokensAfterDiscard(before)
    }

    @Test
    fun `a server switch while locked discards the state`() {
        start()
        val before = tokens

        show(RootSurface.AppLock)
        step { active.value = profile("b") }
        show(RootSurface.Main)

        assertEquals("home", currentRoute())
        assertTrue(before.cleared)
        openTokensAfterDiscard(before)
    }

    @Test
    fun `a server switch on the main tree keeps the current screen`() {
        start()
        val before = tokens

        step { active.value = profile("b") }

        assertEquals("api-tokens", currentRoute())
        assertSame(before, tokens)
    }

    @Test
    fun `activity recreation while locked keeps the screen`() {
        val restoration = StateRestorationTester(composeTestRule)
        restoration.setContent(content)
        composeTestRule.waitForIdle()
        openTokens()
        val before = tokens

        show(RootSurface.AppLock)
        restoration.emulateSavedInstanceStateRestore()
        show(RootSurface.Main)

        assertEquals("api-tokens", currentRoute())
        assertSame(before, tokens)
    }

    private fun openTokensAfterDiscard(old: ScreenViewModel) {
        step { navController.navigate("api-tokens") }
        assertNotSame(old, tokens)
        assertEquals("", shownText)
    }
}
