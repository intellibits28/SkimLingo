package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationRequest
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * WP-06B provider tests: per-dispatch consent gate, result
 * mapping, RESPONSE_RECEIVED resume without re-dispatch, and
 * OUTCOME_UNKNOWN pause. Fake transport + in-memory Room.
 * No real key material: the fixture credential is a dummy.
 */
@RunWith(RobolectricTestRunner::class)
class BookCloudTranslationProviderTest {

    private class FakeTransport(
        var response: CloudHttpResponse? = null,
        var failure: CloudTransportException? = null,
    ) : CloudTransport {
        var calls = 0
        override fun post(
            request: CloudHttpRequest,
            requestId: String?,
        ): CloudHttpResponse {
            calls++
            failure?.let { throw it }
            return response!!
        }
    }

    private class FakeConsent(var consented: Boolean) : ConsentStore {
        override fun record(): ConsentRecord? = null
        override fun grant(record: ConsentRecord) {}
        override fun revoke() {}
        override fun isConsented(
            config: CloudConfig,
            credentialMarker: Long,
        ): Boolean = consented
    }

    private lateinit var database: CloudRequestDatabase
    private lateinit var store: CloudRequestStore
    private var idCounter = 0
    private val pauses = mutableListOf<CloudPause>()

    private val config = CloudConfig(
        providerId = ProviderId("example-provider"),
        modelId = ModelId("example-model"),
        endpoint = NormalizedEndpoint.normalize(
            "https://api.example.com/v1",
        ).getOrThrow(),
    )
    private val baseline = BaselineAsset("my-baseline", 1, "Write natural Myanmar.")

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
        pauses.clear()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun provider(
        transport: FakeTransport,
        consent: FakeConsent,
        attemptOf: () -> String? = { null },
    ): BookCloudTranslationProvider {
        val coordinator = CloudDispatchCoordinator(
            store = store,
            adapter = OpenAiCompatibleAdapter(transport, config.providerId),
            transport = transport,
            credentialProvider = {
                CredentialRetrieval.Available("dummy".toCharArray())
            },
            configProvider = { CloudConfigLoad.Loaded(config) },
            markerProvider = { 7L },
        )
        return BookCloudTranslationProvider(
            coordinator = coordinator,
            composer = PromptComposer(),
            baseline = baseline,
            configProvider = { config },
            markerProvider = { 7L },
            consentStore = consent,
            bookSha256 = "book-sha",
            jobId = "cloud-book-job-v1:book-sha:en:my:digest",
            glossary = emptyList(),
            onPause = { pauses += it },
            attemptOfProvider = attemptOf,
        )
    }

    private fun request() = TranslationRequest(
        text = "Hello.",
        pair = LanguagePair("en", "my"),
    )

    private fun successTransport() = FakeTransport(
        response = CloudHttpResponse(
            200,
            "{\"choices\":[{\"message\":{\"content\":\"done\"}}]}"
                .toByteArray(Charsets.UTF_8),
        ),
    )

    @Test
    fun consentGateBlocksDispatch() = runTest {
        val transport = successTransport()
        val result = provider(transport, FakeConsent(false))
            .translate(request()) {}
        assertTrue(result is ProviderResult.Failed)
        assertEquals(0, transport.calls)
        assertEquals(CloudPauseReason.CONSENT_INVALID, pauses.single().reason)
    }

    @Test
    fun successThenConfirmPersistedCompletes() = runTest {
        val transport = successTransport()
        val provider = provider(transport, FakeConsent(true))
        val result = provider.translate(request()) {}
        assertTrue(result is ProviderResult.Completed)
        assertEquals("done", (result as ProviderResult.Completed).text)
        assertEquals(
            CloudRequestState.RESPONSE_RECEIVED,
            store.record("req-1")?.state,
        )
        provider.confirmPersisted()
        assertEquals(CloudRequestState.COMPLETED, store.record("req-1")?.state)
    }

    @Test
    fun responseReceivedResumesWithoutRedispatch() = runTest {
        val transport = successTransport()
        val provider = provider(transport, FakeConsent(true))
        provider.translate(request()) {}
        assertEquals(1, transport.calls)
        // Same identity again before complete(): stored payload is
        // returned, transport is not called again (I5).
        val resumed = provider.translate(request()) {}
        assertTrue(resumed is ProviderResult.Completed)
        assertEquals(1, transport.calls)
    }

    @Test
    fun ambiguousOutcomePausesAndDoesNotAutoRetry() = runTest {
        val transport = FakeTransport(
            failure = CloudTransportException(
                AmbiguousOutcomeKind.RESPONSE_LOST,
            ),
        )
        val provider = provider(transport, FakeConsent(true))
        val result = provider.translate(request()) {}
        assertTrue(result is ProviderResult.Failed)
        assertEquals(CloudPauseReason.OUTCOME_UNKNOWN, pauses.single().reason)
        assertEquals(1, transport.calls)
        // Without explicit retry, same identity pauses again and
        // still does not dispatch.
        provider.translate(request()) {}
        assertEquals(1, transport.calls)
        assertEquals(2, pauses.size)
    }
}
