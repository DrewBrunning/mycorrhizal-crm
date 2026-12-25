package com.mycorrhizal.crm.ui.util

import kotlin.math.ln
import kotlin.math.pow

/**
 * B/KB/MB/GB/TB formatting for sizes (mirrors web's `formatFileSize`). Shared by
 * the file pickers and the admin System status storage section (issue #3903).
 * Non-positive sizes format as "0 B"; callers that show a shrinking delta pass
 * the absolute size and add their own sign.
 */
fun formatFileSize(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    val exponent = (ln(bytes.toDouble()) / ln(1024.0)).toInt().coerceIn(0, units.lastIndex)
    val value = bytes / 1024.0.pow(exponent)
    return if (exponent == 0) "$bytes B" else "%.1f %s".format(value, units[exponent])
}
