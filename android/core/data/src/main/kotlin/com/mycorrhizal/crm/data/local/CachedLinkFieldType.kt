package com.mycorrhizal.crm.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Local cache of one server link field type (issue #3870). Online-first mirror data. */
@Entity(tableName = "cached_link_field_types")
data class CachedLinkFieldType(
    @PrimaryKey val id: String,
    val name: String,
    val protocol: String,
    val category: String,
    val icon: String? = null,
    val isDefault: Boolean = false,
    val position: Int = 0
)
