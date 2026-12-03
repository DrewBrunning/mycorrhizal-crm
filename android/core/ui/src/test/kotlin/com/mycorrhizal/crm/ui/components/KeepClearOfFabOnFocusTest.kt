package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #3218 (WCAG 2.2 SC 2.4.11): a control that takes keyboard focus in a row still under the
 * floating FAB must scroll clear of it. The FAB's content padding only helps once the list is
 * scrolled to its end, so focus itself has to bring the control into view.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeepClearOfFabOnFocusTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var inputModeManager: InputModeManager

    private fun setList(useModifier: Boolean) {
        composeTestRule.setContent {
            inputModeManager = LocalInputModeManager.current
            MycorrhizalTheme {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().testTag("list"),
                        contentPadding = FabListContentPadding
                    ) {
                        items((0 until 30).toList()) { i ->
                            Row(Modifier.fillMaxWidth().height(64.dp)) {
                                Text("Row $i", Modifier.weight(1f))
                                AccessibleIconButton(
                                    onClick = {},
                                    modifier = Modifier.testTag("star-$i").let {
                                        if (useModifier) it.keepClearOfFabOnFocus() else it
                                    }
                                ) { Text("*") }
                            }
                        }
                    }
                    BrandFab(
                        onClick = {},
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(16.dp)
                            .testTag("fab")
                    ) { Text("+") }
                }
            }
        }
    }

    private fun starClearOfFab(index: Int): Boolean {
        val star = composeTestRule.onNodeWithTag("star-$index").fetchSemanticsNode().boundsInRoot
        val fab = composeTestRule.onNodeWithTag("fab").fetchSemanticsNode().boundsInRoot
        return !star.overlaps(fab)
    }

    /** First row whose star sits under the FAB at scroll offset 0 (off-screen rows are skipped). */
    private fun rowUnderFab(): Int = (0 until 30).first { i ->
        runCatching { !starClearOfFab(i) }.getOrDefault(false)
    }

    @Test
    fun focusedControlUnderFabScrollsClearOfIt() {
        setList(useModifier = true)
        // Clickables only take focus in keyboard input mode (the hardware-keyboard walk).
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        composeTestRule.waitForIdle()
        val i = rowUnderFab()
        composeTestRule.onNodeWithTag("star-$i").requestFocus()
        composeTestRule.waitForIdle()
        assertTrue("star-$i must not be covered by the FAB after focus", starClearOfFab(i))
    }

    @Test
    fun withoutTheModifierFocusLeavesControlUnderFab() {
        setList(useModifier = false)
        // Clickables only take focus in keyboard input mode (the hardware-keyboard walk).
        composeTestRule.runOnIdle { inputModeManager.requestInputMode(InputMode.Keyboard) }
        composeTestRule.waitForIdle()
        val i = rowUnderFab()
        composeTestRule.onNodeWithTag("star-$i").requestFocus()
        composeTestRule.waitForIdle()
        assertTrue("control: the bug must reproduce without the modifier", !starClearOfFab(i))
    }
}
