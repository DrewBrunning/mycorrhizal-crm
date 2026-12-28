package com.mycorrhizal.crm.domain.repository

import java.util.UUID

/**
 * ADR 0052: a create form's `Idempotency-Key`. The same input submitted again keeps the key, so a
 * retry after a lost answer is the same operation; changed input is a new one.
 */
class FormKey {
    private var submitted: Any? = null
    private var key = ""

    /** The key to submit [input] under. [input] is compared by value. */
    fun forInput(input: Any): String {
        if (input != submitted) {
            submitted = input
            key = UUID.randomUUID().toString()
        }
        return key
    }
}
