package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * WP-04 G-09 mapping tests (C4 conservative): VerifiedRejection only
 * for 400/401/403/404/422 with parseable documented error body;
 * everything else ambiguous. Robolectric for real org.json; CI-only.
 */
@RunWith(RobolectricTestRunner::class)
class OpenAiCompatibleAdapterTest {

    private class FakeTransport(
        var response: CloudHttpResponse? = null,
        var failure: CloudTransportException? = null,
    ) : CloudTransport {
        var lastRequest: CloudHttpRequest? = null
        var calls = 0
        override fun post(
            request: CloudHttpRequest,
            requestId: String?,
        ): CloudHttpResponse {
            calls++
            lastRequest = request
            failure?.let { throw it }
            return response!!
        }
    }

    private val endpoint = NormalizedEndpoint.normalize(
        "https://api.example.com/v1",
    ).getOrThrow()
    private val providerId = ProviderId("example-provider")
    private val modelId = ModelId("example-model")

    private fun adapter(transport: FakeTransport) =
        OpenAiCompatibleAdapter(transport, providerId)

    private fun translate(transport: FakeTransport): AdapterOutcome =
        adapter(transport).translate(
            endpoint = endpoint,
            apiKey = "test-key".toCharArray(),
            modelId = modelId,
            systemPrompt = "Translate.",
            userText = "Hello.",
        )

    @Test
    fun successParsesTextAndUsage() {
        val transport = FakeTransport(
            response = CloudHttpResponse(
                200,
                (
                    "{\"choices\":[{\"message\":{\"content\":\"translated\"}}]," +
                        "\"usage\":{\"prompt_tokens\":10," +
                        "\"completion_tokens\":12}}"
                    ).toByteArray(Charsets.UTF_8),
            ),
        )
        val outcome = translate(transport) as AdapterOutcome.Success
        assertEquals("translated", outcome.text)
        assertEquals(10, outcome.usageInputTokens)
        assertEquals(12, outcome.usageOutputTokens)
        assertEquals(
            "https://api.example.com/v1/chat/completions",
            transport.lastRequest?.url,
        )
    }

    @Test
    fun usageAbsentOrMalformedIsNullNeverEstimated() {
        val noUsage = FakeTransport(
            response = CloudHttpResponse(
                200,
                "{\"choices\":[{\"message\":{\"content\":\"x\"}}]}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        val outcome = translate(noUsage) as AdapterOutcome.Success
        assertNull(outcome.usageInputTokens)
        assertNull(outcome.usageOutputTokens)
    }

    @Test
    fun verifiedRejectionStatusesWithErrorBody() {
        for (status in listOf(400, 401, 403, 404, 422)) {
            val transport = FakeTransport(
                response = CloudHttpResponse(
                    status,
                    "{\"error\":{\"code\":\"invalid_request\"}}"
                        .toByteArray(Charsets.UTF_8),
                ),
            )
            val outcome = translate(transport)
            assertTrue(
                "status $status",
                outcome is AdapterOutcome.Rejected,
            )
            assertEquals(
                "invalid_request",
                (outcome as AdapterOutcome.Rejected).rejection.rejectionCode,
            )
        }
    }

    @Test
    fun ambiguousStatusesAndUnparseableBodies() {
        for (status in listOf(429, 500, 502, 503)) {
            val transport = FakeTransport(
                response = CloudHttpResponse(
                    status,
                    "{\"error\":{\"code\":\"whatever\"}}"
                        .toByteArray(Charsets.UTF_8),
                ),
            )
            assertTrue(
                "status $status",
                translate(transport) is AdapterOutcome.Ambiguous,
            )
        }
        // Verified-rejection status but unparseable body: ambiguous.
        val unparseable = FakeTransport(
            response = CloudHttpResponse(
                400,
                "not json".toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(unparseable) is AdapterOutcome.Ambiguous)
        // Error body without code/type: ambiguous.
        val noCode = FakeTransport(
            response = CloudHttpResponse(
                401,
                "{\"error\":{\"message\":\"nope\"}}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(noCode) is AdapterOutcome.Ambiguous)
    }

    @Test
    fun capacityStatusCarriesRetryAfter() {
        val transport = FakeTransport(
            response = CloudHttpResponse(
                429,
                "{\"error\":{\"code\":\"rate\"}}".toByteArray(Charsets.UTF_8),
                retryAfterHeader = "30",
            ),
        )
        val outcome = translate(transport) as AdapterOutcome.Ambiguous
        assertEquals(429, outcome.httpStatus)
        assertEquals(RetryAfterParser.Result.Wait(30), outcome.retryAfter)
    }

    @Test
    fun transportFailuresAreAmbiguousWithKind() {
        val timeout = FakeTransport(
            failure = CloudTransportException(AmbiguousOutcomeKind.TIMEOUT),
        )
        val outcome = translate(timeout) as AdapterOutcome.Ambiguous
        assertEquals(AmbiguousOutcomeKind.TIMEOUT, outcome.kind)
    }

    @Test
    fun truncatedSuccessBodyIsPartial() {
        val transport = FakeTransport(
            response = CloudHttpResponse(
                200,
                "{\"choices\":[{\"message\":{\"content\":\"cut"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(transport) is AdapterOutcome.Partial)
    }

    @Test
    fun jsonNullContentAndErrorCodeNeverBecomeNullString() {
        val nullContent = FakeTransport(
            response = CloudHttpResponse(
                200,
                "{\"choices\":[{\"message\":{\"content\":null}}]}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(nullContent) is AdapterOutcome.Partial)
        val nullCode = FakeTransport(
            response = CloudHttpResponse(
                401,
                "{\"error\":{\"code\":null}}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(nullCode) is AdapterOutcome.Ambiguous)
    }

    @Test
    fun unsanitizedRejectionCodeFallsBackToAmbiguous() {
        val transport = FakeTransport(
            response = CloudHttpResponse(
                400,
                "{\"error\":{\"code\":\"bad code with spaces!\"}}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(transport) is AdapterOutcome.Ambiguous)
    }

    @Test
    fun finishReasonLengthAndRefusalArePartial() {
        val length = FakeTransport(
            response = CloudHttpResponse(
                200,
                (
                    "{\"choices\":[{\"finish_reason\":\"length\"," +
                        "\"message\":{\"content\":\"cut\"}}]}"
                    ).toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(length) is AdapterOutcome.Partial)
        val refusal = FakeTransport(
            response = CloudHttpResponse(
                200,
                (
                    "{\"choices\":[{\"finish_reason\":\"stop\"," +
                        "\"message\":{\"content\":\"x\"," +
                        "\"refusal\":\"no\"}}]}"
                    ).toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(refusal) is AdapterOutcome.Partial)
    }

    @Test
    fun malformedUsageTypesAreNull() {
        val transport = FakeTransport(
            response = CloudHttpResponse(
                200,
                (
                    "{\"choices\":[{\"message\":{\"content\":\"x\"}}]," +
                        "\"usage\":{\"prompt_tokens\":\"10\"," +
                        "\"completion_tokens\":1.5}}"
                    ).toByteArray(Charsets.UTF_8),
            ),
        )
        val outcome = translate(transport) as AdapterOutcome.Success
        assertNull(outcome.usageInputTokens)
        assertNull(outcome.usageOutputTokens)
    }

    @Test
    fun resetKindMappingAndSanitizedError() {
        val reset = FakeTransport(
            failure = CloudTransportException(
                AmbiguousOutcomeKind.CONNECTION_RESET,
            ),
        )
        val outcome = translate(reset) as AdapterOutcome.Ambiguous
        assertEquals(AmbiguousOutcomeKind.CONNECTION_RESET, outcome.kind)
        // Sanitized: outcome text never carries the API key.
        assertTrue(!outcome.toString().contains("test-key"))
    }

    @Test
    fun testConnectionSanitizedOutcomes() {
        val ok = FakeTransport(
            response = CloudHttpResponse(
                200,
                "{\"choices\":[{\"message\":{\"content\":\"pong\"}}]}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(
            adapter(ok).testConnection(
                endpoint, "test-key".toCharArray(), modelId,
            ) is TestConnectionOutcome.Reachable,
        )
        val rejected = FakeTransport(
            response = CloudHttpResponse(
                401,
                "{\"error\":{\"code\":\"invalid_api_key\"}}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(
            adapter(rejected).testConnection(
                endpoint, "test-key".toCharArray(), modelId,
            ) is TestConnectionOutcome.Rejected,
        )
    }

    @Test
    fun testConnection2xxIsReachableEvenWhenPartial() {
        // Gemini with tiny max_tokens can return finish_reason
        // length / empty content on HTTP 200. Reachability only.
        val partial = FakeTransport(
            response = CloudHttpResponse(
                200,
                ("{\"choices\":[{\"finish_reason\":\"length\"," +
                    "\"message\":{\"content\":\"\"}}]}")
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(
            adapter(partial).testConnection(
                endpoint, "test-key".toCharArray(), modelId,
            ) is TestConnectionOutcome.Reachable,
        )
        val body = String(
            partial.lastRequest!!.body, Charsets.UTF_8,
        )
        assertTrue(body.contains("\"max_tokens\":16"))
    }

    @Test
    fun geminiStructuredErrorIsVerifiedRejection() {
        val gemini = FakeTransport(
            response = CloudHttpResponse(
                400,
                ("{\"error\":{\"code\":400,\"message\":\"bad\"," +
                    "\"status\":\"INVALID_ARGUMENT\"}}")
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(gemini) is AdapterOutcome.Rejected)
        assertTrue(
            adapter(gemini).testConnection(
                endpoint, "test-key".toCharArray(), modelId,
            ) is TestConnectionOutcome.Rejected,
        )
    }

    @Test
    fun geminiAuthErrorIsRejectedUnknownStaysAmbiguous() {
        val auth = FakeTransport(
            response = CloudHttpResponse(
                403,
                ("{\"error\":{\"code\":403," +
                    "\"status\":\"PERMISSION_DENIED\"}}")
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(auth) is AdapterOutcome.Rejected)
        val unknown = FakeTransport(
            response = CloudHttpResponse(
                400, "not json".toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(unknown) is AdapterOutcome.Ambiguous)
        val malformed = FakeTransport(
            response = CloudHttpResponse(
                401,
                "{\"error\":{\"code\":{\"nested\":true}}}"
                    .toByteArray(Charsets.UTF_8),
            ),
        )
        assertTrue(translate(malformed) is AdapterOutcome.Ambiguous)
    }
}
