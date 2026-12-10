package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationPreview
import com.mycorrhizal.crm.model.network.FieldDefinitionMigrationResult
import com.mycorrhizal.crm.network.ApiError

// ADR 0046 decision 2 (issue #3377): the breaking-change path for a custom field. Mirrors the web
// flow in `frontend/src/components/MigrateFieldDialog.tsx` and `utils/customFieldMigration.ts`.
// Nothing here writes until the explicit confirm on the review step; preview is read-only and the
// server returns counts and bounded entity ids, never stored values.

/** The server already bounds samples (5); the UI re-bounds them so a larger payload cannot flood it. */
const val MIGRATION_MAX_SAMPLE_IDS = 5

/** The migration drop reason the server reports for a value the new definition rejects. */
const val MIGRATION_DROP_INVALID_VALUE = "invalid_value"

/** The migration drop reason the server reports when a multi-valued field must become single. */
const val MIGRATION_DROP_MULTIPLE_VALUES = "multiple_values"

enum class MigrationStep {
    /** Editing the new definition (the form in migration mode). */
    Define,

    /** Mapping, read-only preview and the explicit confirmation. */
    Review,

    /** Applied; offering to retire the old field. */
    Done
}

/** One old→new value mapping row in the review step. [id] is a stable key for the list. */
data class MigrationMappingRow(val id: Int, val from: String, val to: String)

data class FieldMigrationState(
    val oldId: String,
    val oldLabel: String,
    val oldKey: String,
    val step: MigrationStep = MigrationStep.Define,
    val rows: List<MigrationMappingRow> = emptyList(),
    val nextRowId: Int = 0,
    val preview: FieldDefinitionMigrationPreview? = null,
    /** True only while [preview] was computed for the current mapping; confirm requires it. */
    val previewCurrent: Boolean = false,
    val isPreviewing: Boolean = false,
    val isApplying: Boolean = false,
    val confirmed: Boolean = false,
    /** A preview or apply failure; shown on the review step, nothing is reported as applied. */
    val error: ApiError? = null,
    val errorIsApply: Boolean = false,
    val result: FieldDefinitionMigrationResult? = null,
    val isRetiring: Boolean = false
) {
    /** Apply needs a current preview the user has explicitly confirmed, and nothing in flight. */
    val canApply: Boolean
        get() = step == MigrationStep.Review && confirmed && previewCurrent &&
            !isPreviewing && !isApplying
}

/** The two ADR 0046 refusal details the screen shows: a count and bounded entity ids, no values. */
data class GuardedEditDetails(val count: Int, val entityIds: List<String>)

/** Reads the count and bounded sample ids from a guarded-edit refusal; never any stored value. */
fun ApiError.guardedEditDetails(): GuardedEditDetails {
    val client = this as? ApiError.Client ?: return GuardedEditDetails(0, emptyList())
    val details = client.details.orEmpty()
    val code = client.reason?.code
    val raw = if (code == ErrorReasonCode.CONTACT_FIELD_DEFINITION_SHAPE_IMMUTABLE) {
        details["value_count"]
    } else {
        details["incompatible_count"]
    }
    val count = (raw as? Number)?.toInt()
        ?: (client.reason?.params?.get("count") as? Number)?.toInt()
        ?: 0
    val ids = (details["incompatible_entity_ids"] as? List<*>).orEmpty()
        .filterIsInstance<String>()
        .take(MIGRATION_MAX_SAMPLE_IDS)
    return GuardedEditDetails(count, ids)
}

/**
 * A starting key for the new definition: the old key plus a version suffix (`size` → `size_v2`,
 * `size_v2` → `size_v3`).
 */
fun suggestMigrationKey(oldKey: String): String {
    val match = Regex("^(.*)_v(\\d+)$").find(oldKey)
    if (match != null) {
        val next = (match.groupValues[2].toLongOrNull() ?: 1L) + 1
        return "${match.groupValues[1]}_v$next"
    }
    return "${oldKey}_v2"
}

/**
 * Builds the wire `mapping` from the editor rows. Rows with a blank source are ignored. The target
 * text is coerced to the new definition's value type (a number/boolean field receives a JSON
 * number/boolean, a multi field an array); anything that cannot be coerced is sent as text and the
 * server's preview reports it as dropped rather than the UI guessing.
 */
fun buildMigrationMapping(
    rows: List<MigrationMappingRow>,
    type: String,
    multi: Boolean
): Map<String, Any?> {
    val mapping = LinkedHashMap<String, Any?>()
    for (row in rows) {
        if (row.from.isBlank()) continue
        val scalar: Any = when {
            type == "number" && row.to.isNotBlank() && row.to.trim().toDoubleOrNull() != null ->
                row.to.trim().toDouble()

            type == "boolean" && (row.to == "true" || row.to == "false") -> row.to == "true"

            else -> row.to
        }
        mapping[row.from] = if (multi) listOf(scalar) else scalar
    }
    return mapping
}
