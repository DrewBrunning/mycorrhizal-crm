package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationInput
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationPreview
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationResult
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.testing.MainDispatcherRule
import com.mycorrhizal.crm.ui.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Issue #3377: ADR 0046 decision 2 migration flow, mirroring web's MigrateFieldDialog. */
class FieldDefinitionMigrationViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = mockk<FieldDefinitionRepository>().also {
        coEvery { it.list(any()) } returns Result.success(emptyList())
        coEvery { it.get("d1") } returns Result.success(
            FieldDefinition(id = "d1", label = "Size", key = "size", type = "string")
        )
    }

    private val preview = FieldDefinitionMigrationPreview(
        totalValues = 5,
        migrated = 3,
        dropped = 2,
        dropReasons = mapOf("invalid_value" to 2),
        sampleMigratedEntityIds = listOf("m1"),
        sampleDroppedEntityIds = listOf("x1", "x2")
    )

    private fun refusal(code: String = "contact_field_definition_shape_immutable") =
        ApiError.Client(
            400,
            "english fallback",
            reason = ErrorReason(code, emptyMap()),
            details = mapOf("value_count" to 5.0, "incompatible_entity_ids" to listOf("a", "b"))
        )

    /** Opens the edit form on `size`, refuses a type change, and returns the view model. */
    private suspend fun TestScope.refusedEdit(): FieldDefinitionFormViewModel {
        coEvery { repository.update(any(), any()) } returns Result.failure(refusal())
        val vm = FieldDefinitionFormViewModel(
            repository,
            SavedStateHandle(mapOf("fieldDefinitionId" to "d1"))
        )
        advanceUntilIdle()
        vm.onTypeChange("number")
        vm.save()
        advanceUntilIdle()
        return vm
    }

    private suspend fun TestScope.reviewing(): FieldDefinitionFormViewModel {
        coEvery { repository.previewMigration(any(), any()) } returns Result.success(preview)
        val vm = refusedEdit()
        vm.startMigration()
        vm.reviewMigration()
        advanceUntilIdle()
        return vm
    }

    @Test
    fun `starting a migration needs a refusal and writes nothing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val plain = FieldDefinitionFormViewModel(
                repository,
                SavedStateHandle(mapOf("fieldDefinitionId" to "d1"))
            )
            advanceUntilIdle()
            plain.startMigration()
            assertNull(plain.uiState.value.migration)

            val vm = refusedEdit()
            vm.startMigration()

            val state = vm.uiState.value
            assertEquals(MigrationStep.Define, state.migration?.step)
            assertEquals("size_v2", state.key)
            assertEquals("size", state.migration?.oldKey)
            assertFalse(state.isKeyLocked)
            coVerify(exactly = 0) { repository.previewMigration(any(), any()) }
            coVerify(exactly = 0) { repository.migrate(any(), any()) }
            coVerify(exactly = 0) { repository.create(any()) }
        }

    @Test
    fun `the new key is editable and the new definition keeps the target`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val input = slot<FieldDefinitionMigrationInput>()
            coEvery { repository.previewMigration("d1", capture(input)) } returns
                Result.success(preview)
            val vm = refusedEdit()
            vm.startMigration()
            vm.onKeyChange("size_numeric")

            vm.reviewMigration()
            advanceUntilIdle()

            assertEquals("size_numeric", input.captured.newDefinition.key)
            assertEquals("contact", input.captured.newDefinition.target)
            assertEquals("number", input.captured.newDefinition.type)
            assertNull(input.captured.mapping)
        }

    @Test
    fun `cancel from define restores the old key and writes nothing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = refusedEdit()
            vm.startMigration()
            vm.onKeyChange("something_else")

            vm.cancelMigration()

            assertNull(vm.uiState.value.migration)
            assertEquals("size", vm.uiState.value.key)
            assertTrue(vm.uiState.value.isKeyLocked)
            coVerify(exactly = 0) { repository.previewMigration(any(), any()) }
            coVerify(exactly = 0) { repository.migrate(any(), any()) }
            coVerify(exactly = 0) { repository.create(any()) }
            coVerify(exactly = 0) { repository.delete(any()) }
        }

    @Test
    fun `reviewing validates the new definition first`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = refusedEdit()
            vm.startMigration()
            vm.onKeyChange("")

            vm.reviewMigration()

            assertEquals(MigrationStep.Define, vm.uiState.value.migration?.step)
            assertEquals(
                R.string.settings_custom_fields_error_key_required,
                vm.uiState.value.errorRes
            )
            coVerify(exactly = 0) { repository.previewMigration(any(), any()) }
        }

    @Test
    fun `review computes a preview and cancel from review writes nothing`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = reviewing()

            val migration = vm.uiState.value.migration!!
            assertEquals(MigrationStep.Review, migration.step)
            assertEquals(preview, migration.preview)
            assertTrue(migration.previewCurrent)
            assertFalse(migration.confirmed)

            vm.cancelMigration()

            assertEquals(MigrationStep.Define, vm.uiState.value.migration?.step)
            assertNull(vm.uiState.value.migration?.preview)
            coVerify(exactly = 0) { repository.migrate(any(), any()) }
            coVerify(exactly = 0) { repository.create(any()) }
        }

    @Test
    fun `apply is refused until the current preview is explicitly confirmed`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = reviewing()

            vm.applyMigration()
            vm.save()
            advanceUntilIdle()

            coVerify(exactly = 0) { repository.migrate(any(), any()) }
            assertFalse(vm.uiState.value.migration!!.canApply)
        }

    @Test
    fun `editing the mapping invalidates the preview and the confirmation`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = reviewing()
            vm.onMigrationConfirmChange(true)
            assertTrue(vm.uiState.value.migration!!.confirmed)

            vm.addMappingRow()
            val id = vm.uiState.value.migration!!.rows.single().id
            assertFalse(vm.uiState.value.migration!!.previewCurrent)
            assertFalse(vm.uiState.value.migration!!.confirmed)

            // Confirming a stale preview is impossible.
            vm.onMigrationConfirmChange(true)
            assertFalse(vm.uiState.value.migration!!.confirmed)

            vm.updateMappingRow(id, "small", "1")
            vm.refreshPreview()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.migration!!.previewCurrent)
            vm.removeMappingRow(id)
            assertTrue(vm.uiState.value.migration!!.rows.isEmpty())
            assertFalse(vm.uiState.value.migration!!.previewCurrent)
        }

    @Test
    fun `the mapping is sent coerced to the new type and preview counts show`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val vm = reviewing()
            val input = slot<FieldDefinitionMigrationInput>()
            coEvery { repository.previewMigration("d1", capture(input)) } returns
                Result.success(preview)
            vm.addMappingRow()
            val id = vm.uiState.value.migration!!.rows.single().id
            vm.updateMappingRow(id, "small", "1")
            vm.refreshPreview()
            advanceUntilIdle()

            assertEquals(mapOf<String, Any?>("small" to 1.0), input.captured.mapping)
        }

    @Test
    fun `a failed preview is shown and nothing can be applied`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val failure = ApiError.Client(409, "x")
            coEvery { repository.previewMigration(any(), any()) } returns Result.failure(failure)
            val vm = refusedEdit()
            vm.startMigration()
            vm.reviewMigration()
            advanceUntilIdle()

            val migration = vm.uiState.value.migration!!
            assertEquals(failure, migration.error)
            assertFalse(migration.errorIsApply)
            assertFalse(migration.previewCurrent)
            assertFalse(migration.isPreviewing)
            vm.onMigrationConfirmChange(true)
            assertFalse(vm.uiState.value.migration!!.canApply)
        }

    @Test
    fun `a confirmed apply creates once and reaches the done step with the result`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val result = FieldDefinitionMigrationResult(
                newDefinition = FieldDefinition(id = "n1", label = "Size", key = "size_v2"),
                migrated = 3,
                dropped = 2
            )
            coEvery { repository.migrate("d1", any()) } returns Result.success(result)
            val vm = reviewing()
            vm.onMigrationConfirmChange(true)

            vm.save()
            vm.applyMigration()
            advanceUntilIdle()

            val migration = vm.uiState.value.migration!!
            assertEquals(MigrationStep.Done, migration.step)
            assertEquals(result, migration.result)
            assertNull(vm.events.value)
            coVerify(exactly = 1) { repository.migrate("d1", any()) }
            // Applying never retires the old field on its own.
            coVerify(exactly = 0) { repository.delete(any()) }
        }

    @Test
    fun `a server rollback is shown and nothing is reported applied`() =
        runTest(mainDispatcherRule.testDispatcher) {
            val failure = ApiError.Server(500, "boom")
            coEvery { repository.migrate(any(), any()) } returns Result.failure(failure)
            val vm = reviewing()
            vm.onMigrationConfirmChange(true)

            vm.applyMigration()
            advanceUntilIdle()

            val migration = vm.uiState.value.migration!!
            assertEquals(MigrationStep.Review, migration.step)
            assertEquals(failure, migration.error)
            assertTrue(migration.errorIsApply)
            assertNull(migration.result)
            assertFalse(migration.isApplying)
            // The confirmation survives so the user can retry.
            assertTrue(migration.confirmed)
        }

    @Test
    fun `retiring the old field after apply closes the form`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.migrate(any(), any()) } returns
                Result.success(FieldDefinitionMigrationResult(migrated = 1))
            coEvery { repository.delete("d1") } returns Result.success(Unit)
            val vm = reviewing()
            vm.onMigrationConfirmChange(true)
            vm.applyMigration()
            advanceUntilIdle()

            vm.retireOldField()
            advanceUntilIdle()

            coVerify(exactly = 1) { repository.delete("d1") }
            assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
        }

    @Test
    fun `a failed retire is shown and keeps the form open`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.migrate(any(), any()) } returns
                Result.success(FieldDefinitionMigrationResult(migrated = 1))
            coEvery { repository.delete(any()) } returns Result.failure(ApiError.Client(404, "x"))
            val vm = reviewing()
            vm.onMigrationConfirmChange(true)
            vm.applyMigration()
            advanceUntilIdle()

            vm.retireOldField()
            advanceUntilIdle()

            assertNotNull(vm.uiState.value.error)
            assertNull(vm.events.value)
            assertFalse(vm.uiState.value.migration!!.isRetiring)
        }

    @Test
    fun `keeping the old field closes without retiring`() =
        runTest(mainDispatcherRule.testDispatcher) {
            coEvery { repository.migrate(any(), any()) } returns
                Result.success(FieldDefinitionMigrationResult(migrated = 1))
            val vm = reviewing()
            vm.keepOldField()
            assertNull(vm.events.value)
            vm.onMigrationConfirmChange(true)
            vm.applyMigration()
            advanceUntilIdle()

            vm.keepOldField()

            assertEquals(FieldDefinitionFormEvent.Saved, vm.events.value)
            coVerify(exactly = 0) { repository.delete(any()) }
        }

    // --- Pure helpers ---

    @Test
    fun `suggested keys bump an existing version suffix`() {
        assertEquals("size_v2", suggestMigrationKey("size"))
        assertEquals("size_v3", suggestMigrationKey("size_v2"))
        assertEquals("a_v10", suggestMigrationKey("a_v9"))
    }

    @Test
    fun `mapping coerces to number boolean and multi and skips blank sources`() {
        val rows = listOf(
            MigrationMappingRow(0, "small", " 1.5 "),
            MigrationMappingRow(1, "  ", "ignored"),
            MigrationMappingRow(2, "tall", "oops")
        )
        assertEquals(
            mapOf<String, Any?>("small" to 1.5, "tall" to "oops"),
            buildMigrationMapping(rows, "number", multi = false)
        )
        assertEquals(
            mapOf<String, Any?>("yes" to true, "no" to listOf(false)),
            buildMigrationMapping(
                listOf(MigrationMappingRow(0, "yes", "true")),
                "boolean",
                multi = false
            ) + buildMigrationMapping(
                listOf(MigrationMappingRow(1, "no", "false")),
                "boolean",
                multi = true
            )
        )
    }

    @Test
    fun `guarded edit details read the count and bound the sample ids`() {
        val details = ApiError.Client(
            400,
            "x",
            reason = ErrorReason(
                "contact_field_definition_constraints_incompatible",
                mapOf("count" to 4)
            ),
            details = mapOf(
                "incompatible_entity_ids" to listOf("1", "2", "3", "4", "5", "6", 7)
            )
        ).guardedEditDetails()

        assertEquals(4, details.count)
        assertEquals(listOf("1", "2", "3", "4", "5"), details.entityIds)
        assertEquals(5, refusal().guardedEditDetails().count)
        assertEquals(
            GuardedEditDetails(0, emptyList()),
            ApiError.Server(500, "x").guardedEditDetails()
        )
    }
}
