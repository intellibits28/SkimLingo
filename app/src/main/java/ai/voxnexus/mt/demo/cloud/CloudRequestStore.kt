package ai.voxnexus.mt.demo.cloud

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Update
import java.util.UUID

/**
 * WP-03B request persistence and recovery foundation (Scope Freeze
 * bc1f6231..., Decisions B1-B7 ratified 2026-12-23).
 *
 * Separate Room database file (B1): the Local database is untouched, no
 * migration of Local data. This store defines records, transitions, and
 * recovery classification only. It does not dispatch (WP-04), does not
 * own recovery/consent UX (WP-09), and is not wired into the app here.
 *
 * Billing safety: durable INTENT_PERSISTED first; durable SUBMITTING
 * commit before dispatch ([beginDispatch] invokes the dispatch callback
 * only after that commit returns, and never if it throws); ambiguity
 * after SUBMITTING is OUTCOME_UNKNOWN and never auto-retried; at most
 * one non-terminal record per request identity (Finding 2 dedupe), so
 * two records with the same identity can never both reach SUBMITTING.
 */

class CloudRequestStateConverters {
    @TypeConverter
    fun fromState(state: CloudRequestState): String = state.name

    @TypeConverter
    fun toState(name: String): CloudRequestState =
        CloudRequestState.valueOf(name)
}

@Dao
interface CloudRequestDao {
    @Insert
    fun insert(record: CloudRequestRecord)

    @Update
    fun update(record: CloudRequestRecord): Int

    @Query("SELECT * FROM cloud_request_records WHERE requestId = :requestId")
    fun byId(requestId: String): CloudRequestRecord?

    @Query(
        "SELECT * FROM cloud_request_records " +
            "WHERE requestIdentityDigest = :digest AND state NOT IN " +
            "('COMPLETED', 'EXPLICIT_ERROR', 'ABANDONED') " +
            "ORDER BY sequence ASC",
    )
    fun nonTerminalByIdentity(digest: String): List<CloudRequestRecord>

    @Query(
        "SELECT * FROM cloud_request_records WHERE state NOT IN " +
            "('COMPLETED', 'EXPLICIT_ERROR', 'ABANDONED') " +
            "ORDER BY sequence ASC",
    )
    fun nonTerminal(): List<CloudRequestRecord>

    @Query(
        "SELECT * FROM cloud_request_records WHERE state IN " +
            "('COMPLETED', 'EXPLICIT_ERROR', 'ABANDONED') " +
            "ORDER BY updatedAtMillis DESC, sequence DESC",
    )
    fun terminalNewestFirst(): List<CloudRequestRecord>

    @Query("SELECT COALESCE(MAX(sequence), 0) FROM cloud_request_records")
    fun maxSequence(): Long

    @Query("DELETE FROM cloud_request_records WHERE requestId IN (:ids)")
    fun deleteByIds(ids: List<String>): Int
}

@Database(
    entities = [CloudRequestRecord::class],
    version = 1,
    exportSchema = false,
)
@TypeConverters(CloudRequestStateConverters::class)
abstract class CloudRequestDatabase : RoomDatabase() {
    abstract fun cloudRequestDao(): CloudRequestDao

    companion object {
        const val DATABASE_NAME: String = "skimlingo-cloud-requests.db"

        fun create(context: Context): CloudRequestDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                CloudRequestDatabase::class.java,
                DATABASE_NAME,
            ).build()
    }
}

/** Parameters for a new durable intent; identity comes from WP-03A. */
data class CloudRequestIntent(
    val identity: CloudRequestIdentity,
    val providerId: String,
    val modelId: String,
    val endpointHash: String,
    val consentCredentialMarker: Long,
    val attemptOf: String? = null,
    val jobId: String? = null,
    val bookId: String? = null,
    val chunkIndex: Int? = null,
    val segmentOrdinal: Int? = null,
)

sealed class CreateIntentResult {
    data class Created(val record: CloudRequestRecord) : CreateIntentResult()

    /** Same identity already in flight; attach to or wait on [existing]. */
    data class AlreadyInFlight(val existing: CloudRequestRecord) :
        CreateIntentResult()
}

class CloudRequestStore(
    private val database: CloudRequestDatabase,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val newRequestId: () -> String = { UUID.randomUUID().toString() },
) {
    private val dao: CloudRequestDao get() = database.cloudRequestDao()
    private val lock = Any()

    /**
     * Persists INTENT_PERSISTED durably, unless a non-terminal record
     * with the same identity already exists (Finding 2 dedupe), in
     * which case nothing is created and the existing record is returned.
     */
    fun createIntent(intent: CloudRequestIntent): CreateIntentResult =
        synchronized(lock) {
            var result: CreateIntentResult? = null
            database.runInTransaction {
                val existing =
                    dao.nonTerminalByIdentity(intent.identity.digest)
                        .firstOrNull()
                result = if (existing != null) {
                    CreateIntentResult.AlreadyInFlight(existing)
                } else {
                    val now = clockMillis()
                    val record = CloudRequestRecord(
                        requestId = newRequestId(),
                        requestIdentityDigest = intent.identity.digest,
                        sourcePayloadDigest =
                            intent.identity.sourcePayloadDigest,
                        state = CloudRequestState.INTENT_PERSISTED,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                        sequence = dao.maxSequence() + 1,
                        attemptOf = intent.attemptOf,
                        jobId = intent.jobId,
                        bookId = intent.bookId,
                        chunkIndex = intent.chunkIndex,
                        segmentOrdinal = intent.segmentOrdinal,
                        providerId = intent.providerId,
                        modelId = intent.modelId,
                        endpointHash = intent.endpointHash,
                        consentCredentialMarker =
                            intent.consentCredentialMarker,
                        usageInputTokens = null,
                        usageOutputTokens = null,
                        errorCategory = null,
                        responsePayload = null,
                        recoveryNotified = false,
                    )
                    dao.insert(record)
                    CreateIntentResult.Created(record)
                }
            }
            result!!
        }

    fun record(requestId: String): CloudRequestRecord? =
        synchronized(lock) { dao.byId(requestId) }

    /** WP-06B resume lookup by request identity digest. */
    fun nonTerminalByIdentity(digest: String): List<CloudRequestRecord> =
        synchronized(lock) { dao.nonTerminalByIdentity(digest) }

    /**
     * Atomic compare-and-set transition. Returns the updated record, or
     * null when the record is missing, not in [expected], or the
     * transition is forbidden by the ratified table. Never forces.
     */
    fun transition(
        requestId: String,
        expected: CloudRequestState,
        next: CloudRequestState,
        mutate: (CloudRequestRecord) -> CloudRequestRecord = { it },
    ): CloudRequestRecord? = synchronized(lock) {
        if (!expected.canTransitionTo(next)) return@synchronized null
        var updated: CloudRequestRecord? = null
        database.runInTransaction {
            val current = dao.byId(requestId)
            if (current != null && current.state == expected) {
                val candidate = mutate(current).copy(
                    state = next,
                    updatedAtMillis = clockMillis(),
                )
                if (dao.update(candidate) == 1) updated = candidate
            }
        }
        updated
    }

    /**
     * Durably commits SUBMITTING (with dedupe recheck) and only then
     * invokes [dispatch]. If the commit throws or the transition is not
     * permitted, [dispatch] is never invoked and false is returned:
     * persistence failure must not duplicate or precede dispatch (G-04).
     */
    fun beginDispatch(requestId: String, dispatch: () -> Unit): Boolean {
        val committed = synchronized(lock) {
            var ok = false
            database.runInTransaction {
                val current = dao.byId(requestId)
                if (current != null &&
                    current.state == CloudRequestState.INTENT_PERSISTED
                ) {
                    val rivals = dao.nonTerminalByIdentity(
                        current.requestIdentityDigest,
                    ).filter { it.requestId != requestId }
                    if (rivals.isEmpty()) {
                        ok = dao.update(
                            current.copy(
                                state = CloudRequestState.SUBMITTING,
                                updatedAtMillis = clockMillis(),
                            ),
                        ) == 1
                    }
                }
            }
            ok
        }
        if (committed) dispatch()
        return committed
    }

    fun markSubmitted(requestId: String): CloudRequestRecord? = transition(
        requestId,
        CloudRequestState.SUBMITTING,
        CloudRequestState.SUBMITTED,
    )

    /** Response payload is stored atomically with the state (Finding 3). */
    fun markResponseReceived(
        requestId: String,
        responsePayload: String,
        usageInputTokens: Int?,
        usageOutputTokens: Int?,
    ): CloudRequestRecord? = transition(
        requestId,
        CloudRequestState.SUBMITTED,
        CloudRequestState.RESPONSE_RECEIVED,
    ) {
        it.copy(
            responsePayload = responsePayload,
            usageInputTokens = usageInputTokens,
            usageOutputTokens = usageOutputTokens,
        )
    }

    /** PARTIAL holds no content (B6/G-05); any payload is cleared. */
    fun markPartial(requestId: String): CloudRequestRecord? {
        val fromSubmitted = transition(
            requestId,
            CloudRequestState.SUBMITTED,
            CloudRequestState.PARTIAL,
        ) { it.copy(responsePayload = null) }
        return fromSubmitted ?: transition(
            requestId,
            CloudRequestState.RESPONSE_RECEIVED,
            CloudRequestState.PARTIAL,
        ) { it.copy(responsePayload = null) }
    }

    /** EXPLICIT_ERROR only with verified rejection evidence (Recovery B). */
    fun markExplicitError(
        requestId: String,
        rejection: VerifiedRejection,
    ): CloudRequestRecord? {
        val mutate = { record: CloudRequestRecord ->
            record.copy(errorCategory = "EXPLICIT:${rejection.rejectionCode}")
        }
        return transition(
            requestId,
            CloudRequestState.SUBMITTING,
            CloudRequestState.EXPLICIT_ERROR,
            mutate,
        ) ?: transition(
            requestId,
            CloudRequestState.SUBMITTED,
            CloudRequestState.EXPLICIT_ERROR,
            mutate,
        )
    }

    fun markOutcomeUnknown(
        requestId: String,
        kind: AmbiguousOutcomeKind,
    ): CloudRequestRecord? {
        val mutate = { record: CloudRequestRecord ->
            record.copy(errorCategory = "OUTCOME_UNKNOWN:$kind")
        }
        return transition(
            requestId,
            CloudRequestState.SUBMITTING,
            CloudRequestState.OUTCOME_UNKNOWN,
            mutate,
        ) ?: transition(
            requestId,
            CloudRequestState.SUBMITTED,
            CloudRequestState.OUTCOME_UNKNOWN,
            mutate,
        )
    }

    /** Clears the temporary response payload (B6). */
    fun complete(requestId: String): CloudRequestRecord? {
        val mutate = { record: CloudRequestRecord ->
            record.copy(responsePayload = null)
        }
        return transition(
            requestId,
            CloudRequestState.RESPONSE_RECEIVED,
            CloudRequestState.COMPLETED,
            mutate,
        ) ?: transition(
            requestId,
            CloudRequestState.PARTIAL,
            CloudRequestState.COMPLETED,
            mutate,
        )
    }

    /**
     * Completes any stale RESPONSE_RECEIVED records belonging to [jobId]
     * before an explicit segment Re-translate, leaving OUTCOME_UNKNOWN,
     * PARTIAL, SUBMITTING, SUBMITTED, and INTENT_PERSISTED untouched.
     */
    fun completeReceivedForJob(jobId: String): Int {
        val ids = synchronized(lock) {
            dao.nonTerminal()
                .filter {
                    it.jobId == jobId &&
                        it.state == CloudRequestState.RESPONSE_RECEIVED
                }
                .map { it.requestId }
        }
        var completed = 0
        for (id in ids) {
            if (complete(id) != null) completed++
        }
        return completed
    }

    fun abandon(requestId: String): CloudRequestRecord? {
        val current = record(requestId) ?: return null
        return transition(requestId, current.state, CloudRequestState.ABANDONED) {
            it.copy(responsePayload = null)
        }
    }

    /**
     * Recovery classification on first Cloud use (B4). Idempotent:
     * repeated scans do not change terminal states or reclassify.
     * Returns records needing owner-visible recovery handling
     * (OUTCOME_UNKNOWN and resumable INTENT_PERSISTED).
     */
    fun recoverOnFirstCloudUse(): List<CloudRequestRecord> {
        val attention = mutableListOf<CloudRequestRecord>()
        for (record in synchronized(lock) { dao.nonTerminal() }) {
            when (record.state) {
                CloudRequestState.SUBMITTING,
                CloudRequestState.SUBMITTED,
                -> markOutcomeUnknown(
                    record.requestId,
                    AmbiguousOutcomeKind.CRASH_AFTER_SUBMITTING,
                )?.let { attention.add(it) }
                CloudRequestState.INTENT_PERSISTED,
                CloudRequestState.OUTCOME_UNKNOWN,
                -> attention.add(record)
                else -> Unit
            }
        }
        return attention
    }

    /**
     * Resume drift check (Finding 4): if the re-derived payload digest
     * does not match the record, the record is ABANDONED and must not
     * auto-dispatch. Returns true only when resume may proceed.
     */
    fun verifyResumeDigest(
        requestId: String,
        rederivedSourcePayloadDigest: String?,
    ): Boolean {
        val current = record(requestId) ?: return false
        if (rederivedSourcePayloadDigest != null &&
            rederivedSourcePayloadDigest == current.sourcePayloadDigest
        ) {
            return true
        }
        abandon(requestId)
        return false
    }

    /**
     * B5 retention: prune terminal records older than 30 days or beyond
     * the newest 500, whichever removes fewer. OUTCOME_UNKNOWN is
     * non-terminal and therefore never pruned while unresolved.
     * Returns the number of records deleted.
     */
    fun pruneTerminal(nowMillis: Long = clockMillis()): Int =
        synchronized(lock) {
            val terminal = dao.terminalNewestFirst()
            val cutoff = nowMillis - RETENTION_MILLIS
            val byAge = terminal.filter { it.updatedAtMillis < cutoff }
            val byCount = terminal.drop(MAX_TERMINAL_RECORDS)
            val victims =
                if (byAge.size <= byCount.size) byAge else byCount
            if (victims.isEmpty()) {
                0
            } else {
                var deleted = 0
                database.runInTransaction {
                    deleted = dao.deleteByIds(victims.map { it.requestId })
                }
                deleted
            }
        }

    companion object {
        const val MAX_TERMINAL_RECORDS: Int = 500
        const val RETENTION_MILLIS: Long = 30L * 24 * 60 * 60 * 1000
    }
}
