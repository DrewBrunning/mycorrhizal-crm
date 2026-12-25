package com.mycorrhizal.crm.model.network

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * Issue #3441 / Android #3899: whose birthdays the server lists and reminds about.
 * [mode] is `all`, `include` or `exclude`; an unknown value from a newer server is
 * kept as-is rather than refused, and [circleIds] is always sent (empty for `all`).
 */
@JsonClass(generateAdapter = true)
data class BirthdayFilter(
    val mode: String = "all",
    @Json(name = "circle_ids") val circleIds: List<String> = emptyList()
)
