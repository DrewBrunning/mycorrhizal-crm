package com.mycorrhizal.crm.data.queue

private const val HOUR_MILLIS = 3_600_000L
private const val MARGIN_SHARE = 8

/** ADR 0052: how long a request that may have reached the server is safe to repeat. */
object RetryWindow {

    /**
     * Whether a request first sent at [firstSentAt] may now meet a server that has forgotten its
     * key. The window is the shorter of [keyWindowHours], advertised at that first send, and the
     * current [retentionHours]; 0 means the server never forgets. A margin of an hour, or an
     * eighth of a shorter window, is kept back. An unknown retention, or a clock that reads
     * earlier than [firstSentAt], counts as past.
     */
    fun isPast(firstSentAt: Long, keyWindowHours: Int?, retentionHours: Int?, now: Long): Boolean {
        if (keyWindowHours == null || retentionHours == null || now < firstSentAt) return true
        val hours = listOf(keyWindowHours, retentionHours).filter { it > 0 }.minOrNull()
            ?: return false
        val window = hours * HOUR_MILLIS
        val margin = minOf(HOUR_MILLIS, window / MARGIN_SHARE)
        return now - firstSentAt >= window - margin
    }
}
