package com.mycorrhizal.crm.feature.contacts

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.mycorrhizal.crm.model.network.Email
import com.mycorrhizal.crm.model.network.GrammaticalGender
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.OnlineService
import com.mycorrhizal.crm.model.network.Phone
import com.mycorrhizal.crm.ui.components.AutofillOutlinedTextField
import com.mycorrhizal.crm.ui.components.EmailSpec
import com.mycorrhizal.crm.ui.components.GrammaticalGenderSpec
import com.mycorrhizal.crm.ui.components.LinkAwareOnlineServiceSpec
import com.mycorrhizal.crm.ui.components.MultiValueEditor
import com.mycorrhizal.crm.ui.components.OnlineServiceSpec
import com.mycorrhizal.crm.ui.components.PhoneSpec
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
class MultiValueEditorTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `typing a value copies the entry keeping id contexts and pref`() {
        var items by mutableStateOf(
            listOf(
                Email(
                    id = "e1",
                    address = "a@b.c",
                    contexts = listOf("work"),
                    pref = 1,
                    label = "work"
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = EmailSpec,
                    onChange = { items = it },
                    label = "Email"
                )
            }
        }
        // Issue #1724: the field is labelled with its meaning, not "Value 1".
        composeTestRule.onNodeWithContentDescription("Email").performTextReplacement("x@y.z")
        composeTestRule.onAllNodesWithText("Value 1").assertCountEquals(0)
        assertEquals(
            listOf(
                Email(
                    id = "e1",
                    address = "x@y.z",
                    contexts = listOf("work"),
                    pref = 1,
                    label = "work"
                )
            ),
            items
        )
    }

    @Test
    fun `the preferred chip enforces pref exclusivity and announces its state`() {
        var items by mutableStateOf(
            listOf(
                Phone(id = "p1", number = "+1", pref = 1),
                Phone(id = "p2", number = "+2"),
                Phone(id = "p3", number = "+3")
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = PhoneSpec,
                    onChange = { items = it },
                    label = "Phone"
                )
            }
        }
        // A selected FilterChip is distinct from the favourite-contact star and
        // exposes selected/not-selected to TalkBack. Toggling row 2 must clear row 1.
        composeTestRule.onAllNodesWithText("Preferred")[0].assertIsSelected()
        composeTestRule.onAllNodesWithText("Preferred")[1].assertIsNotSelected()

        composeTestRule.onAllNodesWithText("Preferred")[1].performClick()
        assertNull(items[0].pref)
        assertEquals(1, items[1].pref)
        assertNull(items[2].pref)
        composeTestRule.onAllNodesWithText("Preferred")[0].assertIsNotSelected()
        composeTestRule.onAllNodesWithText("Preferred")[1].assertIsSelected()
    }

    @Test
    fun `selecting a type from the dropdown updates the context`() {
        var items by mutableStateOf(
            listOf(Email(id = "e1", address = "a@b.c", contexts = listOf("work")))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = EmailSpec,
                    onChange = { items = it },
                    label = "Email"
                )
            }
        }
        // The read-only field shows the localized current type ("Work"); clicking it opens
        // the dropdown, where a different option updates contexts[0].
        composeTestRule.onNodeWithText("Work").performClick()
        composeTestRule.onNodeWithText("Home").performClick()
        assertEquals(listOf(Email(id = "e1", address = "a@b.c", contexts = listOf("home"))), items)
    }

    @Test
    fun `adding a new phone mints it via blank so it defaults to cell`() {
        var items by mutableStateOf(
            listOf(Phone(id = "p1", number = "+1", contexts = listOf("work")))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = PhoneSpec,
                    onChange = { items = it },
                    label = "Phone"
                )
            }
        }
        // Issue #1724: a visible, field-named add action (not a bare "Add" icon).
        composeTestRule.onNodeWithText("Add phone number").performClick()
        assertEquals(2, items.size)
        // Loaded row untouched, new row has the cell default and no id.
        assertEquals(listOf("work"), items[0].contexts)
        assertEquals(listOf("cell"), items[1].contexts)
        assertNull(items[1].id)

        // Typing into the new row keeps its cell default (T81: default only for new rows).
        // The row number is only in the TalkBack description; the visible label is "Phone number".
        composeTestRule.onNodeWithContentDescription("Phone number 2").performTextReplacement("+2")
        assertEquals(listOf("cell"), items[1].contexts)
        assertEquals("+2", items[1].number)
    }

    @Test
    fun `removing a row is announced with its field and row number`() {
        var items by mutableStateOf(
            listOf(
                Phone(id = "p1", number = "+1"),
                Phone(id = "p2", number = "+2")
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = PhoneSpec,
                    onChange = { items = it },
                    label = "Phone"
                )
            }
        }
        composeTestRule.onNodeWithContentDescription("Remove phone number 2").performClick()
        assertEquals(listOf("p1"), items.map { it.id })
    }

    @Test
    fun `a label-only email pre-selects a known type in the dropdown`() {
        var items by mutableStateOf(listOf(Email(id = "e1", address = "a@b.c", label = "home")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = EmailSpec,
                    onChange = { items = it },
                    label = "Email"
                )
            }
        }
        // Legacy flat-Type data stores the type in `label`; the dropdown now
        // agrees with the detail screen instead of showing blank.
        composeTestRule.onNodeWithText("Home").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText("Work").performClick()
        assertEquals(listOf("work"), items.single().contexts)
        // The X-ABLabel fallback is preserve-only, not rewritten by a type edit.
        assertEquals("home", items.single().label)
    }

    @Test
    fun `the service name field edits the online service name`() {
        var items by mutableStateOf(
            listOf(
                com.mycorrhizal.crm.model.network.OnlineService(
                    id = "s1",
                    service = "Signal",
                    uri = "@dana"
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = com.mycorrhizal.crm.ui.components.OnlineServiceSpec,
                    onChange = { items = it },
                    label = "Messaging"
                )
            }
        }
        composeTestRule.onNodeWithText("Signal").performTextReplacement("Telegram")
        assertEquals("Telegram", items.firstOrNull()?.service)
        // The handle and id ride along untouched.
        assertEquals("@dana", items.firstOrNull()?.uri)
        assertEquals("s1", items.firstOrNull()?.id)
    }

    @Test
    fun `renders the field label, format example and named add action`() {
        var items by mutableStateOf(listOf(Email(address = "")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = EmailSpec,
                    onChange = { items = it },
                    label = "Email"
                )
            }
        }
        composeTestRule.onNodeWithContentDescription("Email").assertIsDisplayed().performClick()
        // A TextField placeholder appears while the field is focused and empty.
        composeTestRule.onNodeWithText("name@example.com").assertExists()
        composeTestRule.onAllNodesWithText("Value 1").assertCountEquals(0)
        composeTestRule.onNodeWithText("Add email").assertIsDisplayed()
    }

    @Test
    fun `the grammatical gender row labels its free text as Language with a BCP-47 example`() {
        var items by mutableStateOf(listOf(GrammaticalGender(value = "feminine", language = "")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = GrammaticalGenderSpec,
                    onChange = { items = it },
                    label = "Grammatical gender"
                )
            }
        }
        // The free-text box is the language tag, not the gender (the dropdown is).
        composeTestRule.onNodeWithText("Language").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Language").performClick()
        composeTestRule.onNodeWithText("de, fr, es").assertExists()
        composeTestRule.onNodeWithText(
            "BCP-47 language tag; the dropdown is the gender."
        ).assertExists()
        // The dropdown carries the gender value.
        composeTestRule.onNodeWithText("Feminine").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Value 1").assertCountEquals(0)
    }

    // --- T115: Android autofill hints --------------------------------------
    // The contact form's fields (via AutofillOutlinedTextField) advertise a
    // semantics ContentType so the platform Autofill framework can offer a
    // fill. This is Compose's stable (since UI 1.8.0) semantics-based
    // Autofill API -- it replaced the old experimental AutofillNode/
    // LocalAutofillTree API these tests used to drive directly (registering
    // a node, then manually invoking its onFill to simulate a framework
    // fill). The new API has no public equivalent hook: delivery happens
    // through the platform's real AutofillManager/View#autofill() plumbing,
    // which isn't something a Robolectric unit test can trigger. What's left
    // to pin here is the wiring this component controls: the right
    // ContentType lands in the field's semantics, or none does when the spec
    // has no standard hint. `onValueChange` itself is already covered by the
    // plain typing tests above (e.g. "typing a value copies the entry...").

    @Test
    fun `autofill field advertises its content type`() {
        var text by mutableStateOf("")
        composeTestRule.setContent {
            MycorrhizalTheme {
                AutofillOutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = "Given name",
                    contentType = ContentType.PersonFirstName
                )
            }
        }

        composeTestRule.onNodeWithText("Given name")
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentType,
                    ContentType.PersonFirstName
                )
            )
    }

    @Test
    fun `autofill field without a type carries no content type semantics`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                AutofillOutlinedTextField(
                    value = "",
                    onValueChange = {},
                    label = "No hint",
                    contentType = null
                )
            }
        }

        composeTestRule.onNodeWithText("No hint")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentType))
    }

    private fun setEmailEditor(items: List<Email>, onChange: (List<Email>) -> Unit = {}) {
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = EmailSpec,
                    onChange = onChange,
                    label = "Email"
                )
            }
        }
    }

    @Test
    fun `a malformed email shows a non-blocking hint and still reports edits`() {
        val calls = mutableListOf<List<Email>>()
        setEmailEditor(listOf(Email(address = "not-an-email")), onChange = { calls += it })

        composeTestRule.onNodeWithText(
            "Doesn't look like an email address. Please check it."
        ).assertIsDisplayed()
        // Warning only: typing is never blocked or rewritten.
        composeTestRule.onNodeWithContentDescription("Email").performTextReplacement("still-bad")
        assertEquals("still-bad", calls.last().single().address)
    }

    @Test
    fun `a valid or blank email shows no hint`() {
        setEmailEditor(listOf(Email(address = "dana@example.com"), Email(address = "")))

        composeTestRule.onAllNodesWithText(
            "Doesn't look like an email address. Please check it."
        ).assertCountEquals(0)
    }

    @Test
    fun `non-email specs are never checked for an email shape`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = listOf(Phone(number = "not-an-email")),
                    spec = PhoneSpec,
                    onChange = {},
                    label = "Phone"
                )
            }
        }

        composeTestRule.onAllNodesWithText(
            "Doesn't look like an email address. Please check it."
        ).assertCountEquals(0)
    }

    // --- Issue #3874: service suggestions -----------------------------------

    @Test
    fun `service suggestions filter as the user types and choosing one stores its exact name`() {
        var items by mutableStateOf(listOf(OnlineService(service = "")))
        val serviceChanges = mutableListOf<String>()
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = OnlineServiceSpec,
                    onChange = {
                        items = it
                        serviceChanges += it.single().service.orEmpty()
                    },
                    label = "Social profiles",
                    serviceSuggestions = listOf("Signal", "Instagram")
                )
            }
        }
        val serviceField = composeTestRule.onNode(hasText("Service") and hasSetTextAction())
        serviceField.performClick()
        composeTestRule.onNode(hasText("Signal") and hasClickAction()).assertIsDisplayed()
        composeTestRule.onNode(hasText("Instagram") and hasClickAction()).assertIsDisplayed()

        serviceField.performTextReplacement("ins")
        composeTestRule.onNode(hasText("Signal") and hasClickAction()).assertDoesNotExist()
        composeTestRule.onNode(hasText("Instagram") and hasClickAction()).performClick()

        assertEquals("Instagram", items.single().service)
        assertEquals("Instagram", serviceChanges.last())
    }

    @Test
    fun `service suggestions filter case insensitively`() {
        var items by mutableStateOf(listOf(OnlineService(service = "")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = OnlineServiceSpec,
                    onChange = { items = it },
                    label = "Social profiles",
                    serviceSuggestions = listOf("Signal", "Instagram")
                )
            }
        }
        val serviceField = composeTestRule.onNode(hasText("Service") and hasSetTextAction())
        serviceField.performClick()
        serviceField.performTextReplacement("SIG")
        composeTestRule.onNode(hasText("Signal") and hasClickAction()).assertIsDisplayed()
        composeTestRule.onNode(hasText("Instagram") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `typing a service not in the suggestions stays free text and is not replaced`() {
        var items by mutableStateOf(listOf(OnlineService(service = "")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = OnlineServiceSpec,
                    onChange = { items = it },
                    label = "Social profiles",
                    serviceSuggestions = listOf("Signal", "Instagram")
                )
            }
        }
        val serviceField = composeTestRule.onNode(hasText("Service") and hasSetTextAction())
        serviceField.performClick()
        serviceField.performTextReplacement("Mastodon")
        // Moving focus away must not swap the typed service for a suggestion.
        composeTestRule.onNodeWithContentDescription("Address / URL").performClick()

        assertEquals("Mastodon", items.single().service)
        composeTestRule.onNode(hasText("Signal") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun `with no suggestions the service field stays the plain text field`() {
        var items by mutableStateOf(listOf(OnlineService(service = "Signal", uri = "@dana")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = OnlineServiceSpec,
                    onChange = { items = it },
                    label = "Social profiles"
                )
            }
        }
        val serviceField = composeTestRule.onNode(hasText("Service") and hasSetTextAction())
        serviceField.performClick()
        composeTestRule.onAllNodesWithText("Signal").assertCountEquals(1)
        serviceField.performTextReplacement("Telegram")
        assertEquals("Telegram", items.single().service)
    }

    @Test
    fun `specs without a service field ignore suggestions`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = listOf(Email(address = "a@b.c")),
                    spec = EmailSpec,
                    onChange = {},
                    label = "Email",
                    serviceSuggestions = listOf("Signal", "Instagram")
                )
            }
        }
        composeTestRule.onAllNodesWithText("Service").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Signal").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Instagram").assertCountEquals(0)
    }

    @Test
    fun `an open service suggestions menu is screen-reader accessible`() {
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = listOf(OnlineService(service = "")),
                    spec = OnlineServiceSpec,
                    onChange = {},
                    label = "Social profiles",
                    serviceSuggestions = listOf("Signal", "Instagram")
                )
            }
        }
        composeTestRule.onNode(hasText("Service") and hasSetTextAction()).performClick()
        composeTestRule.onNode(hasText("Service") and hasSetTextAction()).assertIsDisplayed()
        composeTestRule.onNode(hasText("Signal") and hasClickAction()).assertIsDisplayed()
        composeTestRule.onNode(hasText("Instagram") and hasClickAction()).assertIsDisplayed()

        // Every interactive node in the open field + menu has an accessible name.
        val unlabelled = composeTestRule.onAllNodes(hasClickAction())
            .fetchSemanticsNodes()
            .filter { node ->
                val hasText = node.config.getOrNull(SemanticsProperties.Text)
                    ?.any { it.text.isNotBlank() } == true
                val hasDescription = node.config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    ?.any { it.isNotBlank() } == true
                !hasText && !hasDescription
            }
        assertTrue("unlabelled interactive nodes: $unlabelled", unlabelled.isEmpty())
    }

    @Test
    fun `typing over a url character by character keeps the stored username`() {
        val types = listOf(
            LinkFieldType(
                id = "x",
                name = "X/Twitter",
                protocol = "https://x.com/{value}",
                category = "social",
                position = 11
            )
        )
        var items by mutableStateOf(
            listOf(
                OnlineService(
                    service = "X/Twitter",
                    uri = "https://x.com/alice",
                    user = "alice"
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = LinkAwareOnlineServiceSpec(types),
                    onChange = { items = it },
                    label = "Social profiles"
                )
            }
        }
        val typed = "https://x.com/bob"
        for (end in 1..typed.length) {
            composeTestRule.onNodeWithContentDescription("Handle or URL")
                .performTextReplacement(typed.substring(0, end))
        }
        assertEquals(
            OnlineService(service = "X/Twitter", uri = typed, user = "alice"),
            items.single()
        )

        composeTestRule.onNodeWithContentDescription("Handle or URL").performTextReplacement("")
        assertEquals(
            OnlineService(service = "X/Twitter", uri = null, user = null),
            items.single()
        )
    }

    @Test
    fun `changing service suggestions keeps the focused service field and its text`() {
        var items by mutableStateOf(listOf(OnlineService(service = "Sign", uri = "alice")))
        var suggestions by mutableStateOf(emptyList<String>())
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = OnlineServiceSpec,
                    onChange = { items = it },
                    label = "Social profiles",
                    serviceSuggestions = suggestions
                )
            }
        }
        val serviceField = composeTestRule.onNode(hasText("Service") and hasSetTextAction())
        serviceField.performClick()
        serviceField.assertIsFocused()

        composeTestRule.runOnIdle { suggestions = listOf("Signal", "Instagram") }
        composeTestRule.waitForIdle()

        composeTestRule.onNode(hasText("Service") and hasSetTextAction())
            .assertIsFocused()
        assertEquals("Sign", items.single().service)
    }

    @Test
    fun `typing a partly matching service name does not move a legacy handle`() {
        val types = listOf(
            LinkFieldType(
                id = "x",
                name = "X/Twitter",
                protocol = "https://x.com/{value}",
                category = "social",
                position = 11
            )
        )
        var items by mutableStateOf(listOf(OnlineService(uri = "alice")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = LinkAwareOnlineServiceSpec(types),
                    onChange = { items = it },
                    label = "Social profiles"
                )
            }
        }
        val serviceField = composeTestRule.onNode(hasText("Service") and hasSetTextAction())
        for (prefix in listOf("X", "Xi", "Xin", "Xing")) {
            serviceField.performTextReplacement(prefix)
        }

        assertEquals(
            OnlineService(service = "Xing", uri = "alice"),
            items.single()
        )
    }

    @Test
    fun `deleting a row then typing edits the next row instead of resurrecting the deleted one`() {
        var items by mutableStateOf(
            listOf(
                Email(id = "a", address = "a@x.y"),
                Email(id = "b", address = "b@x.y"),
                Email(id = "c", address = "c@x.y")
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = EmailSpec,
                    onChange = { items = it },
                    label = "Email"
                )
            }
        }
        composeTestRule.onNodeWithText("b@x.y").performClick()
        composeTestRule.onNodeWithContentDescription("Remove email 2").performClick()
        composeTestRule.onNodeWithText("c@x.y").performTextReplacement("c2@x.y")

        assertEquals(listOf("a", "c"), items.map { it.id })
        assertEquals("c2@x.y", items[1].address)
    }

    @Test
    fun `deleting a row then typing in the service field edits the next row`() {
        var items by mutableStateOf(
            listOf(
                OnlineService(id = "s1", service = "A"),
                OnlineService(id = "s2", service = "B"),
                OnlineService(id = "s3", service = "C")
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = OnlineServiceSpec,
                    onChange = { items = it },
                    label = "Social profiles"
                )
            }
        }
        composeTestRule.onAllNodesWithText("B")[0].performClick()
        composeTestRule.onNodeWithContentDescription("Remove online service 2").performClick()
        composeTestRule.onAllNodesWithText("C")[0].performTextReplacement("C2")

        assertEquals(listOf("s1", "s3"), items.map { it.id })
        assertEquals("C2", items[1].service)
    }

    @Test
    fun `typing after toggling preferred keeps the preferred flag`() {
        var items by mutableStateOf(listOf(Email(id = "e1", address = "a@b.c")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = EmailSpec,
                    onChange = { items = it },
                    label = "Email"
                )
            }
        }
        composeTestRule.onNodeWithText("a@b.c").performClick()
        composeTestRule.onNodeWithText("a@b.c").performTextReplacement("a@b.co")
        composeTestRule.onNodeWithText("Preferred").performClick()
        composeTestRule.onNodeWithText("a@b.co").performTextReplacement("a@b.com")

        assertEquals(1, items.single().pref)
        assertEquals("a@b.com", items.single().address)
    }

    @Test
    fun `clearing a url and typing a new one in the same edit keeps the username`() {
        val types = listOf(
            LinkFieldType(
                id = "x",
                name = "X/Twitter",
                protocol = "https://x.com/{value}",
                category = "social",
                position = 11
            )
        )
        var items by mutableStateOf(
            listOf(
                OnlineService(
                    service = "X/Twitter",
                    uri = "https://x.com/alice",
                    user = "alice"
                )
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = LinkAwareOnlineServiceSpec(types),
                    onChange = { items = it },
                    label = "Social profiles"
                )
            }
        }
        val valueField = composeTestRule.onNodeWithContentDescription("Handle or URL")
        valueField.performClick()
        valueField.performTextReplacement("")
        valueField.performTextReplacement("https://x.com/bob")

        assertEquals(
            OnlineService(service = "X/Twitter", uri = "https://x.com/bob", user = "alice"),
            items.single()
        )
    }

    // --- Issue #3889: label per online-service row kind ----------------------

    @Test
    fun `social and other service rows are labelled handle or url`() {
        val types = listOf(
            LinkFieldType(
                id = "ig",
                name = "Instagram",
                protocol = "https://instagram.com/{value}",
                category = "social",
                position = 1
            )
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = listOf(OnlineService(service = "Instagram", user = "alice")),
                    spec = LinkAwareOnlineServiceSpec(types),
                    onChange = {},
                    label = "Social profiles"
                )
            }
        }
        composeTestRule.onNodeWithText("Handle or URL").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Handle or URL").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Address / URL").assertCountEquals(0)
    }

    @Test
    fun `instant messaging rows keep the address or url label and storage`() {
        var items by mutableStateOf(listOf(OnlineService(service = "Signal", uri = "")))
        composeTestRule.setContent {
            MycorrhizalTheme {
                MultiValueEditor(
                    items = items,
                    spec = OnlineServiceSpec,
                    onChange = { items = it },
                    label = "Instant messaging",
                    serviceSuggestions = listOf("Signal")
                )
            }
        }
        composeTestRule.onNodeWithText("Address / URL").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Handle or URL").assertCountEquals(0)
        composeTestRule.onNodeWithContentDescription("Address / URL")
            .performTextReplacement("alice")
        assertEquals("alice", items.single().uri)
        assertNull(items.single().user)
    }
}
