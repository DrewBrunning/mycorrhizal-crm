package com.mycorrhizal.crm.model

/**
 * Issue #4339: what an account bundle could not carry, so it exists only at the
 * source. A null count means the server did not say, which is not the same as 0.
 */
data class LeftBehind(
    val attachments: Int? = null,
    val photos: Int? = null,
    val images: Int? = null
)
