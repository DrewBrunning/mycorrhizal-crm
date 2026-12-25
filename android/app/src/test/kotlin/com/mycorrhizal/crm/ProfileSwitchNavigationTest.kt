package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.testing.TestNavHostController
import androidx.test.core.app.ApplicationProvider
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// Issue #4031: a screen saved by navigateToRoot comes back with the ViewModel it had, which
// still holds the data of the server it was opened on. A server switch must discard it.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileSwitchNavigationTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    class ScreenViewModel : ViewModel() {
        var cleared = false
        override fun onCleared() {
            cleared = true
        }
    }

    private val profileId = MutableStateFlow<String?>("a")
    private val viewModels = mutableMapOf<String, ScreenViewModel>()
    private lateinit var navController: TestNavHostController

    private fun host() {
        navController = TestNavHostController(ApplicationProvider.getApplicationContext())
        composeTestRule.setContent {
            MycorrhizalTheme {
                navController.navigatorProvider.addNavigator(ComposeNavigator())
                NavHost(navController = navController, startDestination = "home") {
                    listOf("home", "settings", "api-tokens", "servers", "contacts/{contactId}")
                        .forEach { route ->
                            composable(route) {
                                val screen = viewModel<ScreenViewModel>()
                                SideEffect { viewModels[route] = screen }
                                Text(route)
                            }
                        }
                }
                LaunchedEffect(Unit) {
                    navController.discardSavedStacksOnProfileSwitch(profileId)
                }
            }
        }
    }

    private fun step(action: () -> Unit) {
        composeTestRule.runOnIdle(action)
        composeTestRule.waitForIdle()
    }

    private fun currentRoute() = navController.currentBackStackEntry?.destination?.route

    /** Settings > API tokens, then the drawer header to Servers, as in the report. */
    private fun openSubScreenThenServers() {
        step { navController.navigateToRoot("settings") }
        step { navController.navigate("api-tokens") }
        step { navController.navigateToRoot("servers") }
    }

    private fun backToDashboardAndOpenSettings() {
        step { navController.popBackStack() }
        step { navController.navigateToRoot("settings") }
    }

    @Test
    fun `without a switch the saved screen comes back with its view model`() {
        host()
        openSubScreenThenServers()
        val before = viewModels.getValue("api-tokens")

        backToDashboardAndOpenSettings()

        assertEquals("api-tokens", currentRoute())
        assertSame(before, viewModels.getValue("api-tokens"))
    }

    @Test
    fun `after a switch Settings opens at its root with new view models`() {
        host()
        openSubScreenThenServers()
        val settings = viewModels.getValue("settings")
        val apiTokens = viewModels.getValue("api-tokens")

        step { profileId.value = "b" }
        backToDashboardAndOpenSettings()

        assertEquals("settings", currentRoute())
        assertNotSame(settings, viewModels.getValue("settings"))
        assertTrue(settings.cleared)
        assertTrue(apiTokens.cleared)
    }

    @Test
    fun `a switch discards a saved stack that does not start at a drawer destination`() {
        host()
        step { navController.navigate("contacts/{contactId}".replace("{contactId}", "7")) }
        val contact = viewModels.getValue("contacts/{contactId}")
        step { navController.navigateToRoot("servers") }

        step { profileId.value = "b" }
        step { navController.popBackStack() }

        assertTrue(contact.cleared)
    }

    @Test
    fun `the profile arriving for the first time is not a switch`() {
        profileId.value = null
        host()
        openSubScreenThenServers()

        step { profileId.value = "a" }
        backToDashboardAndOpenSettings()

        assertEquals("api-tokens", currentRoute())
    }
}
