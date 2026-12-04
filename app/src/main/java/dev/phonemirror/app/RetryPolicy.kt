package dev.phonemirror.app

/**
 * Exponential backoff for automatic reconnect attempts.
 *
 * The first retry happens quickly, then the delay grows to a 30-second cap so
 * a phone that is off or off-network is not hammered.
 */
object RetryPolicy {
    private val delaysMs = longArrayOf(
        1_000L,
        2_000L,
        4_000L,
        8_000L,
        15_000L,
        30_000L
    )

    fun delayMs(attempt: Int): Long {
        if (delaysMs.isEmpty()) return 1_000L
        return delaysMs[attempt.coerceIn(0, delaysMs.lastIndex)]
    }
}
