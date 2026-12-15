package com.mycorrhizal.crm.feature.settings

import com.mycorrhizal.crm.ui.R

/**
 * Renders the server's masked `params`/`response` summaries as plain indented `key: value` text
 * (#3354). The result is shown in a read-only [androidx.compose.material3.Text], never parsed or
 * interpreted, so a hostile string value cannot become markup or a link.
 */
internal fun renderMaskedSummary(value: Map<String, Any?>?): String {
    if (value.isNullOrEmpty()) return ""
    val out = StringBuilder()
    appendMap(out, value, 0)
    return out.toString().trimEnd()
}

private const val INDENT = "  "

private fun appendMap(out: StringBuilder, map: Map<*, *>, depth: Int) {
    map.forEach { (k, v) ->
        out.append(INDENT.repeat(depth)).append(k.toString()).append(':')
        appendValue(out, v, depth)
    }
}

private fun appendValue(out: StringBuilder, v: Any?, depth: Int) {
    when (v) {
        is Map<*, *> -> if (v.isEmpty()) {
            out.append(" {}\n")
        } else {
            out.append('\n')
            appendMap(out, v, depth + 1)
        }

        is List<*> -> if (v.all { it !is Map<*, *> && it !is List<*> }) {
            out.append(' ').append(v.joinToString(", ", "[", "]") { scalar(it) }).append('\n')
        } else {
            out.append('\n')
            v.forEach { item ->
                out.append(INDENT.repeat(depth + 1)).append('-')
                appendValue(out, item, depth + 1)
            }
        }

        else -> out.append(' ').append(scalar(v)).append('\n')
    }
}

private fun scalar(v: Any?): String = when (v) {
    null -> "null"

    // Moshi decodes every JSON number as a Double; show whole numbers without the ".0".
    is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(
            v
        ) < 1e15
    ) {
        v.toLong().toString()
    } else {
        v.toString()
    }

    else -> v.toString()
}

/** The string resource for a known result value, or null so the caller shows the raw value. */
internal fun mcpResultLabelRes(result: String): Int? = when (result) {
    "succeeded" -> R.string.assistant_activity_result_succeeded
    "refused" -> R.string.assistant_activity_result_refused
    "invalid" -> R.string.assistant_activity_result_invalid
    "error" -> R.string.assistant_activity_result_error
    "interrupted" -> R.string.assistant_activity_result_interrupted
    else -> null
}

/** The string resource for a known reason code; null means "show the unknown-code fallback". */
internal fun mcpReasonLabelRes(code: String): Int? = when (code) {
    "invalid_arguments" -> R.string.assistant_activity_reason_invalid_arguments
    "unknown_tool" -> R.string.assistant_activity_reason_unknown_tool
    "not_served" -> R.string.assistant_activity_reason_not_served
    "not_found" -> R.string.assistant_activity_reason_not_found
    "tool_error" -> R.string.assistant_activity_reason_tool_error
    "internal_error" -> R.string.assistant_activity_reason_internal_error
    "cancelled" -> R.string.assistant_activity_reason_cancelled
    "deadline_exceeded" -> R.string.assistant_activity_reason_deadline_exceeded
    "auth_token_scope_required" -> R.string.assistant_activity_reason_auth_token_scope_required
    "validation_request_failed" -> R.string.assistant_activity_reason_validation_request_failed
    "common_precondition_failed" -> R.string.assistant_activity_reason_common_precondition_failed
    "contact_uid_immutable" -> R.string.assistant_activity_reason_contact_uid_immutable
    "note_requires_content_or_image" -> R.string.assistant_activity_reason_note_requires_content_or_image
    "activity_end_before_start" -> R.string.assistant_activity_reason_activity_end_before_start
    "account_resource_quota_reached" -> R.string.assistant_activity_reason_account_resource_quota_reached
    "common_idempotency_key_too_long" -> R.string.assistant_activity_reason_common_idempotency_key_too_long
    "common_idempotency_key_reused" -> R.string.assistant_activity_reason_common_idempotency_key_reused
    "common_request_in_progress" -> R.string.assistant_activity_reason_common_request_in_progress
    "common_request_result_unavailable" -> R.string.assistant_activity_reason_common_request_result_unavailable
    "common_request_body_unreadable" -> R.string.assistant_activity_reason_common_request_body_unreadable
    else -> null
}
