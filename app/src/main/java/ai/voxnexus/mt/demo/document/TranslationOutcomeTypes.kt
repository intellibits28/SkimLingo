package ai.voxnexus.mt.demo.document

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Provider-neutral failure categories frozen in M2 Stage 0 (Decision 5 / Option 5A).
 * Shared translation and UI error paths map these values instead of VoxNexus native codes.
 */
enum class TranslationFailureKind {
    /** Segment exceeded provider input limit; orchestrator may trigger sentence/chunk fallback. */
    INPUT_TOO_LONG,
    UNSUPPORTED_LANGUAGE,
    INVALID_INPUT,
    /** Engine stopped at output token cap; block must never be marked COMPLETED. */
    OUTPUT_TRUNCATED,
    /** Inline ASCII placeholder verification failed (Decision 2 / Option 2A-Hybrid). */
    PLACEHOLDER_MISMATCH,
    MODEL_UNAVAILABLE,
    INFERENCE_ERROR,
    CANCELLED,
    INTERNAL_ERROR,
}

/** Structured provider-neutral translation failure carried by records and provider results. */
data class TranslationFailure(
    val kind: TranslationFailureKind,
    val retryable: Boolean,
    val detail: String? = null,
    val providerCode: String? = null,
)

/** Non-fatal block-level quality or fallback warnings frozen in M2 Stage 0. */
enum class TranslationWarning {
    TRUNCATED_FALLBACK,
    /** Stylistic-only inline tags dropped after plain-text retry (never used for `<a href>` links). */
    INLINE_MARKUP_DROPPED,
    /** Dropped image or note reference was re-appended at block end during export/repair. */
    MARKER_REPAIRED,
    /** Emphasized segment stayed untranslated in source language even after emphasis-stripped retry. */
    COPY_THROUGH_RETAINED,
    SUSPICIOUSLY_SHORT,
}

/**
 * Provider-neutral execution metrics frozen in M2 Stage 0 (Decision 5 / Option 5A).
 * [wallMs] is always required; token and stage timings are nullable so non-GGUF providers can omit them.
 */
data class ProviderMetrics(
    val wallMs: Double,
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val encodeMs: Double? = null,
    val firstTokenMs: Double? = null,
    val decodeMs: Double? = null,
) {
    init {
        require(wallMs >= 0.0) { "wallMs must be non-negative" }
        require(inputTokens == null || inputTokens >= 0) { "inputTokens must be non-negative" }
        require(outputTokens == null || outputTokens >= 0) { "outputTokens must be non-negative" }
        require(encodeMs == null || encodeMs >= 0.0) { "encodeMs must be non-negative" }
        require(firstTokenMs == null || firstTokenMs >= 0.0) { "firstTokenMs must be non-negative" }
        require(decodeMs == null || decodeMs >= 0.0) { "decodeMs must be non-negative" }
    }

    /** Decoder speed in tokens per second when both [outputTokens] and positive [decodeMs] are present. */
    val tokensPerSecond: Double?
        get() = if (outputTokens != null && decodeMs != null && decodeMs > 0.0) {
            outputTokens * 1000.0 / decodeMs
        } else {
            null
        }
}

/** Pure-JVM SHA-256 helper for format-neutral block source hashing. */
object ContentHashes {
    fun canonicalBlockHash(
        locationKey: String,
        sourceText: String,
        expectedPlaceholders: List<String> = emptyList(),
    ): String {
        val descriptor = buildString {
            append("block-v1\u0000")
            append(locationKey)
            append('\u0000')
            append(sourceText)
            if (expectedPlaceholders.isNotEmpty()) {
                append('\u0000')
                append(expectedPlaceholders.joinToString(","))
            }
        }
        return sha256Hex(descriptor.toByteArray(StandardCharsets.UTF_8))
    }

    fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
}
