package ai.voxnexus.mt.demo.cloud

import org.json.JSONArray
import org.json.JSONObject

/**
 * WP-04 first adapter: OpenAI-compatible chat completions (D-06),
 * non-streaming v1 (C3). G-09 mapping is conservative (C4):
 * VerifiedRejection only for HTTP 400/401/403/404/422 with a parseable
 * documented error body; 429/5xx/timeout/reset/disconnect/unparseable
 * are OUTCOME_UNKNOWN. Usage only from the response usage object
 * (D-10). Errors are sanitized: no key, header, context, or source
 * text ever appears in an outcome.
 */
sealed class AdapterOutcome {
    data class Success(
        val text: String,
        val usageInputTokens: Int?,
        val usageOutputTokens: Int?,
    ) : AdapterOutcome()

    /** Incomplete/unparseable response body after dispatch. */
    data object Partial : AdapterOutcome()

    data class Rejected(val rejection: VerifiedRejection) : AdapterOutcome()

    data class Ambiguous(
        val kind: AmbiguousOutcomeKind,
        val httpStatus: Int? = null,
        val retryAfter: RetryAfterParser.Result? = null,
    ) : AdapterOutcome()
}

sealed class TestConnectionOutcome {
    data object Reachable : TestConnectionOutcome()
    data class Rejected(val rejection: VerifiedRejection) :
        TestConnectionOutcome()
    data class Ambiguous(
        val kind: AmbiguousOutcomeKind,
        val diagnostic: CloudDiagnostic? = null,
    ) : TestConnectionOutcome()
}

class OpenAiCompatibleAdapter(
    private val transport: CloudTransport,
    private val providerId: ProviderId,
    private val adapterVersion: String = ADAPTER_VERSION,
) {
    /**
     * One translation dispatch. [apiKey] is used only to build the
     * Authorization header for this call and is never retained or
     * logged. Prompt composition is WP-05; WP-04 sends the supplied
     * system/user text exactly.
     */
    fun translate(
        endpoint: NormalizedEndpoint,
        apiKey: CharArray,
        modelId: ModelId,
        systemPrompt: String?,
        userText: String,
        requestId: String? = null,
    ): AdapterOutcome {
        val messages = JSONArray()
        if (systemPrompt != null) {
            messages.put(
                JSONObject().put("role", "system").put("content", systemPrompt),
            )
        }
        messages.put(JSONObject().put("role", "user").put("content", userText))
        val payload = JSONObject()
            .put("model", modelId.value)
            .put("messages", messages)
            .put("stream", false)
        val response = try {
            transport.post(request(endpoint, apiKey, payload), requestId)
        } catch (e: CloudTransportException) {
            return AdapterOutcome.Ambiguous(e.kind)
        }
        return mapResponse(response)
    }

    /**
     * Explicit Test Connection (C8): minimal documented request,
     * sanitized result. Billing/quota disclosure is the caller's
     * duty (WP-09); the result is never consent and touches no
     * request records.
     */
    fun testConnection(
        endpoint: NormalizedEndpoint,
        apiKey: CharArray,
        modelId: ModelId,
    ): TestConnectionOutcome {
        val payloadJson = runCatching {
            JSONObject()
                .put("model", modelId.value)
                .put(
                    "messages",
                    JSONArray().put(
                        JSONObject().put("role", "user").put("content", "ping"),
                    ),
                )
                .put("max_tokens", 16)
                .put("stream", false)
                ?.toString()
        }.getOrNull() ?: (
            "{\"model\":\"${escapeJsonString(modelId.value)}\"," +
                "\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]," +
                "\"max_tokens\":16,\"stream\":false}"
            )
        val startedNs = System.nanoTime()
        val response = try {
            transport.post(requestRaw(endpoint, apiKey, payloadJson))
        } catch (e: CloudTransportException) {
            return TestConnectionOutcome.Ambiguous(e.kind, e.diagnostic)
        }
        // Reachability only: any HTTP 2xx means the provider
        // accepted the test request. It is not proof that a
        // translation would succeed.
        if (response.statusCode in 200..299) {
            return TestConnectionOutcome.Reachable
        }
        return when (val outcome = mapResponse(response)) {
            is AdapterOutcome.Rejected ->
                TestConnectionOutcome.Rejected(outcome.rejection)
            else -> TestConnectionOutcome.Ambiguous(
                AmbiguousOutcomeKind.RESPONSE_LOST,
                CloudDiagnostic(
                    category = CloudFailureCategory.HTTP_RESPONSE,
                    phase = "read",
                    elapsedMs =
                        (System.nanoTime() - startedNs) / 1_000_000,
                    httpStatus = response.statusCode,
                    providerError = parseErrorCode(response.body),
                ),
            )
        }
    }

    /**
     * Explicit Ping / Test Connection returning [ConnectionCheckResult]
     * with latency and sanitized error text.
     */
    fun ping(
        endpoint: NormalizedEndpoint,
        apiKey: CharArray,
        modelId: ModelId,
    ): ConnectionCheckResult {
        val startedNs = System.nanoTime()
        return when (val outcome = testConnection(endpoint, apiKey, modelId)) {
            is TestConnectionOutcome.Reachable -> {
                val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L)
                    .coerceAtLeast(0L)
                ConnectionCheckResult.Success(latencyMs = elapsedMs)
            }
            is TestConnectionOutcome.Rejected -> ConnectionCheckResult.Rejected(
                code = outcome.rejection.rejectionCode,
                message = SecretScrubber.scrub(
                    "Provider rejected the request (${outcome.rejection.rejectionCode}).",
                ),
            )
            is TestConnectionOutcome.Ambiguous -> ConnectionCheckResult.Failure(
                message = SecretScrubber.scrub(
                    "Connection check failed (${outcome.kind}).",
                ),
                diagnosticSummary = outcome.diagnostic?.summary()?.let {
                    SecretScrubber.scrub(it)
                },
            )
        }
    }

    /**
     * Fetch chat/text model IDs from `GET {endpoint}/models`. Any error
     * message is sanitized via [SecretScrubber] and never exposes raw secrets
     * or query strings.
     */
    fun listModels(
        endpoint: NormalizedEndpoint,
        apiKey: CharArray,
    ): ModelFetchResult {
        val url = endpoint.value.trimEnd('/') + "/models"
        val secretCopy = String(apiKey)
        val response = try {
            transport.get(
                url = url,
                headers = mapOf("Authorization" to "Bearer $secretCopy"),
            )
        } catch (e: CloudTransportException) {
            val detail = e.diagnostic?.summary()
                ?: e.message
                ?: "Network error while fetching models."
            return ModelFetchResult.Failure(
                message = SecretScrubber.scrub(detail, listOf(secretCopy)),
            )
        } catch (e: Exception) {
            val detail = e.message ?: "Failed to fetch models."
            return ModelFetchResult.Failure(
                message = SecretScrubber.scrub(detail, listOf(secretCopy)),
            )
        }
        if (response.statusCode !in 200..299) {
            val code = parseErrorCode(response.body)
            val msg = if (code != null) {
                "Provider returned HTTP ${response.statusCode} ($code)."
            } else {
                "Provider returned HTTP ${response.statusCode}."
            }
            return ModelFetchResult.Failure(
                message = SecretScrubber.scrub(msg, listOf(secretCopy)),
                httpStatus = response.statusCode,
            )
        }
        val bodyText = String(response.body, Charsets.UTF_8)
        val ids = parseModelIds(bodyText)
            ?: return ModelFetchResult.Failure("Provider returned an unreadable models list.")
        val filtered = ids
            .asSequence()
            .filter { id ->
                val lower = id.lowercase()
                NON_CHAT_MODEL_KEYWORDS.none { lower.contains(it) }
            }
            .distinct()
            .sorted()
            .toList()
        return ModelFetchResult.Success(filtered)
    }

    private fun parseModelIds(bodyText: String): List<String>? {
        val jsonIds = runCatching {
            val data = JSONObject(bodyText).optJSONArray("data") ?: return@runCatching null
            (0 until data.length()).mapNotNull { idx ->
                data.optJSONObject(idx)?.optString("id")?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
        if (!jsonIds.isNullOrEmpty()) return jsonIds
        if (!bodyText.contains("\"data\"")) return null
        // Pure-JVM fallback when org.json stubs return null in unit tests.
        val matches = MODEL_ID_JSON_REGEX.findAll(bodyText)
            .map { it.groupValues[1] }
            .filter { it.isNotBlank() }
            .toList()
        return matches.ifEmpty {
            if (Regex(""""data"\s*:\s*\[\s*]""").containsMatchIn(bodyText)) {
                emptyList()
            } else {
                null
            }
        }
    }

    private fun request(
        endpoint: NormalizedEndpoint,
        apiKey: CharArray,
        payload: JSONObject,
    ): CloudHttpRequest = requestRaw(endpoint, apiKey, payload.toString())

    private fun requestRaw(
        endpoint: NormalizedEndpoint,
        apiKey: CharArray,
        rawJsonBody: String,
    ): CloudHttpRequest = CloudHttpRequest(
        url = endpoint.value.trimEnd('/') + "/chat/completions",
        headers = mapOf(
            "Content-Type" to "application/json",
            "Authorization" to "Bearer " + String(apiKey),
        ),
        body = rawJsonBody.toByteArray(Charsets.UTF_8),
    )

    private fun escapeJsonString(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun mapResponse(response: CloudHttpResponse): AdapterOutcome {
        if (response.statusCode in 200..299) {
            return parseSuccess(response.body)
        }
        if (response.statusCode in VERIFIED_REJECTION_STATUSES) {
            val code = parseErrorCode(response.body)
            if (code != null) {
                return AdapterOutcome.Rejected(
                    VerifiedRejection.fromDocumentedAdapterEvidence(
                        providerId = providerId,
                        adapterVersion = adapterVersion,
                        rejectionCode = code,
                    ),
                )
            }
        }
        // 429/5xx/other statuses and unparseable error bodies are
        // ambiguous: acceptance before rejection cannot be ruled out.
        return AdapterOutcome.Ambiguous(
            AmbiguousOutcomeKind.RESPONSE_LOST,
            httpStatus = response.statusCode,
            retryAfter = if (RetryPolicy.isCapacityStatus(response.statusCode)) {
                RetryAfterParser.parse(response.retryAfterHeader)
            } else {
                null
            },
        )
    }

    private fun parseSuccess(body: ByteArray): AdapterOutcome {
        val json = try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (e: Exception) {
            return AdapterOutcome.Partial
        }
        val choice = json.optJSONArray("choices")?.optJSONObject(0)
            ?: return AdapterOutcome.Partial
        val finishReason = choice.opt("finish_reason") as? String
        if (finishReason == "length" || finishReason == "content_filter") {
            return AdapterOutcome.Partial
        }
        val message = choice.optJSONObject("message")
            ?: return AdapterOutcome.Partial
        if (message.opt("refusal") is String) {
            return AdapterOutcome.Partial
        }
        // Strict string check: JSON null must never become "null".
        val rawContent = (message.opt("content") as? String)
            ?.takeIf { it.isNotEmpty() }
            ?: return AdapterOutcome.Partial
        val content = CloudOutputSanitizer.sanitize(rawContent)
            .takeIf { it.isNotBlank() }
            ?: return AdapterOutcome.Partial
        val usage = json.optJSONObject("usage")
        return AdapterOutcome.Success(
            text = content,
            usageInputTokens = usage?.optNonNegativeInt("prompt_tokens"),
            usageOutputTokens = usage?.optNonNegativeInt("completion_tokens"),
        )
    }

    private fun parseErrorCode(body: ByteArray): String? {
        val json = try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (e: Exception) {
            return null
        }
        val error = json.optJSONObject("error") ?: return null
        // OpenAI: string code/type. Gemini: numeric code plus
        // string status (e.g. 400 / INVALID_ARGUMENT).
        val code = (error.opt("code") as? String)
            ?: (error.opt("code") as? Number)?.toString()
            ?: (error.opt("status") as? String)
            ?: (error.opt("type") as? String)
            ?: return null
        // Allowlist: provider text is never stored verbatim.
        return code.takeIf { REJECTION_CODE_REGEX.matches(it) }
    }

    private fun JSONObject.optNonNegativeInt(name: String): Int? {
        // D-10: only genuine JSON integers; strings/floats are null.
        val value = opt(name) as? Int ?: return null
        return value.takeIf { it >= 0 }
    }

    companion object {
        const val ADAPTER_VERSION: String = "openai-compatible-v1"
        private val VERIFIED_REJECTION_STATUSES =
            setOf(400, 401, 403, 404, 422)
        private val REJECTION_CODE_REGEX =
            Regex("[A-Za-z0-9_.\\-]{1,64}")
        private val MODEL_ID_JSON_REGEX =
            Regex(""""id"\s*:\s*"([^"\\]+)"""")
        private val NON_CHAT_MODEL_KEYWORDS = listOf(
            "embedding", "aqa", "image", "audio", "tts", "whisper",
            "dall-e", "moderation", "rerank", "veo", "imagen", "lyria",
        )
    }
}
