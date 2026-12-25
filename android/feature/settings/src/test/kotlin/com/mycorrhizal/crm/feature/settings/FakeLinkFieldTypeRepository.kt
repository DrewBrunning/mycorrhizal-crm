package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.domain.repository.LinkFieldTypeRepository
import com.mycorrhizal.crm.model.network.ErrorReason
import com.mycorrhizal.crm.model.network.ErrorReasonCode
import com.mycorrhizal.crm.model.network.LinkFieldType
import com.mycorrhizal.crm.model.network.LinkFieldTypeInput
import com.mycorrhizal.crm.network.ApiError
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/**
 * Issue #3876: an in-memory link type registry that answers like the server
 * (`backend/controllers/link_field_type_controller.go`): lists come back sorted by category name,
 * then position; a create without a position goes last; a reorder must name every id exactly once.
 * Every write is recorded before it is answered.
 */
internal class FakeLinkFieldTypeRepository(initial: List<LinkFieldType> = emptyList()) :
    LinkFieldTypeRepository {

    private val rows = MutableStateFlow(initial)
    val stored: List<LinkFieldType> get() = rows.value

    val created = mutableListOf<LinkFieldTypeInput>()
    val updated = mutableListOf<Pair<String, LinkFieldTypeInput>>()
    val deleted = mutableListOf<String>()
    val reordered = mutableListOf<List<String>>()
    val writeCount: Int get() = created.size + updated.size + deleted.size + reordered.size

    /** No connection: [list] answers from the saved rows, flagged; every write fails. */
    var offline = false

    /** Fails every [list] call while set. */
    var listError: ApiError? = null

    /** Fails every write while set. */
    var writeError: ApiError? = null

    /** What the server answers to the next reorders, instead of the plain new order. */
    var reorderResponse: List<LinkFieldType>? = null

    /** While set, [list] waits for it. */
    var listGate: CompletableDeferred<Unit>? = null

    /** While set, writes wait for it after they are recorded. */
    var writeGate: CompletableDeferred<Unit>? = null

    override suspend fun list(): Result<List<LinkFieldType>> {
        listGate?.await()
        listError?.let { return Result.failure(it) }
        if (!offline) return Result.success(serverOrder())
        if (stored.isEmpty()) return Result.failure(noConnection())
        return Result.success(
            stored.sortedBy { it.position }.map { it.copy(servedFromCache = true) }
        )
    }

    override fun observe(): Flow<List<LinkFieldType>> =
        rows.map { types -> types.sortedWith(compareBy({ it.position }, { it.name })) }

    override suspend fun create(input: LinkFieldTypeInput): Result<LinkFieldType> {
        created += input
        return write {
            val type = input.toType(
                id = "new-${created.size}",
                position = input.position ?: ((stored.maxOfOrNull { it.position } ?: -1) + 1)
            )
            rows.value += type
            type
        }
    }

    override suspend fun update(id: String, input: LinkFieldTypeInput): Result<LinkFieldType> {
        updated += id to input
        return write {
            val current = stored.first { it.id == id }
            val type = input.toType(id, input.position ?: current.position, current.isDefault)
            rows.value = stored.map { if (it.id == id) type else it }
            type
        }
    }

    override suspend fun delete(id: String): Result<Unit> {
        deleted += id
        return write { rows.value = stored.filterNot { it.id == id } }
    }

    override suspend fun reorder(ids: List<String>): Result<List<LinkFieldType>> {
        reordered += ids
        if (ids.sorted() != stored.map { it.id }.sorted()) {
            return Result.failure(incompleteOrder())
        }
        return write {
            rows.value = reorderResponse ?: ids.mapIndexed { index, id ->
                stored.first { it.id == id }.copy(position = index)
            }
            serverOrder()
        }
    }

    private fun serverOrder() =
        stored.sortedWith(compareBy({ it.category }, { it.position }, { it.name }))

    private suspend fun <T> write(apply: () -> T): Result<T> {
        writeGate?.await()
        val error = writeError ?: if (offline) noConnection() else null
        return if (error != null) Result.failure(error) else Result.success(apply())
    }

    private fun LinkFieldTypeInput.toType(id: String, position: Int, isDefault: Boolean = false) =
        LinkFieldType(
            id = id,
            name = name,
            protocol = protocol,
            category = category,
            icon = icon,
            isDefault = isDefault,
            position = position
        )

    companion object {
        /** A server text that must never reach the screen. */
        const val RAW_SERVER_TEXT = "raw server text"

        fun noConnection(): ApiError = ApiError.Network(IOException("offline"))

        fun duplicateName(): ApiError = ApiError.Client(
            code = 409,
            body = RAW_SERVER_TEXT,
            reason = ErrorReason(
                ErrorReasonCode.CONTACT_LINK_FIELD_TYPE_ALREADY_EXISTS,
                emptyMap()
            )
        )

        fun clientError(code: Int): ApiError = ApiError.Client(
            code = code,
            body = RAW_SERVER_TEXT
        )

        fun incompleteOrder(): ApiError = ApiError.Client(
            code = 400,
            body = RAW_SERVER_TEXT,
            reason = ErrorReason(ErrorReasonCode.CONTACT_LINK_FIELD_ORDER_INCOMPLETE, emptyMap())
        )
    }
}

internal fun linkType(
    id: String,
    name: String = id,
    protocol: String = "https://example.com/$id/{value}",
    category: String = "messaging",
    icon: String? = "mdiChatOutline",
    isDefault: Boolean = false,
    position: Int = 0
) = LinkFieldType(
    id = id,
    name = name,
    protocol = protocol,
    category = category,
    icon = icon,
    isDefault = isDefault,
    position = position
)
