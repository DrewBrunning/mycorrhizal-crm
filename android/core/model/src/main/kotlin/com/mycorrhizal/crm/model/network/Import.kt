package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class ColumnMapping(
    @Json(name = "csv_column") val csvColumn: String = "",
    @Json(name = "contact_field") val contactField: String = "",
    val group: Int = 0
)

@JsonClass(generateAdapter = true)
data class ImportUploadResponse(
    @Json(name = "session_id") val sessionId: String = "",
    val headers: List<String> = emptyList(),
    @Json(name = "suggested_mappings") val suggestedMappings: List<ColumnMapping> = emptyList(),
    @Json(name = "row_count") val rowCount: Int = 0,
    @Json(name = "sample_data") val sampleData: List<List<String>> = emptyList(),
    /** Issue #2731: file-level notices (e.g. read as Windows-1252); `[]` or absent when none. */
    @Json(name = "file_diagnostics") val fileDiagnostics: List<ImportDiagnostic> = emptyList()
)

/**
 * Request body for `POST /contacts/import/preview` (CSV). Mirrors backend
 * `models.ImportPreviewRequest` and web's `getImportPreview(sessionId,
 * mappings)` — NOT [ImportConfirmRequest]'s `{session_id, actions}` shape,
 * which is a different endpoint's request.
 */
@JsonClass(generateAdapter = true)
data class ImportPreviewRequest(
    @Json(name = "session_id") val sessionId: String,
    val mappings: List<ColumnMapping>,
    // Issue #2135: optional fixed circles/tags for every imported contact; null = key omitted.
    @Json(name = "assign_circle_ids") val assignCircleIds: List<String>? = null,
    @Json(name = "assign_tag_ids") val assignTagIds: List<String>? = null
)

@JsonClass(generateAdapter = true)
data class DuplicateMatch(
    @Json(name = "existing_contact_id") val existingContactId: Long = 0,
    @Json(name = "existing_firstname") val existingFirstname: String? = null,
    @Json(name = "existing_lastname") val existingLastname: String? = null,
    @Json(name = "existing_email") val existingEmail: String? = null,
    @Json(name = "existing_phone") val existingPhone: String? = null,
    @Json(name = "match_reason") val matchReason: String? = null
)

@JsonClass(generateAdapter = true)
data class ImportScalarChange(
    val field: String = "",
    val label: String = "",
    val old: String = "",
    val new: String = ""
)

@JsonClass(generateAdapter = true)
data class ImportAddedValue(val kind: String = "", val value: String = "")

/**
 * T96: exactly what the "Merge" (update) action will change on the matched
 * existing contact — scalars overwritten (incoming-wins-when-non-empty) and
 * multi-valued entries appended (additive). The backend always sends `updated`
 * / `added` as arrays, never null.
 */
@JsonClass(generateAdapter = true)
data class ImportMergeDiff(
    val updated: List<ImportScalarChange> = emptyList(),
    val added: List<ImportAddedValue> = emptyList()
)

/**
 * Issue #2641: one adapter event on an import row — mirrors backend
 * `contactmodel.Diagnostic`. [severity] is `warn` or `info`; [concept] is a
 * correspondence concept id and is omitted by the server when empty; [message]
 * is server-side English text (e.g. the name was taken from the email).
 */
@JsonClass(generateAdapter = true)
data class ImportDiagnostic(
    val severity: String = "",
    val concept: String = "",
    val message: String = ""
)

@JsonClass(generateAdapter = true)
data class ImportRowPreview(
    @Json(name = "row_index") val rowIndex: Int = 0,
    @Json(name = "parsed_contact") val parsedContact: Map<String, Any?> = emptyMap(),
    @Json(name = "validation_errors") val validationErrors: List<String> = emptyList(),
    @Json(name = "duplicate_match") val duplicateMatch: DuplicateMatch? = null,
    @Json(name = "suggested_action") val suggestedAction: String = "add",
    val diagnostics: List<ImportDiagnostic>? = null,
    @Json(name = "merge_diff") val mergeDiff: ImportMergeDiff? = null,
    @Json(name = "batch_duplicate_of") val batchDuplicateOf: Int? = null,
    /**
     * Issue #514: the unknown X-* vCard properties found on this row that can be promoted to
     * custom fields. Absent (null) when the row carried none; never rely on it being non-null.
     */
    @Json(
        name = "custom_field_candidates"
    ) val customFieldCandidates: List<DiscoveredCustomProperty>? = null
)

/**
 * Issue #514: one unknown X-* property found on an imported contact that can become a custom
 * field. Mirrors backend `models.DiscoveredProperty`. [name] is the lowercase vCard property
 * name (e.g. `x-favorite-color`); [matchedDefinitionId] / [matchedDefinitionLabel] are set when
 * an existing definition already projects to `vcard:X-<NAME>` (the export round-trip), in which
 * case the server auto-promotes unless the client sends an explicit decision.
 */
@JsonClass(generateAdapter = true)
data class DiscoveredCustomProperty(
    val name: String = "",
    val value: String = "",
    @Json(name = "matched_definition_id") val matchedDefinitionId: String? = null,
    @Json(name = "matched_definition_label") val matchedDefinitionLabel: String? = null
)

/** [ImportFieldMapping.action] tokens — hand-mirrored from backend `oneof=ignore map create`. */
const val IMPORT_FIELD_ACTION_IGNORE = "ignore"
const val IMPORT_FIELD_ACTION_MAP = "map"
const val IMPORT_FIELD_ACTION_CREATE = "create"

/**
 * Issue #514 / #2183: one decision for a discovered X-* property, sent in the confirm request's
 * `field_mappings`. Mirrors backend `models.ImportFieldMapping`: "ignore" keeps the property in
 * passthrough, "map" promotes it into [fieldDefinitionId] (required), "create" makes a new
 * definition from [label] / [type] (the key and vCard projection are derived server-side).
 */
@JsonClass(generateAdapter = true)
data class ImportFieldMapping(
    @Json(name = "property_name") val propertyName: String,
    val action: String = IMPORT_FIELD_ACTION_IGNORE,
    @Json(name = "field_definition_id") val fieldDefinitionId: String? = null,
    val label: String? = null,
    val type: String? = null
)

@JsonClass(generateAdapter = true)
data class ImportFixedAssignmentItem(val id: String = "", val name: String = "")

/** Issue #2135: present on the preview only when assign_* ids were sent. */
@JsonClass(generateAdapter = true)
data class ImportFixedAssignment(
    val circles: List<ImportFixedAssignmentItem> = emptyList(),
    val tags: List<ImportFixedAssignmentItem> = emptyList(),
    @Json(name = "contact_count") val contactCount: Int = 0,
    /** contact_count x (circles + tags): an upper bound, already-held memberships are skipped. */
    @Json(name = "membership_count") val membershipCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class ImportPreviewResponse(
    @Json(name = "session_id") val sessionId: String = "",
    val rows: List<ImportRowPreview> = emptyList(),
    @Json(name = "total_rows") val totalRows: Int = 0,
    @Json(name = "valid_rows") val validRows: Int = 0,
    @Json(name = "duplicate_count") val duplicateCount: Int = 0,
    @Json(name = "error_count") val errorCount: Int = 0,
    @Json(name = "fixed_assignment") val fixedAssignment: ImportFixedAssignment? = null,
    /** Issue #2731: the upload's file-level notices, echoed on the preview; `[]` when none. */
    @Json(name = "file_diagnostics") val fileDiagnostics: List<ImportDiagnostic> = emptyList()
)

@JsonClass(generateAdapter = true)
data class RowImportAction(@Json(name = "row_index") val rowIndex: Int, val action: String)

@JsonClass(generateAdapter = true)
data class ImportConfirmRequest(
    @Json(name = "session_id") val sessionId: String,
    val actions: List<RowImportAction>,
    @Json(name = "assign_circle_ids") val assignCircleIds: List<String>? = null,
    @Json(name = "assign_tag_ids") val assignTagIds: List<String>? = null,
    /** Issue #2186: corrections to preview rows that failed validation (CSV/VCF/records only). */
    @Json(name = "row_edits") val rowEdits: List<ImportRowEdit>? = null,
    /** Issue #514: custom-field promotion decisions for discovered X-* properties (VCF only). */
    @Json(name = "field_mappings") val fieldMappings: List<ImportFieldMapping>? = null
)

/**
 * Issue #2186: the user's correction to one preview row. Mirrors backend `models.ImportRowEdit`.
 * A null field is left unchanged; a non-null empty email/phone removes the offending entry.
 */
@JsonClass(generateAdapter = true)
data class ImportRowEdit(
    @Json(name = "row_index") val rowIndex: Int,
    val firstname: String? = null,
    val lastname: String? = null,
    val email: String? = null,
    val phone: String? = null,
    /** Issue #2720: repairs (`YYYY-MM-DD` / `--MM-DD`) or, when empty, clears the row's birthday. */
    val birthday: String? = null,
    /** Issue #2720: as [birthday], for the anniversary. */
    val anniversary: String? = null
)

/**
 * Issue #2664 / #2734: body of `POST /contacts/import/cancel`, which discards the caller's own
 * unconfirmed CSV / VCF / JSContact / records import session. The server always answers 200
 * `{"status":"cancelled"}`, so the response is not modelled.
 */
@JsonClass(generateAdapter = true)
data class ImportCancelRequest(@Json(name = "session_id") val sessionId: String)

/** T96: request body for the records-import endpoint (device-contacts path). */
@JsonClass(generateAdapter = true)
data class ImportRecordsRequest(val records: List<ContactRecordInput>)

@JsonClass(generateAdapter = true)
data class ImportResult(
    @Json(name = "total_processed") val totalProcessed: Int = 0,
    val created: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
    val errors: List<String> = emptyList(),
    /** Issue #2187: every skipped or failed row with its reason; `[]` when nothing to report. */
    val issues: List<ImportRowIssue> = emptyList()
)

/**
 * Issue #2187: one row that was not (fully) imported. Mirrors backend `models.ImportRowIssue`;
 * [row] is 1-based. [status] is `"skipped"`, `"failed"` or (issue #2746) `"warning"`: a row that
 * DID import but lost a value, with [concept] (`birthday` | `anniversary`) naming what. It is a
 * plain string so a status a newer server adds decodes instead of throwing; see
 * [ImportIssueStatus].
 */
@JsonClass(generateAdapter = true)
data class ImportRowIssue(
    val row: Int = 0,
    val name: String = "",
    val email: String = "",
    val phone: String = "",
    val status: String = "skipped",
    val reason: String = "",
    /** Issue #2746: the stable key to localize a `warning` by; omitted by the server otherwise. */
    val concept: String = "",
    /** Issue #4427: what a `not_carried` warning is about; blank otherwise. */
    val field: String = "",
    /** The value not carried over; blank in the import history, which never stores it. */
    val value: String = ""
)

/** [ImportRowIssue.status] tokens this client knows; anything else is shown as a neutral note. */
object ImportIssueStatus {
    const val SKIPPED = "skipped"
    const val FAILED = "failed"
    const val WARNING = "warning"
}

/**
 * One persisted import outcome (issue #651), returned newest-first by
 * `GET /contacts/import/history`. Mirrors backend `models.ImportRun` and
 * `frontend/src/api/import.ts`'s `ImportRun` field-for-field.
 */
@JsonClass(generateAdapter = true)
data class ImportRun(
    val id: Long = 0,
    val format: String = "",
    @Json(name = "total_processed") val totalProcessed: Int = 0,
    val created: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
    @Json(name = "error_count") val errorCount: Int = 0,
    /** Issue #2463/#2464: how many per-row issues are stored; 0 for runs recorded before it. */
    @Json(name = "issue_count") val issueCount: Int = 0,
    @Json(name = "created_at") val createdAt: String? = null
)

/**
 * Issue #2464: `GET /contacts/import/history/{id}` — an [ImportRun] plus its stored per-row
 * issues. Mirrors backend `ImportRunDetail`; the server never stores email or phone, so those
 * are always blank on [issues].
 */
@JsonClass(generateAdapter = true)
data class ImportRunDetail(
    val id: Long = 0,
    val format: String = "",
    @Json(name = "total_processed") val totalProcessed: Int = 0,
    val created: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
    @Json(name = "error_count") val errorCount: Int = 0,
    @Json(name = "issue_count") val issueCount: Int = 0,
    @Json(name = "created_at") val createdAt: String? = null,
    val issues: List<ImportRowIssue> = emptyList()
) {
    /** The shape the shared itemized report renders. */
    fun toImportResult() = ImportResult(
        totalProcessed = totalProcessed,
        created = created,
        updated = updated,
        skipped = skipped,
        issues = issues
    )
}

// --- Mycorrhizal account-bundle import source (issues #1260/#1264, ADR 0028) ---
// Mirrors backend/openapi.yaml's MycorrhizalUploadResponse / MonicaImportStatus /
// MonicaPreviewResponse (the shared source-import engine's status + preview shapes).

/** Per-section tally of an uploaded bundle. Section names are the bundle plan's keys. */
@JsonClass(generateAdapter = true)
data class MycorrhizalBundleCounts(
    val contacts: Int = 0,
    val relationships: Int = 0,
    val notes: Int = 0,
    val reminders: Int = 0,
    val activities: Int = 0,
    @Json(name = "life_events") val lifeEvents: Int = 0,
    val gifts: Int = 0,
    val households: Int = 0,
    val circles: Int = 0,
    val tags: Int = 0
)

@JsonClass(generateAdapter = true)
data class MycorrhizalUploadResponse(
    @Json(name = "session_id") val sessionId: String = "",
    val version: Int = 0,
    val totals: MycorrhizalBundleCounts = MycorrhizalBundleCounts()
)

@JsonClass(generateAdapter = true)
data class MycorrhizalFetchRequest(@Json(name = "session_id") val sessionId: String)

/** Outcome of a finished source import: the shared [ImportResult] counts plus graph-entity counts. */
@JsonClass(generateAdapter = true)
data class SourceImportResult(
    @Json(name = "total_processed") val totalProcessed: Int = 0,
    val created: Int = 0,
    val updated: Int = 0,
    val skipped: Int = 0,
    val errors: List<String> = emptyList(),
    @Json(name = "relationships_created") val relationshipsCreated: Int = 0,
    @Json(name = "notes_created") val notesCreated: Int = 0,
    @Json(name = "activities_created") val activitiesCreated: Int = 0,
    @Json(name = "reminders_created") val remindersCreated: Int = 0,
    /** Issue #2463/#2464: every skipped or failed row with its reason; `[]` when none. */
    val issues: List<ImportRowIssue> = emptyList()
) {
    /** The shape the shared itemized report renders. */
    fun toImportResult() = ImportResult(
        totalProcessed = totalProcessed,
        created = created,
        updated = updated,
        skipped = skipped,
        errors = errors,
        issues = issues
    )
}

/**
 * Poll payload for a source-import session. [phase] is one of the backend's
 * `connecting … building_preview, ready, importing, importing_photos, done,
 * failed, cancelled`; [error] is set on `failed`.
 */
@JsonClass(generateAdapter = true)
data class SourceImportStatus(
    @Json(name = "session_id") val sessionId: String = "",
    val phase: String = "",
    @Json(name = "phase_done") val phaseDone: Int = 0,
    @Json(name = "phase_total") val phaseTotal: Int = 0,
    val error: String? = null,
    /**
     * Issue #2735 / #2727, ADR 0038: the #2093 reason code of a failed Meerkat fetch
     * (`meerkat_fetch_unreachable`, `meerkat_fetch_unreadable`, `meerkat_api_error`); present
     * only when [phase] is `failed` and the cause is coded. [error] stays the English fallback.
     */
    @Json(name = "error_reason_code") val errorReasonCode: String? = null,
    @Json(name = "error_reason_params") val errorReasonParams: Map<String, Any?>? = null,
    val result: SourceImportResult? = null
) {
    /** The coded failure, or null when the server sent none (or a blank code). */
    val errorReason: ErrorReason?
        get() = errorReasonCode?.takeIf { it.isNotBlank() }
            ?.let { ErrorReason(it, errorReasonParams.orEmpty()) }

    val isReady: Boolean get() = phase == "ready"
    val isDone: Boolean get() = phase == "done"
    val isFailed: Boolean get() = phase == "failed" || phase == "cancelled"
}

/** One mapping issue the loss report lists before the user commits (issue #442). */
@JsonClass(generateAdapter = true)
data class SourceImportIssue(
    val record: String = "",
    val field: String = "",
    val category: String = "",
    val message: String = ""
)

@JsonClass(generateAdapter = true)
data class SourceImportPreviewResponse(
    @Json(name = "session_id") val sessionId: String = "",
    val rows: List<ImportRowPreview> = emptyList(),
    @Json(name = "total_rows") val totalRows: Int = 0,
    @Json(name = "valid_rows") val validRows: Int = 0,
    @Json(name = "duplicate_count") val duplicateCount: Int = 0,
    @Json(name = "error_count") val errorCount: Int = 0,
    @Json(name = "loss_report") val lossReport: List<SourceImportIssue> = emptyList()
)

// --- Meerkat live-API import source (issue #2013) ---
// Mirrors backend/openapi.yaml's MeerkatConnectRequest / MeerkatConnectResponse /
// MeerkatFetchRequest. The status/preview/confirm/cancel calls reuse the shared
// source-import shapes above.

/**
 * Exactly one of [apiToken] or [username]+[password] is sent. Both are
 * third-party credentials: the server keeps them in memory for the session
 * only, and the client never persists them.
 */
@JsonClass(generateAdapter = true)
data class MeerkatConnectRequest(
    @Json(name = "base_url") val baseUrl: String,
    @Json(name = "api_token") val apiToken: String? = null,
    val username: String? = null,
    val password: String? = null
)

@JsonClass(generateAdapter = true)
data class MeerkatVersionInfo(
    val generation: String = "",
    val supported: Boolean = false,
    /** English fallback for a [reasonCode] this client does not know. */
    val reason: String = "",
    /**
     * Stable, translatable form of [reason]: "meerkat_version_older_than_supported" |
     * "meerkat_version_newer_than_tested"; empty when supported.
     */
    @Json(name = "reason_code") val reasonCode: String = ""
)

@JsonClass(generateAdapter = true)
data class MeerkatEntityCounts(
    val contacts: Int = 0,
    val relationships: Int = 0,
    val notes: Int = 0,
    val activities: Int = 0,
    val reminders: Int = 0
)

@JsonClass(generateAdapter = true)
data class MeerkatSourceUser(
    val id: Long = 0,
    val username: String = "",
    val email: String = "",
    val name: String = "",
    val contacts: Int = 0
)

@JsonClass(generateAdapter = true)
data class MeerkatConnectResponse(
    @Json(name = "session_id") val sessionId: String = "",
    val version: MeerkatVersionInfo = MeerkatVersionInfo(),
    @Json(name = "source_user") val sourceUser: MeerkatSourceUser = MeerkatSourceUser(),
    val totals: MeerkatEntityCounts = MeerkatEntityCounts(),
    @Json(name = "insecure_transport") val insecureTransport: Boolean = false,
    @Json(name = "estimated_fetch_seconds") val estimatedFetchSeconds: Int = 0
)

/** [acceptUntested] is the explicit "try anyway" for a Meerkat version the adapter was not built against. */
@JsonClass(generateAdapter = true)
data class MeerkatFetchRequest(
    @Json(name = "session_id") val sessionId: String,
    @Json(name = "accept_untested") val acceptUntested: Boolean = false
)

// --- Monica live-API import source (issues #549, #2525) ---
// Mirrors backend/models/monica_import.go (MonicaConnectRequest / MonicaConnectResponse /
// MonicaFetchRequest / MonicaEntityCounts). The status/preview/confirm/cancel calls reuse
// the shared source-import shapes above.

/**
 * The Monica instance address and API token. The token is third-party credential
 * material: it is sent once, the server keeps it in memory for the session only, and
 * the client never logs or persists it.
 */
@JsonClass(generateAdapter = true)
data class MonicaConnectRequest(
    @Json(name = "base_url") val baseUrl: String,
    @Json(name = "api_token") val apiToken: String
)

@JsonClass(generateAdapter = true)
data class MonicaEntityCounts(
    val contacts: Int = 0,
    val activities: Int = 0,
    val notes: Int = 0,
    val reminders: Int = 0,
    val calls: Int = 0,
    val tasks: Int = 0,
    val gifts: Int = 0,
    val debts: Int = 0
)

@JsonClass(generateAdapter = true)
data class MonicaConnectResponse(
    @Json(name = "session_id") val sessionId: String = "",
    val totals: MonicaEntityCounts = MonicaEntityCounts(),
    @Json(name = "estimated_fetch_seconds") val estimatedFetchSeconds: Int = 0
)

/** Both toggles default on, as on web; they only change what the background fetch pulls. */
@JsonClass(generateAdapter = true)
data class MonicaFetchRequest(
    @Json(name = "session_id") val sessionId: String,
    @Json(name = "include_relationships") val includeRelationships: Boolean = true,
    @Json(name = "include_extras") val includeExtras: Boolean = true
)
