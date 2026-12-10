package com.mycorrhizal.crm.feature.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import com.mycorrhizal.crm.domain.repository.FieldDefinitionRepository
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationPreview
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationResult
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.ui.theme.MycorrhizalTheme
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Issue #3377: the migration flow through the real [FieldDefinitionFormScreen]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FieldDefinitionMigrationScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val preview = FieldDefinitionMigrationPreview(
        totalValues = 5,
        migrated = 3,
        dropped = 2,
        dropReasons = mapOf("invalid_value" to 2),
        sampleMigratedEntityIds = listOf("mig-1"),
        sampleDroppedEntityIds = listOf("drop-1", "drop-2")
    )

    private fun repo(
        migrate: Result<FieldDefinitionMigrationResult> = Result.success(
            FieldDefinitionMigrationResult(
                newDefinition = FieldDefinition(id = "n1", label = "Coffee order", key = "co_v2"),
                migrated = 3,
                dropped = 2
            )
        ),
        previewResult: Result<FieldDefinitionMigrationPreview> = Result.success(preview)
    ): FieldDefinitionRepository {
        val repository = mockk<FieldDefinitionRepository>()
        coEvery { repository.list(any()) } returns Result.success(emptyList())
        coEvery { repository.get("d1") } returns Result.success(
            FieldDefinition(id = "d1", label = "Coffee order", key = "co", type = "string")
        )
        coEvery { repository.update(any(), any()) } returns Result.failure(
            ApiError.Client(
                400,
                "fallback",
                reason = ErrorReason("contact_field_definition_shape_immutable", emptyMap()),
                details = mapOf("value_count" to 5.0, "incompatible_entity_ids" to listOf("ent-1"))
            )
        )
        coEvery { repository.previewMigration(any(), any()) } returns previewResult
        coEvery { repository.migrate(any(), any()) } returns migrate
        coEvery { repository.delete(any()) } returns Result.success(Unit)
        return repository
    }

    private fun open(repository: FieldDefinitionRepository, onSaved: () -> Unit = {}) {
        val vm = FieldDefinitionFormViewModel(
            repository,
            SavedStateHandle(mapOf("fieldDefinitionId" to "d1"))
        )
        composeTestRule.setContent {
            MycorrhizalTheme {
                FieldDefinitionFormScreen(onSaved = onSaved, onBack = {}, viewModel = vm)
            }
        }
    }

    private fun refuseEdit() {
        composeTestRule.onNodeWithText("Save").performClick()
        composeTestRule.waitForIdle()
    }

    private fun toReview() {
        refuseEdit()
        composeTestRule.onNodeWithTag("migrate-to-new-field").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Review migration").performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `a refused edit shows the reason count and examples with a migrate action`() {
        open(repo())
        refuseEdit()

        composeTestRule.onNodeWithTag("guarded-edit-refusal").assertIsDisplayed()
        composeTestRule.onNodeWithText("5 existing values use this field.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Examples (record IDs): ent-1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Migrate to a new field").assertIsDisplayed()
    }

    @Test
    fun `migrating opens the define step with a suggested key and writes nothing`() {
        val repository = repo()
        open(repository)
        refuseEdit()

        composeTestRule.onNodeWithTag("migrate-to-new-field").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("migration-define-hint").assertIsDisplayed()
        composeTestRule.onNodeWithText("co_v2").assertIsDisplayed()
        composeTestRule.onNodeWithText("Review migration").assertIsDisplayed()
        coVerify(exactly = 0) { repository.previewMigration(any(), any()) }
        coVerify(exactly = 0) { repository.migrate(any(), any()) }
    }

    @Test
    fun `cancelling at define writes nothing and returns to the refused edit`() {
        val repository = repo()
        open(repository)
        refuseEdit()
        composeTestRule.onNodeWithTag("migrate-to-new-field").performScrollTo().performClick()

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("guarded-edit-refusal").assertIsDisplayed()
        coVerify(exactly = 0) { repository.previewMigration(any(), any()) }
        coVerify(exactly = 0) { repository.migrate(any(), any()) }
    }

    @Test
    fun `review shows counts reasons and ids but apply waits for the confirmation`() {
        val repository = repo()
        open(repository)
        toReview()

        composeTestRule.onNodeWithTag("migration-preview").assertIsDisplayed()
        composeTestRule.onNodeWithText("Total values: 5. To migrate: 3. To drop: 2.")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("2 values dropped: the value is not valid for the new field")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Dropped (record IDs): drop-1, drop-2").assertIsDisplayed()
        composeTestRule.onNodeWithText("Migrated (record IDs): mig-1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Migrate values").assertIsNotEnabled()

        composeTestRule.onNodeWithTag("migration-confirm").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Migrate values").assertIsEnabled()
        coVerify(exactly = 0) { repository.migrate(any(), any()) }
    }

    @Test
    fun `review translates the multiple values drop reason`() {
        val multiPreview = preview.copy(dropReasons = mapOf("multiple_values" to 2))
        open(repo(previewResult = Result.success(multiPreview)))
        toReview()

        composeTestRule.onNodeWithText(
            "2 values dropped: the value is a list that does not fit the new single-value field"
        ).assertIsDisplayed()
    }

    @Test
    fun `review falls back to the other drop reason for an unknown code`() {
        // Also exercises the false arm of the multiple_values comparison, which
        // a map containing only invalid_value/multiple_values never reaches.
        val futurePreview = preview.copy(dropReasons = mapOf("some_future_reason" to 2))
        open(repo(previewResult = Result.success(futurePreview)))
        toReview()

        composeTestRule.onNodeWithText("2 values dropped: another reason").assertIsDisplayed()
    }

    @Test
    fun `cancelling at review steps back without applying`() {
        val repository = repo()
        open(repository)
        toReview()

        composeTestRule.onNodeWithContentDescription("Back").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("migration-define-hint").assertIsDisplayed()
        coVerify(exactly = 0) { repository.migrate(any(), any()) }
        coVerify(exactly = 0) { repository.delete(any()) }
    }

    @Test
    fun `editing the mapping marks the preview stale and removes the confirmation`() {
        open(repo())
        toReview()
        composeTestRule.onNodeWithTag("migration-confirm").performScrollTo().performClick()

        composeTestRule.onNodeWithText("Add mapping").performScrollTo().performClick()

        composeTestRule.onNodeWithTag("migration-preview-stale").assertIsDisplayed()
        composeTestRule.onNodeWithTag("migration-confirm").assertDoesNotExist()
        composeTestRule.onNodeWithText("Migrate values").assertIsNotEnabled()
        composeTestRule.onNodeWithContentDescription("Remove mapping 1").assertIsDisplayed()
    }

    @Test
    fun `applying announces completion and offers retire then retires through the shared dialog`() {
        val repository = repo()
        var saved = 0
        open(repository, onSaved = { saved++ })
        toReview()
        composeTestRule.onNodeWithTag("migration-confirm").performScrollTo().performClick()

        composeTestRule.onNodeWithText("Migrate values").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("migration-applied").assertIsDisplayed()
        composeTestRule.onNode(hasText("Created", substring = true)).assertIsDisplayed()
        coVerify(exactly = 0) { repository.delete(any()) }

        composeTestRule.onNodeWithTag("migration-retire-old").performClick()
        composeTestRule.onNodeWithText("Retire custom field?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retire").performClick()
        composeTestRule.waitForIdle()

        coVerify(exactly = 1) { repository.delete("d1") }
        assertEquals(1, saved)
    }

    @Test
    fun `keeping the old field closes without retiring`() {
        val repository = repo()
        var saved = 0
        open(repository, onSaved = { saved++ })
        toReview()
        composeTestRule.onNodeWithTag("migration-confirm").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Migrate values").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("migration-keep-old").performClick()
        composeTestRule.waitForIdle()

        coVerify(exactly = 0) { repository.delete(any()) }
        assertEquals(1, saved)
    }

    @Test
    fun `a server rollback is shown and the review stays`() {
        open(repo(migrate = Result.failure(ApiError.Server(500, "boom"))))
        toReview()
        composeTestRule.onNodeWithTag("migration-confirm").performScrollTo().performClick()

        composeTestRule.onNodeWithText("Migrate values").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("migration-error").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("The migration failed and nothing was changed.")
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("migration-applied").assertDoesNotExist()
    }

    @Test
    fun `a failed preview is shown and apply stays unavailable`() {
        open(repo(previewResult = Result.failure(ApiError.Client(409, "taken"))))
        toReview()

        composeTestRule.onNodeWithText("Could not preview the migration.").assertIsDisplayed()
        composeTestRule.onNodeWithTag("migration-confirm").assertDoesNotExist()
        composeTestRule.onNodeWithText("Migrate values").assertIsNotEnabled()
    }

    @Test
    fun `typing a mapping row keeps both values`() {
        open(repo())
        toReview()
        composeTestRule.onNodeWithText("Add mapping").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Old value").performTextInput("small")
        composeTestRule.onNodeWithText("New value").performTextInput("1")

        composeTestRule.onNodeWithText("small").assertIsDisplayed()
    }
}
