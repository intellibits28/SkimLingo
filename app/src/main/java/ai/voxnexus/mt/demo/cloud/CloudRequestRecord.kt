package ai.voxnexus.mt.demo.cloud

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * WP-03B request persistence states (Scope Freeze bc1f6231...,
 * Decisions B1-B7 ratified 2026-12-23; Finding 5 transition table).
 *
 * Billing-safety invariants: intent is durable before dispatch, the
 * SUBMITTING transition is durably committed before any transport call,
 * and ambiguity after SUBMITTING resolves to OUTCOME_UNKNOWN, which is
 * never auto-retried. EXPLICIT_ERROR requires a WP-01
 * [VerifiedRejection]. No state implies provider acceptance except as
 * documented per state, and cancellation is nowhere zero-charge proof.
 */
enum class CloudRequestState(val isTerminal: Boolean) {
    INTENT_PERSISTED(false),
    SUBMITTING(false),
    SUBMITTED(false),
    RESPONSE_RECEIVED(false),
    PARTIAL(false),
    OUTCOME_UNKNOWN(false),
    COMPLETED(true),
    EXPLICIT_ERROR(true),
    ABANDONED(true),
    ;

    val allowedNext: Set<CloudRequestState>
        get() = when (this) {
            INTENT_PERSISTED -> setOf(SUBMITTING, ABANDONED)
            SUBMITTING -> setOf(SUBMITTED, OUTCOME_UNKNOWN, EXPLICIT_ERROR)
            SUBMITTED -> setOf(
                RESPONSE_RECEIVED, PARTIAL, EXPLICIT_ERROR, OUTCOME_UNKNOWN,
            )
            RESPONSE_RECEIVED -> setOf(COMPLETED, PARTIAL)
            PARTIAL -> setOf(ABANDONED, COMPLETED)
            OUTCOME_UNKNOWN -> setOf(ABANDONED)
            COMPLETED, EXPLICIT_ERROR, ABANDONED -> emptySet()
        }

    fun canTransitionTo(next: CloudRequestState): Boolean = next in allowedNext
}

/**
 * One durable Cloud request record in the separate Cloud database
 * (B1: the Local database is untouched). Contains no secret, no raw
 * context (W3-D), and no source payload text (B3: digest + resume
 * locator only). [responsePayload] is temporary: written atomically on
 * entering RESPONSE_RECEIVED and cleared at COMPLETED (B6); PARTIAL
 * records hold no content (G-05). [consentCredentialMarker] is the
 * WP-02 marker snapshot for P-09 consent binding only; it is never
 * part of request identity (W3-E).
 */
@Entity(
    tableName = "cloud_request_records",
    indices = [Index(value = ["requestIdentityDigest", "state"])],
)
data class CloudRequestRecord(
    @PrimaryKey val requestId: String,
    val requestIdentityDigest: String,
    val sourcePayloadDigest: String,
    val state: CloudRequestState,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    /** Monotonic ordering; wall-clock changes must not reorder recovery. */
    val sequence: Long,
    /** Explicit user retry linkage: a retry is a new record, never a revival. */
    val attemptOf: String?,
    val jobId: String?,
    val bookId: String?,
    val chunkIndex: Int?,
    val segmentOrdinal: Int?,
    val providerId: String,
    val modelId: String,
    val endpointHash: String,
    val consentCredentialMarker: Long,
    val usageInputTokens: Int?,
    val usageOutputTokens: Int?,
    val errorCategory: String?,
    val responsePayload: String?,
    val recoveryNotified: Boolean,
)
