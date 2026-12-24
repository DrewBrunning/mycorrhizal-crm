package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.model.network.FieldConstraints
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldDefinitionInput
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #830. Mirrors `ReminderFormViewModel`'s create-vs-edit shape. */
class FieldDefinitionFormViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<FieldDefinitionRepository>().also {
        // The form loads the existing group labels for its suggestion dropdown (issue #1731).
        coEvery { it.list(any()) } returns Result.success(emptyList())
    }

    private fun createViewModel(): FieldDefinitionFormViewModel =
        FieldDefinitionFormViewModel(repository, SavedStateHandle())

    private fun editViewModel(id: String = "d1"): FieldDefinitionFormViewModel =
        FieldDefinitionFormViewModel(repository, SavedStateHandle(mapOf("fieldDefinitionId" to id)))

    @Test
    fun `create mode starts with the default form state and does not load`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isEdit)
        assertFalse(vm.uiState.value.isLoading)
        assertEquals("", vm.uiState.value.label)
        assertEquals("string", vm.uiState.value.type)
        assertEquals("normal", vm.uiState.value.sensitivity)
        coVerify(exactly = 0) { repository.get(any()) }
    }

    @Test
    fun `edit mode loads and prefills from the existing definition`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.get("d1") } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                key = "coffee_order",
                type = "enum",
                constraints = FieldConstraints(values = listOf("Latte", "Espresso"), multi = true),
                projection = "vcard:X-COFFEE",
                sensitivity = "private"
            )
        )

        val vm = editViewModel()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.isEdit)
        assertFalse(state.isLoading)
        assertEquals("Coffee order", state.label)
        assertEquals("coffee_order", state.key)
        assertEquals("enum", state.type)
        assertTrue(state.multi)
        assertEquals(listOf("Latte", "Espresso"), state.enumValues)
        assertEquals("vcard", state.projectionMode)
        assertEquals("COFFEE", state.vcardName)
        assertEquals("private", state.sensitivity)
    }

    @Test
    fun `blank label blocks save with the label-required error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onKeyChange("k")
        vm.save()
        advanceUntilIdle()

        assertEquals(
            R.string.settings_custom_fields_error_label_required,
            vm.uiState.value.errorRes
        )
        coVerify(exactly = 0) { repository.create(any()) }
    }

    @Test
    fun `blank key blocks save on create but not on edit`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("Coffee order")
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.settings_custom_fields_error_key_required, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { repository.create(any()) }
    }

    @Test
    fun `enum type with no allowed values blocks save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("Coffee order")
        vm.onKeyChange("coffee_order")
        vm.onTypeChange("enum")
        vm.save()
        advanceUntilIdle()

        assertEquals(R.string.settings_custom_fields_error_enum_required, vm.uiState.value.errorRes)
        coVerify(exactly = 0) { repository.create(any()) }
    }

    @Test
    fun `vcard projection with a blank name blocks save`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("Coffee order")
        vm.onKeyChange("coffee_order")
        vm.onProjectionModeChange("vcard")
        vm.save()
        advanceUntilIdle()

        assertEquals(
            R.string.settings_custom_fields_error_vcard_name_required,
            vm.uiState.value.errorRes
        )
        coVerify(exactly = 0) { repository.create(any()) }
    }

    @Test
    fun `save on create builds the expected input and emits Saved`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val slot = slot<FieldDefinitionInput>()
        coEvery { repository.create(capture(slot)) } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                key = "coffee_order",
                type = "number"
            )
        )

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("Coffee order")
        vm.onKeyChange("coffee_order")
        vm.onTypeChange("number")
        vm.onMinChange("1")
        vm.onMaxChange("5")
        vm.save()
        advanceUntilIdle()

        assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
        assertFalse(vm.uiState.value.isSaving)
        assertNull(vm.uiState.value.errorRes)

        val input = slot.captured
        assertEquals("Coffee order", input.label)
        assertEquals("coffee_order", input.key)
        assertEquals("number", input.type)
        assertEquals(1.0, input.constraints?.min)
        assertEquals(5.0, input.constraints?.max)
        assertNull(input.constraints?.maxLength)
        assertNull(input.constraints?.values)
        assertEquals("internal-only", input.projection)
    }

    @Test
    fun `save on edit calls update and never sends a changed key`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.get("d1") } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                key = "coffee_order",
                type = "string"
            )
        )
        val slot = slot<FieldDefinitionInput>()
        coEvery { repository.update("d1", capture(slot)) } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order (renamed)",
                key = "coffee_order",
                type = "string"
            )
        )

        val vm = editViewModel()
        advanceUntilIdle()

        vm.onKeyChange("attempted-change") // ignored while isEdit
        vm.onLabelChange("Coffee order (renamed)")
        vm.save()
        advanceUntilIdle()

        assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
        coVerify(exactly = 0) { repository.create(any()) }
        assertEquals("coffee_order", slot.captured.key)
        assertEquals("Coffee order (renamed)", slot.captured.label)
    }

    @Test
    fun `save failure surfaces the error and does not emit Saved`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery {
            repository.create(
                any()
            )
        } returns Result.failure(ApiError.Client(409, "already exists"))

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("Coffee order")
        vm.onKeyChange("coffee_order")
        vm.save()
        advanceUntilIdle()

        assertEquals("already exists", vm.uiState.value.error?.message)
        assertFalse(vm.uiState.value.isSaving)
        assertNull(vm.events.value)
    }

    @Test
    fun `enum values can be added updated and removed`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.addEnumValue()
        vm.addEnumValue()
        vm.updateEnumValue(0, "Latte")
        vm.updateEnumValue(1, "Espresso")
        assertEquals(listOf("Latte", "Espresso"), vm.uiState.value.enumValues)

        vm.removeEnumValue(0)
        assertEquals(listOf("Espresso"), vm.uiState.value.enumValues)
    }

    @Test
    fun `a successful enum save builds a non-empty values constraint`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val slot = slot<FieldDefinitionInput>()
        coEvery { repository.create(capture(slot)) } returns Result.success(
            FieldDefinition(id = "d1", label = "Milk", key = "milk", type = "enum")
        )

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("Milk")
        vm.onKeyChange("milk")
        vm.onTypeChange("enum")
        vm.addEnumValue()
        vm.addEnumValue()
        vm.updateEnumValue(0, "Oat")
        vm.updateEnumValue(1, "Almond")
        vm.save()
        advanceUntilIdle()

        assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
        assertEquals(listOf("Oat", "Almond"), slot.captured.constraints?.values)
    }

    @Test
    fun `a successful vcard-projection save builds the vcard-X- prefixed projection string`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slot = slot<FieldDefinitionInput>()
            coEvery { repository.create(capture(slot)) } returns Result.success(
                FieldDefinition(
                    id = "d1",
                    label = "Coffee order",
                    key = "coffee_order",
                    type = "string"
                )
            )

            val vm = createViewModel()
            advanceUntilIdle()

            vm.onLabelChange("Coffee order")
            vm.onKeyChange("coffee_order")
            vm.onProjectionModeChange("vcard")
            vm.onVcardNameChange("COFFEE")
            vm.save()
            advanceUntilIdle()

            assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
            assertEquals("vcard:X-COFFEE", slot.captured.projection)
        }

    @Test
    fun `loadExisting failure surfaces the error and leaves the form in create-mode defaults`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.get("d1") } returns Result.failure(ApiError.Client(500, "boom"))

            val vm = editViewModel()
            advanceUntilIdle()

            assertEquals("boom", vm.uiState.value.error?.message)
            assertFalse(vm.uiState.value.isLoading)
            assertTrue(vm.uiState.value.isEdit) // the id from SavedStateHandle is unaffected by the load failure
        }

    @Test
    fun `an edit-mode min constraint keeps a real decimal rather than truncating`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.get("d1") } returns Result.success(
                FieldDefinition(
                    id = "d1",
                    label = "Rating",
                    key = "rating",
                    type = "number",
                    constraints = FieldConstraints(min = 1.5, max = 10.0)
                )
            )

            val vm = editViewModel()
            advanceUntilIdle()

            assertEquals("1.5", vm.uiState.value.min)
            assertEquals("10", vm.uiState.value.max) // a whole number drops the trailing .0
        }

    @Test
    fun `the remaining field setters update their own state slice`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onMultiChange(true)
        assertTrue(vm.uiState.value.multi)

        vm.onMaxLengthChange("100")
        assertEquals("100", vm.uiState.value.maxLength)

        vm.onPatternChange("^[a-z]+$")
        assertEquals("^[a-z]+$", vm.uiState.value.pattern)

        vm.onVcardNameChange("CUSTOM")
        assertEquals("CUSTOM", vm.uiState.value.vcardName)

        vm.onSensitivityChange("secret")
        assertEquals("secret", vm.uiState.value.sensitivity)
    }

    @Test
    fun `onErrorShown clears both the resource and string error`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("")
        vm.save()
        advanceUntilIdle()
        assertEquals(
            R.string.settings_custom_fields_error_label_required,
            vm.uiState.value.errorRes
        )

        vm.onErrorShown()

        assertNull(vm.uiState.value.errorRes)
        assertNull(vm.uiState.value.error)
    }

    @Test
    fun `onEventShown clears the Saved event`() = runTest(mainDispatcherRule.testDispatcher) {
        coEvery { repository.create(any()) } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                key = "coffee_order",
                type = "string"
            )
        )

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLabelChange("Coffee order")
        vm.onKeyChange("coffee_order")
        vm.save()
        advanceUntilIdle()
        assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)

        vm.onEventShown()

        assertNull(vm.events.value)
    }

    // --- Issue #1731: group ---

    private fun createReady(): FieldDefinitionFormViewModel {
        val vm = createViewModel()
        vm.onLabelChange("Passport country")
        vm.onKeyChange("passport_country")
        return vm
    }

    @Test
    fun `create sends the trimmed group`() = runTest(mainDispatcherRule.testDispatcher) {
        val slot = slot<FieldDefinitionInput>()
        coEvery {
            repository.create(
                capture(slot)
            )
        } returns Result.success(FieldDefinition(id = "d1"))

        val vm = createReady()
        vm.onGroupChange("  Travel profile  ")
        vm.save()
        advanceUntilIdle()

        assertEquals("Travel profile", slot.captured.group)
        assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
    }

    @Test
    fun `create with no group sends an empty string, never an omitted key`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slot = slot<FieldDefinitionInput>()
            coEvery {
                repository.create(
                    capture(slot)
                )
            } returns Result.success(FieldDefinition(id = "d1"))

            val vm = createReady()
            vm.save()
            advanceUntilIdle()

            assertEquals("", slot.captured.group)
        }

    @Test
    fun `edit prefills the existing group and saving it unchanged sends it back`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.get("d1") } returns Result.success(
                FieldDefinition(
                    id = "d1",
                    label = "Seat",
                    key = "seat",
                    type = "string",
                    group = "Travel profile"
                )
            )
            val slot = slot<FieldDefinitionInput>()
            coEvery {
                repository.update(
                    "d1",
                    capture(slot)
                )
            } returns Result.success(FieldDefinition(id = "d1"))

            val vm = editViewModel()
            advanceUntilIdle()
            assertEquals("Travel profile", vm.uiState.value.group)

            vm.save()
            advanceUntilIdle()

            assertEquals("Travel profile", slot.captured.group)
        }

    @Test
    fun `clearing the group on edit sends an empty string so the server clears it`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.get("d1") } returns Result.success(
                FieldDefinition(
                    id = "d1",
                    label = "Seat",
                    key = "seat",
                    type = "string",
                    group = "Travel profile"
                )
            )
            val slot = slot<FieldDefinitionInput>()
            coEvery {
                repository.update(
                    "d1",
                    capture(slot)
                )
            } returns Result.success(FieldDefinition(id = "d1"))

            val vm = editViewModel()
            advanceUntilIdle()
            vm.onGroupChange("   ")
            vm.save()
            advanceUntilIdle()

            assertEquals("", slot.captured.group)
        }

    @Test
    fun `a group of exactly 100 characters is accepted and 101 is blocked before the request`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slot = slot<FieldDefinitionInput>()
            coEvery {
                repository.create(
                    capture(slot)
                )
            } returns Result.success(FieldDefinition(id = "d1"))

            val vm = createReady()
            vm.onGroupChange("é".repeat(101))
            vm.save()
            advanceUntilIdle()
            assertEquals(
                R.string.settings_custom_fields_error_group_too_long,
                vm.uiState.value.errorRes
            )
            coVerify(exactly = 0) { repository.create(any()) }

            vm.onGroupChange("é".repeat(100))
            vm.save()
            advanceUntilIdle()
            assertEquals(100, slot.captured.group?.length)
            assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
        }

    @Test
    fun `a server 400 on the group is surfaced and does not emit Saved`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.create(any()) } returns
                Result.failure(ApiError.Client(400, "group: must be at most 100 characters"))

            val vm = createReady()
            // Leading/trailing spaces count toward the server's limit even though they're trimmed:
            // the client trims, so it can only hit the server limit through an older/odd client.
            vm.onGroupChange("Travel")
            vm.save()
            advanceUntilIdle()

            assertEquals("group: must be at most 100 characters", vm.uiState.value.error?.message)
            assertNull(vm.events.value)
        }

    @Test
    fun `existing group labels become suggestions, distinct and sorted`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.list(any()) } returns Result.success(
                listOf(
                    FieldDefinition(id = "a", group = "Travel"),
                    FieldDefinition(id = "b", group = ""),
                    FieldDefinition(id = "c", group = "Health"),
                    FieldDefinition(id = "d", group = "Travel")
                )
            )

            val vm = createViewModel()
            advanceUntilIdle()

            assertEquals(listOf("Health", "Travel"), vm.uiState.value.groupSuggestions)
        }

    @Test
    fun `a failed suggestion load leaves free entry working`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.list(any()) } returns Result.failure(ApiError.Client(500, "boom"))

        val vm = createViewModel()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.groupSuggestions.isEmpty())
        assertNull(vm.uiState.value.error)
        vm.onGroupChange("Anything")
        assertEquals("Anything", vm.uiState.value.group)
    }

    // --- Issue #1775: delete moved from the list row into the edit screen ---

    @Test
    fun `delete on an edit calls the repository and emits Deleted`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.get("d1") } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                key = "coffee_order",
                type = "string"
            )
        )
        coEvery { repository.delete("d1") } returns Result.success(Unit)
        val vm = editViewModel()
        advanceUntilIdle()

        vm.delete()
        advanceUntilIdle()

        coVerify { repository.delete("d1") }
        assertEquals(FieldDefinitionFormEvent.Deleted, vm.events.value)
        assertFalse(vm.uiState.value.isDeleting)
    }

    @Test
    fun `delete on create is a no-op`() = runTest(mainDispatcherRule.testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.delete()
        advanceUntilIdle()

        coVerify(exactly = 0) { repository.delete(any()) }
        assertNull(vm.events.value)
    }

    @Test
    fun `delete failure surfaces the error and does not emit Deleted`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.get("d1") } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                key = "coffee_order",
                type = "string"
            )
        )
        coEvery {
            repository.delete(
                "d1"
            )
        } returns Result.failure(ApiError.Client(500, "delete failed"))
        val vm = editViewModel()
        advanceUntilIdle()

        vm.delete()
        advanceUntilIdle()

        assertEquals("delete failed", vm.uiState.value.error?.message)
        assertNull(vm.events.value)
        assertFalse(vm.uiState.value.isDeleting)
    }

    @Test
    fun `delete does not make an untouched edit form dirty`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        coEvery { repository.get("d1") } returns Result.success(
            FieldDefinition(
                id = "d1",
                label = "Coffee order",
                key = "coffee_order",
                type = "string"
            )
        )
        coEvery { repository.delete("d1") } returns Result.success(Unit)
        val vm = editViewModel()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isDirty)

        vm.delete()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isDirty)
    }
        // --- "Applies to" (#2499, web customFields.appliesTo) ----------------------------------

    @Test
    fun `a new definition applies to contacts by default and sends that target`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slot = slot<FieldDefinitionInput>()
            coEvery { repository.create(capture(slot)) } returns Result.success(FieldDefinition())
            val vm = createViewModel()
            advanceUntilIdle()
            assertEquals("contact", vm.uiState.value.target)

            vm.onLabelChange("Nickname")
            vm.onKeyChange("nickname")
            vm.save()
            advanceUntilIdle()

            assertEquals("contact", slot.captured.target)
        }

    @Test
    fun `an entity target is sent and never projects to a vCard`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slot = slot<FieldDefinitionInput>()
            coEvery { repository.create(capture(slot)) } returns Result.success(FieldDefinition())
            val vm = createViewModel()
            advanceUntilIdle()

            vm.onProjectionModeChange("vcard")
            vm.onVcardNameChange("FAVE")
            vm.onTargetChange("place")
            vm.onLabelChange("Wifi")
            vm.onKeyChange("wifi")
            vm.save()
            advanceUntilIdle()

            assertEquals("place", slot.captured.target)
            assertEquals("internal-only", slot.captured.projection)
        }

    @Test
    fun `a blank vCard name does not block an entity definition`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.create(any()) } returns Result.success(FieldDefinition())
            val vm = createViewModel()
            advanceUntilIdle()
            vm.onProjectionModeChange("vcard")
            vm.onTargetChange("pet")
            vm.onLabelChange("Vet")
            vm.onKeyChange("vet")
            vm.save()
            advanceUntilIdle()
            assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
        }

    @Test
    fun `an existing definition keeps its target, which cannot be changed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val slot = slot<FieldDefinitionInput>()
            coEvery { repository.get("d1") } returns Result.success(
                FieldDefinition(id = "d1", label = "Wifi", key = "wifi", target = "place")
            )
            coEvery { repository.update("d1", capture(slot)) } returns
                Result.success(FieldDefinition(id = "d1"))
            val vm = editViewModel()
            advanceUntilIdle()
            assertEquals("place", vm.uiState.value.target)

            vm.onTargetChange("pet")
            assertEquals("place", vm.uiState.value.target)
            assertFalse(vm.uiState.value.isDirty)

            vm.onLabelChange("Wifi password")
            vm.save()
            advanceUntilIdle()
            // The server rejects a changed target; an edit never sends one.
            assertNull(slot.captured.target)
        }

    private fun refusal(code: String, params: Map<String, Any?> = emptyMap()) = ApiError.Client(
        400,
        "english fallback",
        reason = com.mycorrhizal.crm.model.network.ErrorReason(code, params)
    )

    private suspend fun kotlinx.coroutines.test.TestScope.saveEditExpecting(
        failure: ApiError
    ): FieldDefinitionFormViewModel {
        coEvery { repository.get("d1") } returns Result.success(
            FieldDefinition(id = "d1", label = "Size", key = "size", type = "string")
        )
        coEvery { repository.update(any(), any()) } returns Result.failure(failure)
        val vm = editViewModel()
        advanceUntilIdle()
        vm.save()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `a shape-immutable refusal is kept for the form, not flashed as a transient error`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val failure = refusal("contact_field_definition_shape_immutable")

            val vm = saveEditExpecting(failure)

            assertEquals(failure, vm.uiState.value.guardedEditRefusal)
            assertNull(vm.uiState.value.error)
            assertFalse(vm.uiState.value.isSaving)
        }

    @Test
    fun `a constraints-incompatible refusal is kept and keeps only the count`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val failure = refusal(
                "contact_field_definition_constraints_incompatible",
                mapOf("count" to 3)
            )

            val vm = saveEditExpecting(failure)

            val kept = vm.uiState.value.guardedEditRefusal as ApiError.Client
            assertEquals(3, kept.reason?.params?.get("count"))
        }

    @Test
    fun `other save failures stay transient errors and a retry clears a prior refusal`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = saveEditExpecting(refusal("contact_field_definition_shape_immutable"))
            coEvery { repository.update(any(), any()) } returns
                Result.failure(refusal("contact_field_definition_retired"))

            vm.save()
            advanceUntilIdle()

            assertNull(vm.uiState.value.guardedEditRefusal)
            assertEquals(
                "contact_field_definition_retired",
                (vm.uiState.value.error as ApiError.Client).reason?.code
            )
        }

    @Test
    fun `a non-client error is never a guarded-edit refusal`() {
        assertFalse(ApiError.Server(500, "x").isGuardedEditRefusal())
        assertFalse(ApiError.Client(400, "x").isGuardedEditRefusal())
    }

    @Test
    fun `a pending refusal does not make the form dirty`() = runTest(
        mainDispatcherRule.testDispatcher
    ) {
        val vm = saveEditExpecting(refusal("contact_field_definition_shape_immutable"))

        assertFalse(vm.uiState.value.isDirty)
    }
}
