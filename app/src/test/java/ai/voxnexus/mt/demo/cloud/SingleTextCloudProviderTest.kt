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

/** WP-07 single-text provider: consent gate, success, ambiguity. */
@RunWith(RobolectricTestRunner::class)
class SingleTextCloudProviderTest {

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
            "https://api.example.com/v1").getOrThrow())
    private val baseline =
        BaselineAsset("my-baseline", 1, "Write natural Myanmar.")

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            RuntimeEnvironment.getApplication(),
            CloudRequestDatabase::class.java)
            .allowMainThreadQueries().build()
        store = CloudRequestStore(database,
            clockMillis = { 1_000_000L },
            newRequestId = { "req-${++idCounter}" })
        pauses.clear()
    }

    @After fun tearDown() { database.close() }

    private fun provider(t: FakeTransport, c: FakeConsent) =
        SingleTextCloudProvider(
            coordinator = CloudDispatchCoordinator(
                store = store,
                adapter = OpenAiCompatibleAdapter(t, config.providerId),
                transport = t,
                credentialProvider = {
                    CredentialRetrieval.Available("dummy".toCharArray())
                },
                configProvider = { CloudConfigLoad.Loaded(config) },
                markerProvider = { 7L }),
            composer = PromptComposer(), baseline = baseline,
            configProvider = { config }, markerProvider = { 7L },
            consentStore = c, onPause = { pauses += it })

    private fun request() =
        TranslationRequest("Hello.", LanguagePair("en", "my"))

    private fun ok() = FakeTransport(CloudHttpResponse(200,
        "{\"choices\":[{\"message\":{\"content\":\"done\"}}]}"
            .toByteArray(Charsets.UTF_8)))

    @Test fun consentGateBlocksDispatch() = runTest {
        val t = ok()
        val r = provider(t, FakeConsent(false)).translate(request())
        assertTrue(r is ProviderResult.Failed)
        assertEquals(0, t.calls)
        assertEquals(CloudPauseReason.CONSENT_INVALID,
            pauses.single().reason)
    }

    @Test fun successCompletes() = runTest {
        val t = ok()
        val r = provider(t, FakeConsent(true)).translate(request())
        assertTrue(r is ProviderResult.Completed)
        assertEquals("done", (r as ProviderResult.Completed).text)
        assertEquals(1, t.calls)
    }

    @Test fun ambiguousPausesNoAutoRetry() = runTest {
        val t = FakeTransport(failure = CloudTransportException(
            AmbiguousOutcomeKind.RESPONSE_LOST))
        val p = provider(t, FakeConsent(true))
        val r = p.translate(request())
        assertTrue(r is ProviderResult.Failed)
        assertEquals(CloudPauseReason.OUTCOME_UNKNOWN,
            pauses.single().reason)
        assertEquals(1, t.calls)
    }
}
