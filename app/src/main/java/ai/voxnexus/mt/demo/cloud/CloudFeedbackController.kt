package ai.voxnexus.mt.demo.cloud

/**
 * WP-09 feedback logic (H3a/H4/H5): Test Connection fails closed
 * until P-10, usage is provider-reported tokens only, recovery is
 * explicit-only. No dispatch, no network attempt, no auto-retry.
 */
enum class TestConnectionState { NOT_YET_ENABLED }

data class UsageSummary(
    val reportedInputTokens: Long,
    val reportedOutputTokens: Long,
    val requestsWithUsage: Int,
    val requestsWithoutUsage: Int,
    val outcomeUnknownCount: Int,
)

class CloudFeedbackController(
    initialRecords: List<CloudRequestRecord>,
    private val abandon: (String) -> CloudRequestRecord?,
) {
    // Snapshot owned here so a successful discard updates what the
    // usage/recovery UI reads, instead of leaving the discarded
    // OUTCOME_UNKNOWN item visible until the screen is re-entered.
    @Volatile
    private var records: List<CloudRequestRecord> =
        initialRecords.toList()

    /** H3a: no INTERNET permission yet; never fake success. */
    fun testConnection(): TestConnectionState =
        TestConnectionState.NOT_YET_ENABLED

    fun usageSummary(): UsageSummary {
        val all = records
        val completed = all.filter {
            it.state == CloudRequestState.COMPLETED
        }
        val withUsage = completed.filter {
            it.usageInputTokens != null || it.usageOutputTokens != null
        }
        return UsageSummary(
            reportedInputTokens = withUsage.sumOf {
                (it.usageInputTokens ?: 0).toLong()
            },
            reportedOutputTokens = withUsage.sumOf {
                (it.usageOutputTokens ?: 0).toLong()
            },
            requestsWithUsage = withUsage.size,
            requestsWithoutUsage = completed.size - withUsage.size,
            outcomeUnknownCount = all.count {
                it.state == CloudRequestState.OUTCOME_UNKNOWN
            },
        )
    }

    fun outcomeUnknown(): List<CloudRequestRecord> = records
        .filter { it.state == CloudRequestState.OUTCOME_UNKNOWN }
        .sortedByDescending { it.sequence }

    /**
     * Explicit discard only. Retry is a WP-06/WP-07 dispatch action;
     * WP-09 never retries and never revives the record. Callers must
     * invoke this off the main thread: [abandon] performs Room I/O.
     * On success the owned snapshot is updated immediately.
     */
    fun discard(requestId: String): Boolean {
        val abandoned = abandon(requestId) ?: return false
        records = records.map { record ->
            if (record.requestId == requestId) abandoned else record
        }
        return true
    }
}
