package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Cloud Reliability: G-09 classification is unchanged. Capacity
 * statuses 429/503 (and other 5xx) stay ambiguous OUTCOME_UNKNOWN
 * after SUBMITTING, never verified rejections and never
 * auto-retried; verified rejection needs 400/401/403/404/422 with
 * a parseable documented error body. Robolectric for real
 * org.json, mirroring OpenAiCompatibleAdapterTest; CI-only.
 */
@RunWith(RobolectricTestRunner::class)
class G09ClassificationTest {

    private class FakeTransport(
        var response: CloudHttpResponse? = null,
        var failure: CloudTransportException? = null,
    ) : CloudTransport {
        override fun post(
            request: CloudHttpRequest,
            requestId: String?,
        ): CloudHttpResponse {
            failure?.let { throw it }
            return response!!
        }
    }

    private val endpoint = NormalizedEndpoint.normalize(
        "https://api.example.com/v1",
    ).getOrThrow()

    private fun translate(transport: FakeTransport): AdapterOutcome =
        OpenAiCompatibleAdapter(transport, ProviderId("example-provider"))
            .translate(
                endpoint = endpoint,
                apiKey = "test-key".toCharArray(),
                modelId = ModelId("example-model"),
                systemPrompt = "Translate.",
                userText = "Hello.",
            )

    private fun errorBody(code: String): ByteArray =
        ("{\"error\":{\"code\":\"" + code + "\"}}")
            .toByteArray(Charsets.UTF_8)

    @Test
    fun capacityAndServerStatusesAreAmbiguous() {
        for (status in listOf(429, 500, 502, 503)) {
            val outcome = translate(
                FakeTransport(
                    response = CloudHttpResponse(
                        status,
                        errorBody("capacity"),
                    ),
                ),
            )
            assertTrue(
                "status $status must stay OUTCOME_UNKNOWN",
                outcome is AdapterOutcome.Ambiguous,
            )
        }
    }

    @Test
    fun verifiedRejectionStatusesNeedParseableBody() {
        for (status in listOf(400, 401, 403, 404, 422)) {
            val rejected = translate(
                FakeTransport(
                    response = CloudHttpResponse(
                        status,
                        errorBody("invalid_request"),
                    ),
                ),
            )
            assertTrue(rejected is AdapterOutcome.Rejected)
            val unparseable = translate(
                FakeTransport(
                    response = CloudHttpResponse(
                        status,
                        "not json".toByteArray(Charsets.UTF_8),
                    ),
                ),
            )
            assertTrue(unparseable is AdapterOutcome.Ambiguous)
        }
    }

    @Test
    fun transportFailuresKeepAmbiguousKind() {
        val timeout = translate(
            FakeTransport(
                failure = CloudTransportException(
                    AmbiguousOutcomeKind.TIMEOUT,
                ),
            ),
        ) as AdapterOutcome.Ambiguous
        assertEquals(AmbiguousOutcomeKind.TIMEOUT, timeout.kind)
        val reset = translate(
            FakeTransport(
                failure = CloudTransportException(
                    AmbiguousOutcomeKind.CONNECTION_RESET,
                ),
            ),
        ) as AdapterOutcome.Ambiguous
        assertEquals(AmbiguousOutcomeKind.CONNECTION_RESET, reset.kind)
    }
}
