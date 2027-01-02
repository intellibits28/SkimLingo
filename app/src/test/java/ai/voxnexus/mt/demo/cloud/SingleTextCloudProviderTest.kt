package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationRequest
import androidx.room.Room
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        private val responseSequence: ArrayDeque<CloudHttpResponse> = ArrayDeque(),
    ) : CloudTransport {
        var calls = 0
        val requests = mutableListOf<CloudHttpRequest>()
        override fun post(
            request: CloudHttpRequest,
            requestId: String?,
        ): CloudHttpResponse {
            calls++
            requests += request
            failure?.let { throw it }
            return if (responseSequence.isNotEmpty()) {
                responseSequence.removeFirst()
            } else {
                response!!
            }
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

    @Test fun leakedPlaceholderFailsClosedCompletesRecordAndAllowsFreshRetry() = runTest {
        val leakedJson = JSONObject()
            .put(
                "choices",
                org.json.JSONArray().put(
                    JSONObject().put(
                        "message",
                        JSONObject().put(
                            "content",
                            "XEM1X \u1021\u1000\u103C\u1031\u102C\u1004\u103A\u1038 " +
                                "\u1000\u103B\u103D\u1014\u103A\u102F\u1015\u103A\u101E\u102D\u101E\u1019\u103B\u103E",
                        ),
                    ),
                ),
            )
            .toString()
        val cleanJson = JSONObject()
            .put(
                "choices",
                org.json.JSONArray().put(
                    JSONObject().put(
                        "message",
                        JSONObject().put(
                            "content",
                            "<source_text>\n\u101B\u102D\u102F\u1038\u101E\u102C\u1038\u1015\u103D\u1004\u103A\u1037\u101C\u1004\u103A\u1038\u1005\u103D\u102C\n</source_text>",
                        ),
                    ),
                ),
            )
            .toString()
        val t = FakeTransport(
            responseSequence = ArrayDeque(
                listOf(
                    CloudHttpResponse(200, leakedJson.toByteArray(Charsets.UTF_8)),
                    CloudHttpResponse(200, cleanJson.toByteArray(Charsets.UTF_8)),
                ),
            ),
        )
        val reproducer = TranslationRequest(
            "Give me the brutal honest truth: based on everything you know about me " +
                "what do I need to START doing in 2027, and what do I need to STOP doing?",
            LanguagePair("en", "my"),
        )
        val p = provider(t, FakeConsent(true))

        val first = p.translate(reproducer)
        assertTrue(first is ProviderResult.Failed)
        assertEquals(
            SingleTextCloudProvider.DETAIL_PLACEHOLDER_MISMATCH,
            (first as ProviderResult.Failed).failure.detail,
        )
        assertTrue(pauses.isEmpty())
        assertEquals(1, t.calls)
        val rec1 = store.record("req-1")!!
        assertEquals(CloudRequestState.COMPLETED, rec1.state)
        assertNull(rec1.responsePayload)

        // Manual retry dispatches a fresh network request rather than replaying leaked response.
        val second = p.translate(reproducer)
        assertTrue(second is ProviderResult.Completed)
        assertEquals(
            "\u101B\u102D\u102F\u1038\u101E\u102C\u1038\u1015\u103D\u1004\u103A\u1037\u101C\u1004\u103A\u1038\u1005\u103D\u102C",
            (second as ProviderResult.Completed).text,
        )
        assertEquals(2, t.calls)
    }

    @Test fun droppedOrDuplicatedSourcePlaceholderFailsClosed() = runTest {
        val droppedJson = "{\"choices\":[{\"message\":{\"content\":\"done\"}}]}"
        val duplicatedJson = "{\"choices\":[{\"message\":{\"content\":\"XCODE1X XCODE1X\"}}]}"
        val t = FakeTransport(
            responseSequence = ArrayDeque(
                listOf(
                    CloudHttpResponse(200, droppedJson.toByteArray(Charsets.UTF_8)),
                    CloudHttpResponse(200, duplicatedJson.toByteArray(Charsets.UTF_8)),
                ),
            ),
        )
        val req = TranslationRequest("Keep XCODE1X intact.", LanguagePair("en", "my"))
        val p = provider(t, FakeConsent(true))

        val r1 = p.translate(req) as ProviderResult.Failed
        assertEquals(SingleTextCloudProvider.DETAIL_PLACEHOLDER_MISMATCH, r1.failure.detail)
        val r2 = p.translate(req) as ProviderResult.Failed
        assertEquals(SingleTextCloudProvider.DETAIL_PLACEHOLDER_MISMATCH, r2.failure.detail)
        assertEquals(2, t.calls)
    }

    @Test fun wirePayloadIsSingleTurnIsolatedAndWrappedAcrossConsecutiveCalls() = runTest {
        val t = FakeTransport(
            responseSequence = ArrayDeque(
                listOf(
                    CloudHttpResponse(200, "{\"choices\":[{\"message\":{\"content\":\"first-out\"}}]}".toByteArray(Charsets.UTF_8)),
                    CloudHttpResponse(200, "{\"choices\":[{\"message\":{\"content\":\"second-out\"}}]}".toByteArray(Charsets.UTF_8)),
                ),
            ),
        )
        val p = provider(t, FakeConsent(true))
        p.translate(TranslationRequest("First prompt?", LanguagePair("en", "my")))
        p.translate(TranslationRequest("Second prompt!", LanguagePair("en", "my")))
        assertEquals(2, t.requests.size)

        t.requests.forEachIndexed { idx, req ->
            val json = JSONObject(String(req.body, Charsets.UTF_8))
            val messages = json.getJSONArray("messages")
            assertEquals(2, messages.length())
            val sys = messages.getJSONObject(0)
            val usr = messages.getJSONObject(1)
            assertEquals("system", sys.getString("role"))
            assertEquals("user", usr.getString("role"))
            assertFalse(sys.getString("content").contains("XEM1X"))
            val expectedUser = if (idx == 0) {
                "<source_text>\nFirst prompt?\n</source_text>"
            } else {
                "<source_text>\nSecond prompt!\n</source_text>"
            }
            assertEquals(expectedUser, usr.getString("content"))
            if (idx == 1) {
                assertFalse(usr.getString("content").contains("First prompt"))
                assertFalse(usr.getString("content").contains("first-out"))
            }
        }
    }
}
