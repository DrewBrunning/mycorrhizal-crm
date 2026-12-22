package com.mycorrhizal.crm.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Local cache of one note. Read-only mirror data (ADR 0048 completes the shape). */
@Entity(tableName = "cached_notes")
data class CachedNote(
    @PrimaryKey val id: Int,
    val uuid: String? = null,
    val content: String? = null,
    val date: String? = null,
    /** Nullable: unassigned notes have no contact; lets a contact filter cached notes. */
    val contactId: Int? = null,
    /** ADR 0006/0008 revision for a conditional write when online. */
    val revision: Int? = null,
    val updatedAt: String? = null,
    val deleted: Boolean = false
)
