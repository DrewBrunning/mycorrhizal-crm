package com.mycorrhizal.crm.domain.repository

import com.mycorrhizal.crm.model.network.ContactFieldValuesInput
import com.mycorrhizal.crm.model.network.FieldDefinition
import com.mycorrhizal.crm.model.network.FieldDefinitionInput
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationInput
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationPreview
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationResult
import com.mycorrhizal.crm.model.network.FieldValue

/**
 * Custom field-definition CRUD plus per-contact value read/write (T6/T7 web parity; T84 shipped
 * the Android read-only slice, issue #830 adds the write path). Own file rather than
 * `SettingsRepositories.kt`'s grab-bag, matching `TagRepository`/`CircleRepository`'s precedent:
 * field definitions are read by `feature/contacts` (custom-field value display/editing) as well
 * as written by `feature/settings` (the field-definitions management screen), so this is
 * genuinely cross-cutting, not settings-local. Thin over `ApiClient` — field definitions are
 * per-user config, not offline contact data, so unlike `TagRepository` there is no Room mirror,
 * the same posture `WebhookRepository`/`ApiTokenRepository` take.
 */
interface FieldDefinitionRepository {
    /**
     * The user's ACTIVE field definitions (ADR 0046) — what forms, pickers and detail views offer.
     * With [includeRetired] the Settings view also gets retired rows (`retiredAt` set). Without it
     * a retired row is dropped even if an older/odd server sent one, so no caller can leak it.
     */
    suspend fun list(
        limit: Int? = null,
        includeRetired: Boolean = false
    ): Result<List<FieldDefinition>>

    /** One field definition by id — used to prefill the edit form. */
    suspend fun get(id: String): Result<FieldDefinition>

    /** Create a field definition; 409 on a duplicate (user, key) pair. */
    suspend fun create(input: FieldDefinitionInput): Result<FieldDefinition>

    /** Update a field definition's editable fields (key is immutable; see [FieldDefinitionInput]). */
    suspend fun update(id: String, input: FieldDefinitionInput): Result<FieldDefinition>

    /** Retire a field definition (ADR 0046): hidden from forms, values kept, restorable. */
    suspend fun delete(id: String): Result<Unit>

    /** Restore a retired definition; it returns at the end of the active order, values intact. */
    suspend fun restore(id: String): Result<FieldDefinition>

    /**
     * Permanently delete a RETIRED definition and its values. [confirm] must be the definition's
     * key; the server rejects a mismatch (400) or an active definition (409). Irreversible.
     */
    suspend fun purge(id: String, confirm: String): Result<Unit>

    /** ADR 0046 decision 2: what migrating [id]'s values would do. Writes nothing; never values. */
    suspend fun previewMigration(
        id: String,
        input: FieldDefinitionMigrationInput
    ): Result<FieldDefinitionMigrationPreview>

    /**
     * ADR 0046 decision 2: create the new definition and move the mapped values in one server
     * transaction. The old definition is left as is; retire it separately with [delete].
     */
    suspend fun migrate(
        id: String,
        input: FieldDefinitionMigrationInput
    ): Result<FieldDefinitionMigrationResult>

    /**
     * Persist the full display order (issue #1210). [order] must be every one of the user's
     * definition ids exactly once; the backend rejects an incomplete, duplicated, or foreign set
     * with a 400. Returns the reordered definitions.
     */
    suspend fun reorder(order: List<String>): Result<List<FieldDefinition>>

    /** A contact's current custom-field values. */
    suspend fun contactValues(contactId: Int): Result<List<FieldValue>>

    /** Full-replace a contact's custom-field values — see [ContactFieldValuesInput]'s doc comment. */
    suspend fun replaceContactValues(
        contactId: Int,
        input: ContactFieldValuesInput
    ): Result<List<FieldValue>>
}
