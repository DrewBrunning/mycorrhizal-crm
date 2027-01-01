package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #3107 review: [ThemedOutlinedTextField] re-implements M3's `OutlinedTextField`, so what
 * TalkBack hears and where the node sits must not drift from the real thing. Renders both with
 * the same arguments and compares the merged semantics tree: text, error, editable text,
 * action labels and bounds (relative to each field's own container).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemedOutlinedTextFieldSemanticsParityTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    /** Every semantics property of [node] and its descendants, minus lambdas and the test tag. */
    private fun describe(node: SemanticsNode, origin: SemanticsNode, depth: Int = 0): List<String> {
        val props = node.config
            .filter { it.key != SemanticsProperties.TestTag }
            .map { (key, value) ->
                val shown = when (value) {
                    is AccessibilityAction<*> -> "action(${value.label})"

                    is Function<*> -> "fn"

                    // Object identity (e.g. FillableData@1a2b) differs per instance, not per behaviour.
                    else -> value.toString().replace(Regex("@[0-9a-f]+"), "@")
                }
                "${key.name}=$shown"
            }
            .sorted()
        val b = node.boundsInRoot
        val o = origin.boundsInRoot
        val bounds = "bounds=[${b.left - o.left},${b.top - o.top},${b.width},${b.height}]"
        val self = "${"  ".repeat(depth)}$bounds ${props.joinToString(";")}"
        return listOf(self) + node.children.flatMap { describe(it, origin, depth + 1) }
    }

    private fun tree(tag: String): List<String> {
        val origin = composeTestRule.onNodeWithTag("box_$tag").fetchSemanticsNode()
        return describe(composeTestRule.onNodeWithTag(tag).fetchSemanticsNode(), origin)
    }

    private fun assertParity(isError: Boolean, withLabel: Boolean) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                Column {
                    Box(Modifier.testTag("box_raw").width(240.dp).height(120.dp)) {
                        OutlinedTextField(
                            state = rememberTextFieldState("Ada", TextRange.Zero),
                            label = if (withLabel) ({ Text("Name") }) else null,
                            isError = isError,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            modifier = Modifier.testTag("raw").width(240.dp)
                        )
                    }
                    Box(Modifier.testTag("box_themed").width(240.dp).height(120.dp)) {
                        ThemedOutlinedTextField(
                            value = "Ada",
                            onValueChange = {},
                            label = if (withLabel) ({ Text("Name") }) else null,
                            isError = isError,
                            singleLine = true,
                            modifier = Modifier.testTag("themed").width(240.dp)
                        )
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        assertEquals(tree("raw"), tree("themed"))
    }

    @Test
    fun `labelled field matches M3`() = assertParity(isError = false, withLabel = true)

    @Test
    fun `labelled errored field matches M3 including the spoken error`() =
        assertParity(isError = true, withLabel = true)

    @Test
    fun `unlabelled field matches M3`() = assertParity(isError = false, withLabel = false)

    @Test
    fun `unlabelled errored field matches M3`() = assertParity(isError = true, withLabel = false)
}
