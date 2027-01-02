package com.mycorrhizal.crm.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.input.ImeAction
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #4553: [ThemedOutlinedTextField] keeps its `value`/`onValueChange` contract on top of the
 * state-based `BasicTextField`: the caller's [value] is always what the field shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemedOutlinedTextFieldInputTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private var value by mutableStateOf("")
    private val reported = mutableListOf<String>()

    private fun setField(
        initial: String = "",
        keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
        keyboardActions: KeyboardActions = KeyboardActions.Default,
        secure: Boolean = false,
        accept: (String) -> String? = { it }
    ) {
        value = initial
        composeTestRule.setContent {
            MycorrhizalTheme {
                ThemedOutlinedTextField(
                    value = value,
                    onValueChange = { new ->
                        reported += new
                        accept(new)?.let { value = it }
                    },
                    singleLine = true,
                    secure = secure,
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    modifier = Modifier.testTag("field")
                )
            }
        }
    }

    private fun field() = composeTestRule.onNodeWithTag("field")

    private fun shown(): String {
        composeTestRule.waitForIdle()
        return field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text
    }

    @Test
    fun `typing reports the whole text and shows it`() {
        setField()
        field().performTextInput("Ada")
        field().performTextInput(" Lovelace")

        assertEquals("Ada Lovelace", shown())
        assertEquals(listOf("Ada", "Ada Lovelace"), reported)
    }

    @Test
    fun `clearing reports the empty string`() {
        setField(initial = "Ada")
        field().performTextClearance()

        assertEquals("", shown())
        assertEquals(listOf(""), reported)
    }

    @Test
    fun `a rejected edit keeps the caller's value`() {
        setField(initial = "12", accept = { new -> new.takeIf { it.all(Char::isDigit) } })
        field().performTextReplacement("12a")

        assertEquals("12", shown())
    }

    @Test
    fun `a transformed edit shows the transformed value`() {
        setField(accept = { it.uppercase() })
        field().performTextReplacement("ada")

        assertEquals("ADA", shown())
    }

    @Test
    fun `a change from the caller replaces the text without reporting it`() {
        setField(initial = "Ada")
        composeTestRule.runOnIdle { value = "Grace" }
        assertEquals("Grace", shown())

        composeTestRule.runOnIdle { value = "" }
        assertEquals("", shown())
        assertEquals(emptyList<String>(), reported)
    }

    @Test
    fun `the IME action runs the matching keyboard action`() {
        var done = 0
        setField(
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { done++ })
        )
        field().performImeAction()

        composeTestRule.runOnIdle { assertEquals(1, done) }
    }

    @Test
    fun `a secure field reports the real text and never shows it`() {
        setField(secure = true)
        field().performTextInput("hunter22")
        composeTestRule.waitForIdle()

        assertEquals(listOf("hunter22"), reported)
        val node = field().fetchSemanticsNode()
        assertTrue(SemanticsProperties.Password in node.config)
        assertEquals("\u2022".repeat(8), node.config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun `a secure field follows the caller clearing it`() {
        setField(initial = "hunter22", secure = true)
        composeTestRule.runOnIdle { value = "" }

        assertEquals("", shown())
    }
}
