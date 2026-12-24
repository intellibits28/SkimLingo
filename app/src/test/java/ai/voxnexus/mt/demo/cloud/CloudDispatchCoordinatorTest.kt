package ai.voxnexus.mt.demo.cloud

import androidx.room.Room
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * WP-04 coordinator tests: ordering, dedupe, fail-closed paths.
 * Fake transport + in-memory Room; Robolectric, CI-only.
 */
@RunWith(RobolectricTestRunner::class)
class CloudDispatchCoordinatorTest {

    private class FakeTransport(
        var response: CloudHttpResponse? = null,
        var failure: CloudTransportException? = null,
        var onPost: (() -> Unit)? = null,
    ) : CloudTransport {
        var calls = 0
        override fun post(
            request: CloudHttpRequest,
            requestId: String?,
        ): CloudHttpResponse {
            calls++
            onPost?.invoke()
            failure?.let { throw it }
            return response!!
        }
    }

    private lateinit var database: CloudRequestDatabase
    private lateinit var store: CloudRequestStore
    private var idCounter = 0

    private val config = CloudConfig(
        providerId = ProviderId("example-provider"),
        modelId = ModelId("example-model"),
        endpoint = NormalizedEndpoint.normalize(
            "https://api.example.com/v1",
        ).getOrThrow(),
    )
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
            clockMillis = { 1_000_000L },
            newRequestId = { "req-${++idCounter}" },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun coordinator(
        transport: FakeTransport,
        credential: CredentialRetrieval =
            CredentialRetrieval.Available("test-key".toCharArray()),
        marker: Long = 7L,
    ): CloudDispatchCoordinator = CloudDispatchCoordinator(
        store = store,
        adapter = OpenAiCompatibleAdapter(transport, config.providerId),
        transport = transport,
        credentialProvider = { credential },
        configProvider = { CloudConfigLoad.Loaded(config) },
        markerProvider = { marker },
    )

    private fun request(): CloudDispatchRequest = CloudDispatchRequest(
        identity = identity,
        config = config,
        consentCredentialMarker = 7L,
        systemPrompt = "Translate.",
        userText = "Hello.",
    )

    private fun successTransport(): FakeTransport = FakeTransport(
        response = CloudHttpResponse(
            200,
            "{\"choices\":[{\"message\":{\"content\":\"done\"}}]}"
                .toByteArray(Charsets.UTF_8),
        ),
    )

    @Test
    fun happyPathLeavesPayloadUntilCallerCompletes() {
        val transport = successTransport()
        var stateAtPost: CloudRequestState? = null
        transport.onPost = {
            stateAtPost = store.record("req-1")?.state
        }
        val coordinator = coordinator(transport)
        val result = coordinator.dispatch(request())
        assertTrue(result is DispatchResult.Completed)
        // Transport ran only after durable SUBMITTING.
        assertEquals(CloudRequestState.SUBMITTING, stateAtPost)
        // Durability: payload intact until caller persists + completes.
        var record = store.record("req-1")
        assertEquals(CloudRequestState.RESPONSE_RECEIVED, record?.state)
        assertEquals("done", record?.responsePayload)
        assertTrue(coordinator.complete("req-1"))
        record = store.record("req-1")
        assertEquals(CloudRequestState.COMPLETED, record?.state)
        assertEquals(null, record?.responsePayload)
    }

    @Test
    fun submittingCommitFailureMeansNoTransportCall() {
        val transport = successTransport()
        val coordinator = coordinator(transport)
        coordinator.beginDispatchOverride = { _, _ -> false }
        val result = coordinator.dispatch(request())
        assertTrue(result is DispatchResult.NotDispatched)
        assertEquals(0, transport.calls)
    }

    @Test
    fun cancellationDuringDispatchMarksOutcomeUnknown() {
        val transport = successTransport()
        val coordinator = coordinator(transport)
        transport.onPost = { coordinator.cancel("req-1") }
        val result = coordinator.dispatch(request())
        assertTrue(result is DispatchResult.OutcomeUnknown)
        assertEquals(
            AmbiguousOutcomeKind.INTERRUPTED_RESPONSE,
            (result as DispatchResult.OutcomeUnknown).kind,
        )
        assertEquals(
            CloudRequestState.OUTCOME_UNKNOWN,
            store.record("req-1")?.state,
        )
    }

    @Test
    fun unexpectedCallbackExceptionMarksOutcomeUnknown() {
        val transport = FakeTransport(
            failure = null,
            onPost = { throw IllegalStateException("boom") },
        )
        val result = coordinator(transport).dispatch(request())
        assertTrue(result is DispatchResult.OutcomeUnknown)
        assertEquals(
            CloudRequestState.OUTCOME_UNKNOWN,
            store.record("req-1")?.state,
        )
    }

    @Test
    fun dedupeAttachNeverDispatches() {
        val transport = successTransport()
        val coordinator = coordinator(transport)
        // Pre-create an in-flight intent with the same identity.
        store.createIntent(
            CloudRequestIntent(
                identity = identity,
                providerId = config.providerId.value,
                modelId = config.modelId.value,
                endpointHash = config.endpoint.identityHash,
                consentCredentialMarker = 7L,
            ),
        )
        val result = coordinator.dispatch(request())
        assertTrue(result is DispatchResult.AlreadyInFlight)
        assertEquals(0, transport.calls)
    }

    @Test
    fun credentialUnavailableFailsClosedBeforeSubmitting() {
        val transport = successTransport()
        val result = coordinator(
            transport,
            credential = CredentialRetrieval.Unavailable,
        ).dispatch(request())
        assertTrue(result is DispatchResult.NotDispatched)
        assertEquals(0, transport.calls)
        assertEquals(
            CloudRequestState.ABANDONED,
            store.record("req-1")?.state,
        )
    }

    @Test
    fun consentMarkerMismatchFailsClosed() {
        val transport = successTransport()
        val result = coordinator(transport, marker = 8L).dispatch(request())
        assertTrue(result is DispatchResult.NotDispatched)
        assertEquals(0, transport.calls)
    }

    @Test
    fun ambiguityMarksOutcomeUnknownWithoutRetry() {
        val transport = FakeTransport(
            failure = CloudTransportException(AmbiguousOutcomeKind.TIMEOUT),
        )
        val result = coordinator(transport).dispatch(request())
        assertTrue(result is DispatchResult.OutcomeUnknown)
        assertEquals(1, transport.calls)
        assertEquals(
            CloudRequestState.OUTCOME_UNKNOWN,
            store.record("req-1")?.state,
        )
    }

    @Test
    fun verifiedRejectionMarksExplicitError() {
        val transport = FakeTransport(
            response = CloudHttpResponse(
                401,
                "{\"error\":{\"code\":\"invalid_api_key\"}}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        val result = coordinator(transport).dispatch(request())
        assertTrue(result is DispatchResult.ExplicitlyRejected)
        assertEquals(
            CloudRequestState.EXPLICIT_ERROR,
            store.record("req-1")?.state,
        )
    }
}
