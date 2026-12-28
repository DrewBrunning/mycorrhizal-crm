package com.mycorrhizal.crm

import android.app.Application
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.LocalUnsentCount
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** ADR 0052: the count of unsent items and unseen losses on the Data entry. */
@OptIn(androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UnsentNavBadgeTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun drawer(count: Int) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalUnsentCount provides count) {
                MycorrhizalTheme {
                    DrawerContent(currentRoute = "home", onDestinationClick = {})
                }
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("drawer-data").performScrollTo()
    }

    @Test
    fun `the Data entry is badged with a spoken description`() {
        drawer(3)
        composeTestRule.onNodeWithContentDescription("3 unsent items").assertExists()
    }

    @Test
    fun `one item uses the singular`() {
        drawer(1)
        composeTestRule.onNodeWithContentDescription("1 unsent item").assertExists()
    }

    @Test
    fun `nothing means no badge`() {
        drawer(0)
        composeTestRule.onNodeWithContentDescription("0 unsent items").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun `the rail badges More, which is where Data is`() {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalUnsentCount provides 2) {
                MycorrhizalTheme {
                    MainNavScaffold(
                        currentRoute = "home",
                        windowSizeClass = WindowSizeClass.calculateFromSize(DpSize(1280.dp, 800.dp)),
                        drawerState = rememberDrawerState(DrawerValue.Closed),
                        onDestinationClick = {}
                    ) {}
                }
            }
        }

        composeTestRule.onNode(
            hasContentDescription("2 unsent items") and hasAnyAncestor(hasTestTag("rail-more")),
            useUnmergedTree = true
        ).assertExists()
    }

    @Test
    fun `the count is what is unsent plus the unseen losses`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val summary = MutableStateFlow<UnsentSummary?>(
            UnsentSummary(unsent = 2, losses = 5, unseenLosses = 2)
        )
        val recovery = mockk<RecoveryRepository> {
            every { observeSummary() } returns summary
        }

        assertEquals(4, UnsentBadgeViewModel(recovery).count.first { it > 0 })
    }
}
