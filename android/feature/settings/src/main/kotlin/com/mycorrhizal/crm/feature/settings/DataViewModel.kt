package com.mycorrhizal.crm.feature.settings

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.BundleBackupRepository
import com.mycorrhizal.crm.domain.repository.ContactRepository
import com.mycorrhizal.crm.domain.repository.ExportRepository
import com.mycorrhizal.crm.domain.repository.RecoveryRepository
import com.mycorrhizal.crm.domain.repository.RelationshipEdgeRepository
import com.mycorrhizal.crm.domain.repository.UnsentSummary
import com.mycorrhizal.crm.model.network.ApplyContactAddressSuggestionInput
import com.mycorrhizal.crm.model.network.ContactAddressSuggestion
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.foldApiError
import com.mycorrhizal.crm.network.toApiError
import com.mycorrhizal.crm.ui.R
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * T104 + address suggestions: the "propose data" screen. Two opt-in engines —
 * graph-inferred relationship suggestions and relationship/household-derived
 * address suggestions — plus the address-suggestion review list with explicit
 * Apply. Nothing is applied automatically; the user confirms each suggestion.
 *
 * Also owns the full-dataset export actions (issue #710, web parity): each
 * format is fetched as raw bytes and handed to the UI once ([DataUiState.
 * exported]) for the share sheet.
 */
data class DataUiState(
    /** ADR 0052: null on a Local profile, where nothing is ever queued. */
    val unsent: UnsentSummary? = null,
    val addressSuggestions: List<ContactAddressSuggestion> = emptyList(),
    val suggestionsLoaded: Boolean = false,
    val suggestionsLoading: Boolean = false,
    val isSuggestingRelationships: Boolean = false,
    /** The in-flight apply key: `contact_uid|address_key`. */
    val applyingKey: String? = null,
    /** Number of relationship edges the last suggest run newly created (null = not yet run). */
    val suggestedRelationshipCount: Int? = null,
    @StringRes val infoRes: Int? = null,
    val infoCount: Int? = null,
    /** True while a dataset export is being fetched. */
    val isExporting: Boolean = false,
    /** One-shot: the finished export, cleared by [DataViewModel.onExportHandled]. */
    val exported: DataExport? = null,
    /**
     * Issue #1264: true when the active profile is a `Local` one that holds no
     * contacts yet — the only state in which "Restore from bundle" is offered
     * (a restore into a populated profile would merge, which is not the
     * backup-recovery flow this entry point is for).
     */
    val canRestoreBundle: Boolean = false,
    val error: ApiError? = null
)

/** One completed dataset export: the bytes plus the format's filename/mime for the share sheet. */
data class DataExport(val kind: DataExportKind, val bytes: ByteArray) {
    val fileName: String = kind.fileName
    val mimeType: String = kind.mimeType
}

/**
 * The exportable formats on the Settings → Data screen. Each maps to one
 * backend endpoint (see ExportRepository) and to the share-sheet filename and
 * MIME type the Android client uses (the server streams the file directly).
 */
enum class DataExportKind(val fileName: String, val mimeType: String) {
    CSV("mycorrhizal-export.csv", "text/csv"),
    VCF3("mycorrhizal-contacts-v3.vcf", "text/vcard"),
    VCF4("mycorrhizal-contacts.vcf", "text/vcard"),
    JSCONTACT("mycorrhizal-contacts.jscontact.json", "application/json"),
    AUDIT_CSV("mycorrhizal-audit.csv", "text/csv"),

    // Issue #835 (T9 field-picker Android parity): the same three formats,
    // produced by CustomExportViewModel with a user-chosen section selection
    // instead of the backend's all-sections default. Reuses this enum (and
    // the DataExport/shareExportFile plumbing) rather than a parallel type.
    CUSTOM_VCF4("mycorrhizal-contacts-custom.vcf", "text/vcard"),
    CUSTOM_VCF3("mycorrhizal-contacts-custom-v3.vcf", "text/vcard"),
    CUSTOM_JSCONTACT("mycorrhizal-contacts-custom.jscontact.json", "application/json")
}

@HiltViewModel
class DataViewModel @Inject constructor(
    private val contactRepository: ContactRepository,
    private val relationshipEdgeRepository: RelationshipEdgeRepository,
    private val exportRepository: ExportRepository,
    private val bundleBackupRepository: BundleBackupRepository,
    recoveryRepository: RecoveryRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(DataUiState())
    val uiState: StateFlow<DataUiState> = _uiState.asStateFlow()

    /** Epoch-millis clock; overridable so tests can pin the export timestamp and file name. */
    internal var nowMillis: () -> Long = System::currentTimeMillis

    init {
        viewModelScope.launch {
            recoveryRepository.observeSummary().collect { summary ->
                _uiState.update { it.copy(unsent = summary) }
            }
        }
        viewModelScope.launch {
            bundleBackupRepository.observeStatus().collect { status ->
                if (!status.isLocalProfile) {
                    _uiState.update { it.copy(canRestoreBundle = false) }
                } else {
                    // A failed probe leaves restore hidden: offering it on a
                    // profile we could not prove empty risks a merge into live data.
                    val empty = contactRepository.listContacts(limit = 1)
                        .map { it.contacts.isEmpty() }
                        .getOrDefault(false)
                    _uiState.update { it.copy(canRestoreBundle = empty) }
                }
            }
        }
    }

    /** T104: run one round of graph inference over confirmed edges. */
    fun suggestRelationships() {
        if (_uiState.value.isSuggestingRelationships) return
        _uiState.update { it.copy(isSuggestingRelationships = true, error = null) }
        viewModelScope.launch {
            relationshipEdgeRepository.suggest().foldApiError(
                onSuccess = { edges ->
                    _uiState.update {
                        it.copy(
                            isSuggestingRelationships = false,
                            suggestedRelationshipCount = edges.size
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            isSuggestingRelationships = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /**
     * 167: run the read-only address-suggestion scan. Nothing is persisted
     * until the user applies a specific suggestion.
     */
    fun scanAddressSuggestions() {
        if (_uiState.value.suggestionsLoading) return
        _uiState.update { it.copy(suggestionsLoading = true, error = null) }
        viewModelScope.launch {
            contactRepository.suggestContactAddresses().foldApiError(
                onSuccess = { suggestions ->
                    _uiState.update {
                        it.copy(
                            suggestionsLoading = false,
                            suggestionsLoaded = true,
                            addressSuggestions = suggestions
                        )
                    }
                },
                onError = { error ->
                    _uiState.update {
                        it.copy(
                            suggestionsLoading = false,
                            error = error
                        )
                    }
                }
            )
        }
    }

    /** Apply one address suggestion and remove it from the list. */
    fun applySuggestion(suggestion: ContactAddressSuggestion) {
        val key = suggestionKey(suggestion)
        if (_uiState.value.applyingKey != null) return
        _uiState.update { it.copy(applyingKey = key, error = null) }
        viewModelScope.launch {
            contactRepository.applyContactAddressSuggestion(
                ApplyContactAddressSuggestionInput(
                    contactVCardUid = suggestion.contactVCardUid,
                    sourceKind = suggestion.sourceKind,
                    sourceId = suggestion.sourceId,
                    addressKey = suggestion.addressKey
                )
            ).foldApiError(
                onSuccess = {
                    _uiState.update { state ->
                        state.copy(
                            applyingKey = null,
                            addressSuggestions = state.addressSuggestions.filterNot {
                                suggestionKey(
                                    it
                                ) == key
                            },
                            infoRes = R.string.data_address_applied
                        )
                    }
                },
                onError = { error ->
                    _uiState.update { it.copy(applyingKey = null, error = error) }
                }
            )
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
    }

    /**
     * Fetches one full-dataset export as bytes and exposes it as a one-shot
     * [DataUiState.exported] for the screen to write out and share. Which
     * repository call runs is a pure function of [kind]; re-entrancy is
     * guarded by [DataUiState.isExporting]. The `CUSTOM_*` kinds are produced
     * only by [CustomExportViewModel] (issue #835) and never passed here —
     * [DataScreen] only ever calls this with the five fixed-selection kinds.
     */
    fun export(kind: DataExportKind) {
        if (_uiState.value.isExporting) return
        _uiState.update { it.copy(isExporting = true, error = null) }
        val fetch: suspend () -> Result<ByteArray> = when (kind) {
            DataExportKind.CSV -> exportRepository::exportDataCsv

            DataExportKind.VCF3 -> {
                { exportRepository.exportContactsVcf(3) }
            }

            DataExportKind.VCF4 -> {
                { exportRepository.exportContactsVcf(null) }
            }

            DataExportKind.JSCONTACT -> exportRepository::exportContactsJsContact

            DataExportKind.AUDIT_CSV -> exportRepository::exportAuditLogCsv

            DataExportKind.CUSTOM_VCF4, DataExportKind.CUSTOM_VCF3, DataExportKind.CUSTOM_JSCONTACT ->
                error("DataViewModel.export() does not handle $kind — use CustomExportViewModel")
        }
        viewModelScope.launch {
            fetch().foldApiError(
                onSuccess = { bytes ->
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            exported = DataExport(kind, bytes)
                        )
                    }
                },
                onError = { error ->
                    _uiState.update { it.copy(isExporting = false, error = error) }
                }
            )
        }
    }

    /** The suggested SAF file name for the account bundle, e.g. `mycorrhizal-account-2026-09-28.json`. */
    fun accountBundleFileName(): String = accountBundleFileName(nowMillis())

    /**
     * Issue #1264: fetches the account bundle and hands the bytes to [write]
     * (the screen's SAF `ACTION_CREATE_DOCUMENT` destination). The last-export
     * timestamp is recorded **only after [write] succeeds** — a bundle that
     * never reached the user's file must not silence the backup reminder.
     */
    fun exportAccountBundle(write: suspend (ByteArray) -> Result<Unit>) {
        if (_uiState.value.isExporting) return
        _uiState.update { it.copy(isExporting = true, error = null) }
        viewModelScope.launch {
            exportRepository.exportAccountBundle().fold(
                onSuccess = { bytes ->
                    val written = write(bytes)
                    if (written.isSuccess) {
                        bundleBackupRepository.recordExport(nowMillis())
                        _uiState.update {
                            it.copy(
                                isExporting = false,
                                infoRes = R.string.data_bundle_exported
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isExporting = false,
                                infoRes = R.string.data_bundle_write_failed
                            )
                        }
                    }
                },
                onFailure = { error ->
                    _uiState.update {
                        it.copy(
                            isExporting = false,
                            error = error.toApiError()
                        )
                    }
                }
            )
        }
    }

    fun onExportHandled() {
        _uiState.update { it.copy(exported = null) }
    }

    fun onInfoShown() {
        _uiState.update { it.copy(infoRes = null, infoCount = null) }
    }

    private fun suggestionKey(suggestion: ContactAddressSuggestion): String =
        "${suggestion.contactVCardUid}|${suggestion.addressKey}"
}

/** `mycorrhizal-account-<yyyy-MM-dd>.json` for the device-local date of [nowMillis]. */
fun accountBundleFileName(nowMillis: Long): String {
    val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(nowMillis))
    return "mycorrhizal-account-$date.json"
}

/** Human label for a relation token in the address-reason line (e.g. "parent_of" -> "parent of"). */
fun relationTokenLabel(token: String?): String = token?.replace('_', ' ')?.trim().orEmpty()
