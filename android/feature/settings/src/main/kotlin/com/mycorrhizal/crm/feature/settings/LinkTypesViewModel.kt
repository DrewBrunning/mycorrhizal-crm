package com.mycorrhizal.crm.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.model.link.OnlineServiceLinks
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.model.network.anyServedFromCache
import com.mycorrhizal.crm.network.ApiError
import com.mycorrhizal.crm.network.toApiErrorOrUnknown
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Issue #3876: client-side template checks shared with the web editor. */
enum class LinkTemplateError { MISSING_PLACEHOLDER, UNSAFE }

data class LinkTypeEditorState(
    val name: String = "",
    val protocol: String = "",
    val category: String = DEFAULT_LINK_TYPE_CATEGORY,
    val icon: String = "",
    val templateError: LinkTemplateError? = null,
    val saveError: ApiError? = null,
    val isEditing: Boolean = false,
    val isSaving: Boolean = false
)

data class LinkTypesUiState(
    val types: List<LinkFieldType> = emptyList(),
    val isLoading: Boolean = false,
    val error: ApiError? = null,
    val showingSavedData: Boolean = false,
    val editor: LinkTypeEditorState? = null,
    val isReordering: Boolean = false,
    val hasLoaded: Boolean = false
) {
    /** Changes are only offered over a list the server has answered and that is not being reread. */
    val canEdit: Boolean get() = hasLoaded && !isLoading && !showingSavedData
}

internal const val DEFAULT_LINK_TYPE_CATEGORY = "messaging"

private const val HTTP_NOT_FOUND = 404

/** Display order of the registry: the three server categories, in this order. */
internal val LINK_TYPE_CATEGORY_ORDER = listOf("messaging", "social", "other")

private val positionOrder = compareBy<LinkFieldType>({ it.position }, { it.name }, { it.id })

/**
 * The visible groups and row order for a registry: Messaging, Social, Other, each ordered by
 * position (then name/id for stable ties). Unknown categories (never produced by the current
 * backend) follow alphabetically rather than being hidden.
 */
internal fun groupedLinkTypes(types: List<LinkFieldType>): List<Pair<String, List<LinkFieldType>>> {
    val known = LINK_TYPE_CATEGORY_ORDER.toSet()
    val canonical = LINK_TYPE_CATEGORY_ORDER.map { category ->
        category to types.filter { it.category == category }.sortedWith(positionOrder)
    }
    val extra = types.filter { it.category !in known }
        .groupBy { it.category }
        .toSortedMap()
        .map { (category, rows) -> category to rows.sortedWith(positionOrder) }
    return (canonical + extra).filter { it.second.isNotEmpty() }
}

/**
 * Issue #3876: Settings > Contacts & fields > Link types, the Android counterpart of web's
 * `LinkFieldTypesSettings.tsx`. The server registry is online-first; a connectivity failure can
 * serve the cached rows, which the screen shows read-only behind the saved-data banner.
 */
@HiltViewModel
class LinkTypesViewModel @Inject constructor(private val repository: LinkFieldTypeRepository) :
    ViewModel() {

    private val _uiState = MutableStateFlow(LinkTypesUiState())
    val uiState: StateFlow<LinkTypesUiState> = _uiState.asStateFlow()

    /** The stored row being edited, or null while adding. Keeps its id and position. */
    private var editing: LinkFieldType? = null

    /** Incremented whenever the open editor is replaced or dismissed, to ignore late saves. */
    private var editorSession = 0L
    private val deletingIds = mutableSetOf<String>()
    private var reorderJob: Job? = null

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            repository.list().fold(
                onSuccess = { types ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasLoaded = true,
                            types = types,
                            error = null,
                            showingSavedData = types.anyServedFromCache()
                        )
                    }
                },
                onFailure = { failure ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasLoaded = false,
                            types = emptyList(),
                            error = failure.toApiErrorOrUnknown(),
                            showingSavedData = false
                        )
                    }
                }
            )
        }
    }

    fun openAdd() {
        if (!_uiState.value.canEdit) return
        editorSession++
        editing = null
        _uiState.update { it.copy(editor = LinkTypeEditorState(), error = null) }
    }

    fun openEdit(type: LinkFieldType) {
        if (!_uiState.value.canEdit) return
        editorSession++
        editing = type
        _uiState.update {
            it.copy(
                editor = LinkTypeEditorState(
                    name = type.name,
                    protocol = type.protocol,
                    category = type.category.ifBlank { DEFAULT_LINK_TYPE_CATEGORY },
                    icon = type.icon.orEmpty(),
                    isEditing = true
                ),
                error = null
            )
        }
    }

    fun closeEditor() {
        editorSession++
        editing = null
        _uiState.update { it.copy(editor = null) }
    }

    fun onNameChange(name: String) {
        updateEditor { it.copy(name = name, saveError = null) }
    }

    fun onProtocolChange(protocol: String) {
        updateEditor { it.copy(protocol = protocol, templateError = null, saveError = null) }
    }

    fun onCategoryChange(category: String) {
        updateEditor { it.copy(category = category, saveError = null) }
    }

    fun onIconChange(icon: String) {
        updateEditor { it.copy(icon = icon, saveError = null) }
    }

    private fun updateEditor(transform: (LinkTypeEditorState) -> LinkTypeEditorState) {
        _uiState.update { state ->
            state.editor?.let { state.copy(editor = transform(it)) } ?: state
        }
    }

    fun save() {
        val state = _uiState.value
        val editor = state.editor ?: return
        if (editor.isSaving || !state.canEdit) return
        val name = editor.name.trim()
        if (name.isEmpty()) return
        val original = editing
        val protocol = editor.protocol.trim()
        val templateError = when {
            protocol.isEmpty() -> null

            !OnlineServiceLinks.isSafeUrl(protocol) -> LinkTemplateError.UNSAFE

            !protocol.contains("{value}") &&
                !(original != null && protocol == original.protocol.trim()) ->
                LinkTemplateError.MISSING_PLACEHOLDER

            else -> null
        }
        if (templateError != null) {
            updateEditor { it.copy(templateError = templateError) }
            return
        }
        val session = editorSession
        updateEditor { it.copy(isSaving = true, saveError = null) }
        viewModelScope.launch {
            // A reorder in flight changes positions, and an update replaces the whole row.
            reorderJob?.join()
            val input = LinkFieldTypeInput(
                name = name,
                protocol = protocol,
                category = editor.category,
                icon = editor.icon.trim().ifEmpty { null },
                position = original?.let { currentPosition(it) }
            )
            val result = if (original != null) {
                repository.update(original.id, input)
            } else {
                repository.create(input)
            }
            result.fold(
                onSuccess = { saved -> onSaved(session, original, saved) },
                onFailure = { onSaveFailed(session, it.toApiErrorOrUnknown()) }
            )
        }
    }

    private fun currentPosition(original: LinkFieldType): Int =
        _uiState.value.types.firstOrNull { it.id == original.id }?.position ?: original.position

    private fun onSaved(session: Long, original: LinkFieldType?, saved: LinkFieldType) {
        if (session == editorSession) editing = null
        _uiState.update { state ->
            val types = if (original != null) {
                state.types.map { if (it.id == original.id) saved else it }
            } else {
                state.types + saved
            }
            val updated = state.copy(types = types, showingSavedData = types.anyServedFromCache())
            if (session == editorSession) updated.copy(editor = null, error = null) else updated
        }
    }

    private fun onSaveFailed(session: Long, error: ApiError) {
        if (session != editorSession) return
        updateEditor { it.copy(isSaving = false, saveError = error) }
        // The row is gone on the server: keep the error on the list too, where Retry reloads it.
        if (error is ApiError.Client && error.code == HTTP_NOT_FOUND) {
            _uiState.update { it.copy(error = error) }
        }
    }

    fun delete(id: String) {
        val state = _uiState.value
        if (!state.canEdit || state.isReordering || !deletingIds.add(id)) return
        _uiState.update { it.copy(error = null) }
        viewModelScope.launch {
            try {
                repository.delete(id).fold(
                    onSuccess = {
                        _uiState.update { state ->
                            val types = state.types.filterNot { it.id == id }
                            state.copy(
                                types = types,
                                error = null,
                                showingSavedData = types.anyServedFromCache()
                            )
                        }
                    },
                    onFailure = { failure ->
                        _uiState.update { it.copy(error = failure.toApiErrorOrUnknown()) }
                    }
                )
            } finally {
                deletingIds.remove(id)
            }
        }
    }

    fun move(id: String, direction: Int) {
        val state = _uiState.value
        // A reorder and a delete would otherwise write over the same, shifting id list.
        if (!state.canEdit || state.isReordering || deletingIds.isNotEmpty()) return
        if (direction != -1 && direction != 1) return
        val groups = groupedLinkTypes(_uiState.value.types)
        val group = groups.firstOrNull { (_, rows) -> rows.any { it.id == id } } ?: return
        val rows = group.second
        val index = rows.indexOfFirst { it.id == id }
        val neighbour = index + direction
        if (index < 0 || neighbour !in rows.indices) return
        val reordered = rows.toMutableList().apply {
            val moved = removeAt(index)
            add(neighbour, moved)
        }
        val ids = groups.flatMap { (category, groupRows) ->
            if (category == group.first) reordered else groupRows
        }.map { it.id }
        _uiState.update { it.copy(error = null, isReordering = true) }
        reorderJob = viewModelScope.launch {
            try {
                repository.reorder(ids).fold(
                    onSuccess = { types ->
                        _uiState.update {
                            it.copy(
                                types = types,
                                error = null,
                                showingSavedData = types.anyServedFromCache()
                            )
                        }
                    },
                    onFailure = { failure ->
                        _uiState.update { it.copy(error = failure.toApiErrorOrUnknown()) }
                    }
                )
            } finally {
                _uiState.update { it.copy(isReordering = false) }
            }
        }
    }

    fun onErrorShown() {
        _uiState.update { it.copy(error = null) }
    }
}
