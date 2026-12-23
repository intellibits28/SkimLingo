package ai.voxnexus.mt.demo.cloud

import androidx.room.Room
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * WP-03B store tests (Scope Freeze bc1f6231..., gates G-03/G-04).
 * Robolectric + in-memory Room: CI-only coverage. Termux Robolectric
 * failures are expected and are not evidence either way (WP-00B).
 */
@RunWith(RobolectricTestRunner::class)
class CloudRequestStoreTest {

    private lateinit var database: CloudRequestDatabase
    private lateinit var store: CloudRequestStore
    private var nowMillis = 1_000_000L
    private var idCounter = 0

    private val identity = CloudRequestIdentity(
        engineIdentityDigest = "5".repeat(64),
        sourcePayloadDigest = "a".repeat(64),
        sourceLanguage = "en",
        targetLanguage = "my",
        glossaryFingerprint = null,
        contextRepresentation = null,
    )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            CloudRequestDatabase::class.java,
        ).allowMainThreadQueries().build()
        store = CloudRequestStore(
            database = database,
            clockMillis = { nowMillis },
            newRequestId = { "req-${++idCounter}" },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun intent(
        identity: CloudRequestIdentity = this.identity,
        attemptOf: String? = null,
    ): CloudRequestIntent = CloudRequestIntent(
        identity = identity,
        providerId = "example-provider",
        modelId = "example-model",
        endpointHash = "0".repeat(64),
        consentCredentialMarker = 1L,
        attemptOf = attemptOf,
        jobId = "job-1",
        bookId = "book-1",
        chunkIndex = 0,
        segmentOrdinal = 0,
    )

    private fun createdRecord(): CloudRequestRecord =
        (store.createIntent(intent()) as CreateIntentResult.Created).record

    @Test
    fun intentIsDurableAndDedupeBlocksSecondSubmitter() {
        val first = createdRecord()
        assertEquals(CloudRequestState.INTENT_PERSISTED, first.state)

        val second = store.createIntent(intent())
        assertTrue(second is CreateIntentResult.AlreadyInFlight)
        assertEquals(
            first.requestId,
            (second as CreateIntentResult.AlreadyInFlight).existing.requestId,
        )
    }

    @Test
    fun terminalRecordDoesNotBlockNewIntent() {
        val first = createdRecord()
        assertNotNull(store.abandon(first.requestId))
        val second = store.createIntent(intent())
        assertTrue(second is CreateIntentResult.Created)
    }

    @Test
    fun dispatchOnlyAfterDurableSubmitting() {
        val record = createdRecord()
        var stateAtDispatch: CloudRequestState? = null
        val dispatched = store.beginDispatch(record.requestId) {
            stateAtDispatch = store.record(record.requestId)?.state
        }
        assertTrue(dispatched)
        assertEquals(CloudRequestState.SUBMITTING, stateAtDispatch)

        // Second dispatch attempt must not fire the callback again.
        var secondFired = false
        assertFalse(store.beginDispatch(record.requestId) { secondFired = true })
        assertFalse(secondFired)
    }

    @Test
    fun fullHappyPathClearsResponsePayloadAtCompleted() {
        val record = createdRecord()
        assertTrue(store.beginDispatch(record.requestId) {})
        assertNotNull(store.markSubmitted(record.requestId))
        val received = store.markResponseReceived(
            record.requestId,
            responsePayload = "translated text",
            usageInputTokens = 10,
            usageOutputTokens = 12,
        )
        assertEquals("translated text", received?.responsePayload)
        assertEquals(10, received?.usageInputTokens)

        val completed = store.complete(record.requestId)
        assertEquals(CloudRequestState.COMPLETED, completed?.state)
        assertNull(completed?.responsePayload)
        assertNull(store.record(record.requestId)?.responsePayload)
    }

    @Test
    fun forbiddenTransitionsRejectedAndCasDoesNotForce() {
        val record = createdRecord()
        // INTENT_PERSISTED -> COMPLETED is not in the table.
        assertNull(
            store.transition(
                record.requestId,
                CloudRequestState.INTENT_PERSISTED,
                CloudRequestState.COMPLETED,
            ),
        )
        // Stale expected state: record is INTENT_PERSISTED, not SUBMITTED.
        assertNull(
            store.transition(
                record.requestId,
                CloudRequestState.SUBMITTED,
                CloudRequestState.RESPONSE_RECEIVED,
            ),
        )
        assertEquals(
            CloudRequestState.INTENT_PERSISTED,
            store.record(record.requestId)?.state,
        )

        assertNotNull(store.abandon(record.requestId))
        // Terminal states have no outgoing transitions.
        assertNull(
            store.transition(
                record.requestId,
                CloudRequestState.ABANDONED,
                CloudRequestState.SUBMITTING,
            ),
        )
    }

    @Test
    fun explicitErrorRequiresVerifiedRejection() {
        val record = createdRecord()
        assertTrue(store.beginDispatch(record.requestId) {})
        val rejection = VerifiedRejection.fromDocumentedAdapterEvidence(
            providerId = ProviderId("example-provider"),
            adapterVersion = "adapter-v1",
            rejectionCode = "invalid_request",
        )
        val errored = store.markExplicitError(record.requestId, rejection)
        assertEquals(CloudRequestState.EXPLICIT_ERROR, errored?.state)
        assertTrue(errored?.state?.isTerminal == true)
    }

    @Test
    fun recoveryClassifiesAmbiguousAndIsIdempotent() {
        val submitting = createdRecord()
        assertTrue(store.beginDispatch(submitting.requestId) {})

        val attention = store.recoverOnFirstCloudUse()
        assertEquals(1, attention.size)
        assertEquals(CloudRequestState.OUTCOME_UNKNOWN, attention[0].state)

        // Repeated scan: same classification, no change, no auto-retry.
        val again = store.recoverOnFirstCloudUse()
        assertEquals(1, again.size)
        assertEquals(CloudRequestState.OUTCOME_UNKNOWN, again[0].state)
        assertFalse(store.beginDispatch(submitting.requestId) {})
    }

    @Test
    fun explicitRetryCreatesNewLinkedRecord() {
        val first = createdRecord()
        assertTrue(store.beginDispatch(first.requestId) {})
        assertNotNull(
            store.markOutcomeUnknown(
                first.requestId,
                AmbiguousOutcomeKind.TIMEOUT,
            ),
        )
        // Same identity still in flight (OUTCOME_UNKNOWN is non-terminal):
        // a retry intent attaches instead of double-billing.
        assertTrue(
            store.createIntent(intent(attemptOf = first.requestId))
                is CreateIntentResult.AlreadyInFlight,
        )
        // After owner abandons the unknown record, retry may proceed as a
        // new linked record.
        assertNotNull(store.abandon(first.requestId))
        val retry = store.createIntent(intent(attemptOf = first.requestId))
        assertTrue(retry is CreateIntentResult.Created)
        assertEquals(
            first.requestId,
            (retry as CreateIntentResult.Created).record.attemptOf,
        )
    }

    @Test
    fun resumeDriftAbandonsWithoutDispatch() {
        val record = createdRecord()
        assertTrue(
            store.verifyResumeDigest(record.requestId, "a".repeat(64)),
        )
        assertFalse(
            store.verifyResumeDigest(record.requestId, "b".repeat(64)),
        )
        assertEquals(
            CloudRequestState.ABANDONED,
            store.record(record.requestId)?.state,
        )
        var fired = false
        assertFalse(store.beginDispatch(record.requestId) { fired = true })
        assertFalse(fired)
    }

    @Test
    fun partialHoldsNoPayload() {
        val record = createdRecord()
        assertTrue(store.beginDispatch(record.requestId) {})
        assertNotNull(store.markSubmitted(record.requestId))
        val partial = store.markPartial(record.requestId)
        assertEquals(CloudRequestState.PARTIAL, partial?.state)
        assertNull(partial?.responsePayload)
    }

    @Test
    fun pruneRespectsBoundsAndNeverPrunesOutcomeUnknown() {
        // One OUTCOME_UNKNOWN record, very old.
        val unknown = createdRecord()
        assertTrue(store.beginDispatch(unknown.requestId) {})
        assertNotNull(
            store.markOutcomeUnknown(
                unknown.requestId,
                AmbiguousOutcomeKind.RESPONSE_LOST,
            ),
        )

        // B5 "whichever removes fewer": with only 3 old terminal records
        // and MAX_TERMINAL_RECORDS = 500, byAge = 3 but byCount = 0, so
        // nothing is pruned yet.
        val oldTerminalIds = mutableListOf<String>()
        repeat(3) { index ->
            val otherIdentity = identity.copy(
                sourcePayloadDigest = "%064x".format(index + 1),
            )
            val created = store.createIntent(intent(otherIdentity))
                as CreateIntentResult.Created
            assertNotNull(store.abandon(created.record.requestId))
            oldTerminalIds.add(created.record.requestId)
        }
        val laterMillis = nowMillis + CloudRequestStore.RETENTION_MILLIS + 1
        assertEquals(0, store.pruneTerminal(laterMillis))
        assertNotNull(store.record(unknown.requestId))

        // Add recent terminal records until 501 exist in total: byAge = 3,
        // byCount = 1, so exactly the single oldest terminal record (the
        // smaller set) is pruned; OUTCOME_UNKNOWN is never pruned.
        nowMillis = laterMillis
        repeat(498) { index ->
            val otherIdentity = identity.copy(
                sourcePayloadDigest = "%064x".format(index + 100),
            )
            val created = store.createIntent(intent(otherIdentity))
                as CreateIntentResult.Created
            assertNotNull(store.abandon(created.record.requestId))
        }
        val deleted = store.pruneTerminal(nowMillis)
        assertEquals(1, deleted)
        assertNull(store.record(oldTerminalIds[0]))
        assertNotNull(store.record(oldTerminalIds[1]))
        assertNotNull(store.record(oldTerminalIds[2]))
        assertNotNull(store.record(unknown.requestId))
        assertEquals(
            CloudRequestState.OUTCOME_UNKNOWN,
            store.record(unknown.requestId)?.state,
        )
    }
}
