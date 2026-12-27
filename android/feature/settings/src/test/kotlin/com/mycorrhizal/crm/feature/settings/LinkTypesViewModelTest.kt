package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #3876: Settings > Contacts & fields > Link types. TC numbers are the ticket's. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkTypesViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val abc = listOf(
        linkType("a", position = 0),
        linkType("b", position = 1),
        linkType("c", position = 2)
    )

    private fun test(body: suspend TestScope.() -> Unit) =
        runTest(mainDispatcherRule.testDispatcher) { body() }

    /** A view model whose first load has finished. */
    private fun TestScope.loaded(repository: FakeLinkFieldTypeRepository): LinkTypesViewModel =
        LinkTypesViewModel(repository).also { advanceUntilIdle() }

    private val LinkTypesViewModel.state get() = uiState.value
    private val LinkTypesViewModel.ids get() = state.types.map { it.id }
    private val LinkTypesViewModel.editor
        get() = checkNotNull(state.editor) { "the add/edit dialog is not open" }

    private fun LinkTypesViewModel.fillIn(
        name: String = "Custom",
        template: String = "https://example.com/{value}",
        category: String = "other",
        icon: String = "mdiAt"
    ) {
        onNameChange(name)
        onProtocolChange(template)
        onCategoryChange(category)
        onIconChange(icon)
    }

    // --- Load ------------------------------------------------------------------------------------

    @Test
    fun `opening the screen loads the types and shows loading until they arrive`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply { listGate = gate }
        val vm = loaded(repository)

        assertTrue(vm.state.isLoading)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.isLoading)
        assertEquals(abc, vm.state.types)
        assertNull(vm.state.error)
        assertFalse(vm.state.showingSavedData)
    }

    @Test
    fun `TC15 a failed load with nothing saved is an error, and a retry loads the list`() = test {
        val failure = FakeLinkFieldTypeRepository.noConnection()
        val repository = FakeLinkFieldTypeRepository(abc).apply { listError = failure }
        val vm = loaded(repository)

        assertSame(failure, vm.state.error)
        assertTrue(vm.state.types.isEmpty())
        assertFalse(vm.state.isLoading)

        repository.listError = null
        vm.load()
        advanceUntilIdle()

        assertNull(vm.state.error)
        assertEquals(abc, vm.state.types)
    }

    // --- Offline ---------------------------------------------------------------------------------

    @Test
    fun `TC14 saved types without a connection are listed and marked as saved data`() = test {
        val vm = loaded(FakeLinkFieldTypeRepository(abc).apply { offline = true })

        assertEquals(listOf("a", "b", "c"), vm.ids)
        assertTrue(vm.state.showingSavedData)
        assertNull(vm.state.error)
    }

    @Test
    fun `Add stays closed until a load has succeeded, and opens after Retry`() = test {
        val gate = CompletableDeferred<Unit>()
        val failure = FakeLinkFieldTypeRepository.noConnection()
        val repository = FakeLinkFieldTypeRepository().apply {
            listGate = gate
            listError = failure
        }
        val vm = loaded(repository)

        assertFalse("while loading", vm.state.canEdit)
        vm.openAdd()
        assertNull("no dialog while loading", vm.state.editor)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse("after a failed load", vm.state.canEdit)
        vm.openAdd()
        assertNull("no dialog after a failed load", vm.state.editor)
        assertSame(failure, vm.state.error)

        repository.listError = null
        vm.load()
        advanceUntilIdle()
        assertTrue(vm.state.canEdit)
        vm.openAdd()
        assertNotNull(vm.state.editor)
    }

    @Test
    fun `a save is not sent once the list is no longer current`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)
        vm.openAdd()
        vm.fillIn()

        repository.offline = true
        vm.load()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()

        assertEquals(0, repository.writeCount)
    }

    @Test
    fun `TC14 a reload follows the connection going away and coming back`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        repository.offline = true
        vm.load()
        advanceUntilIdle()
        assertTrue(vm.state.showingSavedData)
        assertEquals(listOf("a", "b", "c"), vm.ids)

        repository.offline = false
        vm.load()
        advanceUntilIdle()
        assertFalse(vm.state.showingSavedData)
        assertEquals(listOf("a", "b", "c"), vm.ids)
    }

    @Test
    fun `a reload refused with 401, 403 or 404 drops cached rows and shows the error`() = test {
        listOf(401, 403, 404).forEach { code ->
            val repository = FakeLinkFieldTypeRepository(abc).apply { offline = true }
            val vm = loaded(repository)
            assertTrue(vm.state.showingSavedData)

            val refusal = FakeLinkFieldTypeRepository.clientError(code)
            repository.offline = false
            repository.listError = refusal
            vm.load()
            advanceUntilIdle()

            assertEquals("HTTP $code", emptyList<String>(), vm.ids)
            assertEquals("HTTP $code", refusal, vm.state.error)
            assertFalse("HTTP $code", vm.state.showingSavedData)
        }
    }

    // --- Reorder ---------------------------------------------------------------------------------

    @Test
    fun `TC3 moving a type down sends every id and shows the list the server answers`() = test {
        val answer = listOf(
            linkType("b", name = "Renamed elsewhere", position = 0),
            linkType("a", position = 1),
            linkType("c", position = 2)
        )
        val repository = FakeLinkFieldTypeRepository(abc).apply { reorderResponse = answer }
        val vm = loaded(repository)

        vm.move("a", 1)
        advanceUntilIdle()

        assertEquals(listOf(listOf("b", "a", "c")), repository.reordered)
        assertEquals(answer, vm.state.types)
        assertNull(vm.state.error)
    }

    @Test
    fun `TC3 moving a type up swaps it with the one above`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        vm.move("c", -1)
        advanceUntilIdle()

        assertEquals(listOf(listOf("a", "c", "b")), repository.reordered)
        assertEquals(listOf("a", "c", "b"), vm.ids)
    }

    /** Positions are global and may interleave; the sent order is the one on screen. */
    private val acrossCategories = listOf(
        linkType("social1", category = "social", position = 0),
        linkType("other1", category = "other", position = 1),
        linkType("message1", category = "messaging", position = 2),
        linkType("social2", category = "social", position = 3),
        linkType("message2", category = "messaging", position = 4)
    )

    @Test
    fun `a move sends the ids of all categories in display order`() = test {
        val repository = FakeLinkFieldTypeRepository(acrossCategories)
        val vm = loaded(repository)

        vm.move("social2", -1)
        advanceUntilIdle()

        assertEquals(
            listOf(listOf("message1", "message2", "social2", "social1", "other1")),
            repository.reordered
        )
    }

    @Test
    fun `a type at the edge of its category does not move into the next one`() = test {
        val repository = FakeLinkFieldTypeRepository(acrossCategories)
        val vm = loaded(repository)

        vm.move("message2", 1)
        vm.move("social1", -1)
        vm.move("message1", -1)
        vm.move("other1", 1)
        advanceUntilIdle()
        assertEquals(emptyList<List<String>>(), repository.reordered)

        // Inside the category it still moves.
        vm.move("message1", 1)
        advanceUntilIdle()
        assertEquals(1, repository.reordered.size)
    }

    @Test
    fun `TC5 a rejected reorder shows the old order again with an error`() = test {
        val rejection = FakeLinkFieldTypeRepository.incompleteOrder()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeError = rejection }
        val vm = loaded(repository)

        vm.move("a", 1)
        advanceUntilIdle()

        assertEquals(1, repository.reordered.size)
        assertEquals(abc, vm.state.types)
        assertSame(rejection, vm.state.error)

        // The next move works again.
        repository.writeError = null
        vm.move("a", 1)
        advanceUntilIdle()
        assertEquals(listOf("b", "a", "c"), vm.ids)
        assertNull(vm.state.error)
    }

    @Test
    fun `a second move is ignored while a reorder is in flight`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeGate = gate }
        val vm = loaded(repository)

        // Two taps before anything runs, then one while the request is out.
        vm.move("a", 1)
        vm.move("a", 1)
        advanceUntilIdle()
        vm.move("c", -1)
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(listOf("b", "a", "c")), repository.reordered)
        assertEquals(listOf("b", "a", "c"), vm.ids)
    }

    @Test
    fun `the state says a reorder is running until it ends`() = test {
        val gate = CompletableDeferred<Unit>()
        val vm = loaded(FakeLinkFieldTypeRepository(abc).apply { writeGate = gate })

        assertFalse(vm.state.isReordering)
        vm.move("a", 1)
        advanceUntilIdle()
        assertTrue(vm.state.isReordering)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.state.isReordering)
    }

    @Test
    fun `an edit saved during a reorder sends the new position`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeGate = gate }
        val vm = loaded(repository)

        vm.move("a", 1)
        advanceUntilIdle()
        vm.openEdit(vm.state.types.first { it.id == "a" })
        vm.onNameChange("Renamed")
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.editor.isSaving)

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(1), repository.updated.map { it.second.position })
        assertEquals(1, vm.state.types.first { it.id == "a" }.position)
        assertNull(vm.state.editor)
    }

    // --- Add -------------------------------------------------------------------------------------

    @Test
    fun `TC6 adding a type creates it with the entered values and lists it`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn("Mastodon", "https://mastodon.social/@{value}", "social", "mdiAt")
        vm.save()
        advanceUntilIdle()

        // No position: the server puts a new type last.
        assertEquals(
            listOf(
                LinkFieldTypeInput(
                    name = "Mastodon",
                    protocol = "https://mastodon.social/@{value}",
                    category = "social",
                    icon = "mdiAt",
                    position = null
                )
            ),
            repository.created
        )
        assertEquals(1, repository.writeCount)
        assertEquals(listOf("a", "b", "c", "Mastodon"), vm.state.types.map { it.name })
        assertNull("the dialog closes after a save", vm.state.editor)
    }

    @Test
    fun `TC10 an empty template is saved`() = test {
        val repository = FakeLinkFieldTypeRepository()
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn(name = "Discord", template = "")
        assertNull(vm.editor.templateError)
        vm.save()
        advanceUntilIdle()

        assertEquals(listOf("Discord" to ""), repository.created.map { it.name to it.protocol })
        assertEquals(listOf(""), vm.state.types.map { it.protocol })
        assertNull(vm.state.editor)
    }

    @Test
    fun `no chosen icon is saved as no icon`() = test {
        val repository = FakeLinkFieldTypeRepository()
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn(icon = "")
        vm.save()
        advanceUntilIdle()

        assertTrue(repository.created.single().icon.isNullOrEmpty())
    }

    @Test
    fun `a double tap on save creates one type`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository().apply { writeGate = gate }
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn()
        vm.save()
        vm.save()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repository.created.size)
        assertEquals(1, vm.state.types.size)
    }

    // --- Validation ------------------------------------------------------------------------------

    /** Enters [template], tries to save, and expects [expected] in the open dialog. */
    private fun TestScope.assertTemplateRefused(template: String, expected: LinkTemplateError) {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn(template = template)
        vm.save()
        advanceUntilIdle()

        assertEquals(template, expected, vm.editor.templateError)
        assertEquals(template, vm.editor.protocol)
        assertEquals("nothing is sent for $template", 0, repository.writeCount)
    }

    @Test
    fun `TC8 a template with a blocked scheme is refused`() = test {
        listOf(
            "javascript:{value}",
            "data:text/html,{value}",
            "vbscript:{value}",
            "file:///{value}",
            "JavaScript:{value}"
        ).forEach { assertTemplateRefused(it, LinkTemplateError.UNSAFE) }
    }

    @Test
    fun `TC9 a template without the placeholder is refused`() = test {
        listOf("https://example.com/", "https://example.com/{user}")
            .forEach { assertTemplateRefused(it, LinkTemplateError.MISSING_PLACEHOLDER) }
    }

    @Test
    fun `TC8 an unsafe template is refused when editing too`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        vm.openEdit(abc[0])
        vm.onProtocolChange("javascript:{value}")
        vm.save()
        advanceUntilIdle()

        assertEquals(LinkTemplateError.UNSAFE, vm.editor.templateError)
        assertEquals(0, repository.writeCount)
    }

    @Test
    fun `correcting a refused template clears the error and saves`() = test {
        val repository = FakeLinkFieldTypeRepository()
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn(template = "https://example.com/")
        vm.save()
        advanceUntilIdle()
        assertNotNull(vm.editor.templateError)

        vm.onProtocolChange("https://example.com/{value}")
        assertNull(vm.editor.templateError)
        vm.save()
        advanceUntilIdle()

        assertEquals(listOf("https://example.com/{value}"), repository.created.map { it.protocol })
    }

    @Test
    fun `app schemes and repeated placeholders are allowed and sent as typed`() = test {
        val templates = listOf("tel:{value}", "https://example.com/{value}?ref={value}")
        val repository = FakeLinkFieldTypeRepository()
        val vm = loaded(repository)

        templates.forEach { template ->
            vm.openAdd()
            vm.fillIn(name = template, template = template)
            vm.save()
            advanceUntilIdle()
        }

        assertEquals(templates, repository.created.map { it.protocol })
    }

    @Test
    fun `a missing name is not sent`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        listOf("", "   ").forEach { name ->
            vm.openAdd()
            vm.fillIn(name = name)
            vm.save()
            advanceUntilIdle()
            assertNotNull("the dialog stays open for \"$name\"", vm.state.editor)
        }
        vm.openEdit(abc[0])
        vm.onNameChange(" ")
        vm.save()
        advanceUntilIdle()

        assertEquals(0, repository.writeCount)
        assertEquals(abc, vm.state.types)
    }

    // --- Edit ------------------------------------------------------------------------------------

    private val whatsApp = linkType(
        id = "wa",
        name = "WhatsApp",
        protocol = "https://wa.me/{value}",
        category = "messaging",
        icon = "mdiWhatsapp",
        isDefault = true,
        position = 4
    )

    @Test
    fun `TC7 renaming a type sends its position and other values unchanged`() = test {
        val repository = FakeLinkFieldTypeRepository(listOf(whatsApp))
        val vm = loaded(repository)

        vm.openEdit(whatsApp)
        vm.onNameChange("WhatsApp Business")
        vm.save()
        advanceUntilIdle()

        assertEquals(
            listOf(
                "wa" to LinkFieldTypeInput(
                    name = "WhatsApp Business",
                    protocol = "https://wa.me/{value}",
                    category = "messaging",
                    icon = "mdiWhatsapp",
                    position = 4
                )
            ),
            repository.updated
        )
        assertEquals(1, repository.writeCount)
        assertEquals(listOf(whatsApp.copy(name = "WhatsApp Business")), vm.state.types)
        assertNull(vm.state.editor)
    }

    @Test
    fun `TC7 changing everything else keeps the position`() = test {
        val repository = FakeLinkFieldTypeRepository(listOf(whatsApp))
        val vm = loaded(repository)

        vm.openEdit(whatsApp)
        vm.fillIn("WhatsApp", "", "other", "mdiAt")
        vm.save()
        advanceUntilIdle()

        assertEquals(
            listOf("wa" to LinkFieldTypeInput("WhatsApp", "", "other", "mdiAt", position = 4)),
            repository.updated
        )
    }

    @Test
    fun `the edit dialog starts with the stored values and add starts without them`() = test {
        val vm = loaded(FakeLinkFieldTypeRepository(listOf(whatsApp)))

        vm.openEdit(whatsApp)
        assertEquals(
            listOf("WhatsApp", "https://wa.me/{value}", "messaging", "mdiWhatsapp"),
            with(vm.editor) { listOf(name, protocol, category, icon) }
        )

        vm.closeEditor()
        assertNull(vm.state.editor)
        vm.openAdd()
        assertEquals(
            listOf("", "", ""),
            with(vm.editor) { listOf(name, protocol, icon) }
        )
    }

    @Test
    fun `a stored template without the placeholder can be saved unchanged when editing`() = test {
        val legacy = linkType(
            id = "legacy",
            name = "Legacy",
            protocol = "https://example.com/",
            position = 0
        )
        val repository = FakeLinkFieldTypeRepository(listOf(legacy))
        val vm = loaded(repository)

        vm.openEdit(legacy)
        vm.onNameChange("Legacy renamed")
        vm.save()
        advanceUntilIdle()

        assertEquals(
            listOf(
                "legacy" to LinkFieldTypeInput(
                    name = "Legacy renamed",
                    protocol = "https://example.com/",
                    category = "messaging",
                    icon = "mdiChatOutline",
                    position = 0
                )
            ),
            repository.updated
        )
        assertNull(vm.state.editor)
    }

    @Test
    fun `an unsafe stored template is still refused when saved unchanged`() = test {
        val unsafe = whatsApp.copy(protocol = "javascript:{value}")
        val repository = FakeLinkFieldTypeRepository(listOf(unsafe))
        val vm = loaded(repository)

        vm.openEdit(unsafe)
        vm.onNameChange("Renamed")
        vm.save()
        advanceUntilIdle()

        assertEquals(LinkTemplateError.UNSAFE, vm.editor.templateError)
        assertEquals(0, repository.writeCount)
    }

    @Test
    fun `name, template and icon are trimmed, and a spaces-only template is empty`() = test {
        val repository = FakeLinkFieldTypeRepository()
        val vm = loaded(repository)

        vm.openAdd()
        vm.onNameChange("  Discord  ")
        vm.onProtocolChange("   ")
        vm.onCategoryChange("other")
        vm.onIconChange("  mdiAt  ")
        assertNull(vm.editor.templateError)
        vm.save()
        advanceUntilIdle()

        assertEquals(
            listOf(LinkFieldTypeInput("Discord", "", "other", "mdiAt", position = null)),
            repository.created
        )
    }

    @Test
    fun `TC12 an icon outside the set is sent back unchanged`() = test {
        val legacy = whatsApp.copy(icon = "mdiNotInTheSet")
        val repository = FakeLinkFieldTypeRepository(listOf(legacy))
        val vm = loaded(repository)

        vm.openEdit(legacy)
        assertEquals("mdiNotInTheSet", vm.editor.icon)
        vm.onNameChange("Renamed")
        vm.save()
        advanceUntilIdle()

        assertEquals(listOf("mdiNotInTheSet"), repository.updated.map { it.second.icon })
    }

    @Test
    fun `TC12 another choice replaces an icon outside the set`() = test {
        val legacy = whatsApp.copy(icon = "mdiNotInTheSet")
        val repository = FakeLinkFieldTypeRepository(listOf(legacy))
        val vm = loaded(repository)

        listOf("mdiAt", "").forEach { icon ->
            vm.openEdit(legacy)
            vm.onIconChange(icon)
            vm.save()
            advanceUntilIdle()
        }

        assertEquals(listOf("mdiAt", ""), repository.updated.map { it.second.icon.orEmpty() })
    }

    // --- Failed saves ----------------------------------------------------------------------------

    @Test
    fun `TC11 a duplicate name keeps the add dialog open with its values`() = test {
        val rejection = FakeLinkFieldTypeRepository.duplicateName()
        val repository = FakeLinkFieldTypeRepository(listOf(whatsApp))
        val vm = loaded(repository)
        repository.writeError = rejection

        vm.openAdd()
        vm.fillIn("WhatsApp", "https://example.com/{value}", "other", "mdiAt")
        vm.save()
        advanceUntilIdle()

        assertSame(rejection, vm.editor.saveError)
        assertEquals(
            listOf("WhatsApp", "https://example.com/{value}", "other", "mdiAt"),
            with(vm.editor) { listOf(name, protocol, category, icon) }
        )
        assertEquals(listOf(whatsApp), vm.state.types)

        // Another name goes through from the same dialog.
        repository.writeError = null
        vm.onNameChange("WhatsApp 2")
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("WhatsApp", "WhatsApp 2"), repository.created.map { it.name })
        assertNull(vm.state.editor)
    }

    @Test
    fun `TC11 a failed update keeps the edit dialog open and still updates on retry`() = test {
        val failure = FakeLinkFieldTypeRepository.noConnection()
        val repository = FakeLinkFieldTypeRepository(listOf(whatsApp))
        val vm = loaded(repository)
        repository.writeError = failure

        vm.openEdit(whatsApp)
        vm.onNameChange("Renamed")
        vm.save()
        advanceUntilIdle()

        assertSame(failure, vm.editor.saveError)
        assertEquals("Renamed", vm.editor.name)
        assertEquals(listOf(whatsApp), vm.state.types)

        repository.writeError = null
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("wa", "wa"), repository.updated.map { it.first })
        assertEquals(emptyList<LinkFieldTypeInput>(), repository.created)
        assertEquals(listOf("Renamed"), vm.state.types.map { it.name })
    }

    @Test
    fun `an error from an earlier dialog is not shown in the next one`() = test {
        val repository = FakeLinkFieldTypeRepository(listOf(whatsApp)).apply {
            writeError = FakeLinkFieldTypeRepository.duplicateName()
        }
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn()
        vm.save()
        advanceUntilIdle()
        vm.closeEditor()
        vm.openEdit(whatsApp)

        assertNull(vm.editor.saveError)
        assertNull(vm.editor.templateError)
    }

    @Test
    fun `a late save success does not close a dialog opened afterwards`() = test {
        val gate = CompletableDeferred<Unit>()
        val other = linkType("other", name = "Other", position = 1)
        val repository = FakeLinkFieldTypeRepository(listOf(whatsApp, other)).apply {
            writeGate = gate
        }
        val vm = loaded(repository)

        vm.openEdit(whatsApp)
        vm.onNameChange("Late")
        vm.save()
        advanceUntilIdle()
        vm.closeEditor()
        vm.openEdit(other)
        vm.onNameChange("Other edited")
        gate.complete(Unit)
        advanceUntilIdle()

        assertNotNull(vm.state.editor)
        assertEquals("Other edited", vm.editor.name)
        assertEquals(listOf("Late", "Other"), vm.state.types.map { it.name }.sorted())

        // The new dialog still edits the stored row rather than creating a second one.
        vm.save()
        advanceUntilIdle()
        assertEquals(listOf("wa", "other"), repository.updated.map { it.first })
        assertEquals(emptyList<LinkFieldTypeInput>(), repository.created)
        assertEquals(
            listOf("Late", "Other edited"),
            vm.state.types.map { it.name }.sorted()
        )
    }

    @Test
    fun `a late save failure is not shown in a dialog opened afterwards`() = test {
        val gate = CompletableDeferred<Unit>()
        val failure = FakeLinkFieldTypeRepository.duplicateName()
        val repository = FakeLinkFieldTypeRepository(listOf(whatsApp)).apply {
            writeGate = gate
            writeError = failure
        }
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn()
        vm.save()
        advanceUntilIdle()
        vm.closeEditor()
        vm.openEdit(whatsApp)
        gate.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.editor.saveError)
        assertNull(vm.state.error)
        assertEquals("WhatsApp", vm.editor.name)
    }

    @Test
    fun `the dialog says a save is running until it ends`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply {
            writeGate = gate
            writeError = FakeLinkFieldTypeRepository.noConnection()
        }
        val vm = loaded(repository)

        vm.openAdd()
        vm.fillIn()
        assertFalse(vm.editor.isSaving)
        vm.save()
        advanceUntilIdle()
        assertTrue(vm.editor.isSaving)

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(vm.editor.isSaving)
    }

    @Test
    fun `editing a type removed elsewhere leaves an error to retry from`() = test {
        val gone = FakeLinkFieldTypeRepository.clientError(404)
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)
        repository.writeError = gone

        vm.openEdit(abc[0])
        vm.save()
        advanceUntilIdle()
        vm.closeEditor()

        assertSame(gone, vm.state.error)
    }

    // --- Guards (issue #4196) --------------------------------------------------------------------

    private fun TestScope.assertDeleteAndMoveRefused(
        vm: LinkTypesViewModel,
        repository: FakeLinkFieldTypeRepository
    ) {
        val before = vm.state

        vm.delete("b")
        vm.move("a", 1)
        advanceUntilIdle()

        assertEquals(emptyList<String>(), repository.deleted)
        assertEquals(emptyList<List<String>>(), repository.reordered)
        assertEquals(before, vm.state)
    }

    @Test
    fun `a read-only cached list refuses delete and move at the view model boundary`() = test {
        val repository = FakeLinkFieldTypeRepository(abc).apply { offline = true }
        val vm = loaded(repository)
        assertTrue(vm.state.showingSavedData)

        assertDeleteAndMoveRefused(vm, repository)
    }

    @Test
    fun `delete and move are refused while a reload is in flight`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)
        repository.listGate = CompletableDeferred()
        vm.load()
        advanceUntilIdle()
        assertTrue(vm.state.isLoading)

        assertDeleteAndMoveRefused(vm, repository)
    }

    @Test
    fun `delete and move are refused after a failed load`() = test {
        val repository = FakeLinkFieldTypeRepository(abc).apply {
            listError = FakeLinkFieldTypeRepository.noConnection()
        }
        val vm = loaded(repository)

        assertDeleteAndMoveRefused(vm, repository)
    }

    @Test
    fun `a read-only list does not open the editor for an existing type`() = test {
        val vm = loaded(FakeLinkFieldTypeRepository(abc).apply { offline = true })

        vm.openEdit(abc[0])

        assertNull(vm.state.editor)
    }

    @Test
    fun `a delete is refused while a reorder is in flight and allowed after it`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeGate = gate }
        val vm = loaded(repository)

        vm.move("a", 1)
        advanceUntilIdle()
        vm.delete("c")
        advanceUntilIdle()

        assertEquals(emptyList<String>(), repository.deleted)
        assertEquals(listOf("a", "b", "c"), vm.ids)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("b", "a", "c"), vm.ids)

        vm.delete("c")
        advanceUntilIdle()
        assertEquals(listOf("c"), repository.deleted)
        assertEquals(listOf("b", "a"), vm.ids)
    }

    @Test
    fun `a move is refused while a delete is in flight and allowed after it`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeGate = gate }
        val vm = loaded(repository)

        vm.delete("c")
        advanceUntilIdle()
        vm.move("a", 1)
        advanceUntilIdle()

        assertEquals(emptyList<List<String>>(), repository.reordered)
        assertFalse(vm.state.isReordering)

        gate.complete(Unit)
        advanceUntilIdle()
        vm.move("a", 1)
        advanceUntilIdle()
        assertEquals(listOf(listOf("b", "a")), repository.reordered)
    }

    @Test
    fun `a failed reorder clears the busy flag and leaves the list usable`() = test {
        val repository = FakeLinkFieldTypeRepository(abc).apply {
            writeError = FakeLinkFieldTypeRepository.noConnection()
        }
        val vm = loaded(repository)

        vm.move("a", 1)
        advanceUntilIdle()
        assertFalse(vm.state.isReordering)
        assertNotNull(vm.state.error)

        repository.writeError = null
        vm.delete("c")
        advanceUntilIdle()
        assertEquals(listOf("a", "b"), vm.ids)
    }

    @Test
    fun `a failed delete leaves the list usable`() = test {
        val repository = FakeLinkFieldTypeRepository(abc).apply {
            writeError = FakeLinkFieldTypeRepository.noConnection()
        }
        val vm = loaded(repository)

        vm.delete("c")
        advanceUntilIdle()
        assertNotNull(vm.state.error)

        repository.writeError = null
        vm.move("a", 1)
        advanceUntilIdle()
        assertEquals(listOf("b", "a", "c"), vm.ids)
    }

    @Test
    fun `a move in no direction sends nothing`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        vm.move("b", 0)
        advanceUntilIdle()

        assertEquals(0, repository.writeCount)
        assertFalse(vm.state.isReordering)
    }

    // --- Delete ----------------------------------------------------------------------------------

    @Test
    fun `TC13 delete removes the type and nothing else`() = test {
        val repository = FakeLinkFieldTypeRepository(abc)
        val vm = loaded(repository)

        vm.delete("b")
        advanceUntilIdle()

        assertEquals(listOf("b"), repository.deleted)
        assertEquals(1, repository.writeCount)
        assertEquals(listOf<LinkFieldType>(abc[0], abc[2]), vm.state.types)
    }

    @Test
    fun `a failed delete keeps the type and shows an error`() = test {
        val failure = FakeLinkFieldTypeRepository.noConnection()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeError = failure }
        val vm = loaded(repository)

        vm.delete("b")
        advanceUntilIdle()

        assertEquals(abc, vm.state.types)
        assertSame(failure, vm.state.error)
    }

    @Test
    fun `a double tap on delete sends one request`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeGate = gate }
        val vm = loaded(repository)

        vm.delete("b")
        vm.delete("b")
        advanceUntilIdle()
        vm.delete("b")
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("b"), repository.deleted)
    }

    @Test
    fun `deleting another type while one delete is in flight is not dropped`() = test {
        val gate = CompletableDeferred<Unit>()
        val repository = FakeLinkFieldTypeRepository(abc).apply { writeGate = gate }
        val vm = loaded(repository)

        vm.delete("a")
        vm.delete("c")
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("a", "c"), repository.deleted)
        assertEquals(listOf("b"), vm.ids)
    }

    @Test
    fun `an action error is cleared once it has been shown`() = test {
        val repository = FakeLinkFieldTypeRepository(abc).apply {
            writeError = FakeLinkFieldTypeRepository.noConnection()
        }
        val vm = loaded(repository)
        vm.delete("b")
        advanceUntilIdle()
        assertNotNull(vm.state.error)

        vm.onErrorShown()

        assertNull(vm.state.error)
    }
}
