package ai.voxnexus.mt.demo.cloud

/**
 * Cloud Reliability D1/D4: user-triggered retry pacing for provider
 * capacity failures (HTTP 429/503). This policy never retries by
 * itself and grants no dispatch permission: ambiguity after
 * SUBMITTING stays OUTCOME_UNKNOWN and only an explicit user retry
 * may start a new attempt, paced by this schedule.
 * Schedule: 1s -> 2s -> 4s, max 3 retries, +/-20% jitter, any
 * single delay capped at 10s.
 */
object RetryPolicy {
    const val MAX_RETRIES = 3
    const val MAX_DELAY_MS = 10_000L

    fun isCapacityStatus(statusCode: Int): Boolean =
        statusCode == 429 || statusCode == 503

    /** Delay before retry number [attempt] (0-based), or null when exhausted. */
    fun delayMsOrNull(attempt: Int, jitterFraction: Double): Long? {
        if (attempt < 0 || attempt >= MAX_RETRIES) return null
        val base = when (attempt) {
            0 -> 1_000L
            1 -> 2_000L
            else -> 4_000L
        }
        val jittered = (base * (1.0 + jitterFraction.coerceIn(-0.2, 0.2))).toLong()
        return jittered.coerceIn(0L, MAX_DELAY_MS)
    }

    fun delayMs(attempt: Int, jitterFraction: Double): Long =
        delayMsOrNull(attempt, jitterFraction) ?: MAX_DELAY_MS
}
