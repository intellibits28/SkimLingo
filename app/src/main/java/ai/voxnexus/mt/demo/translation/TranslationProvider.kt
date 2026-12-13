package ai.voxnexus.mt.demo.translation

import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure

/**
 * One bounded plain-text translation request sent to a [TranslationProvider].
 * Frozen in M2 Stage 0; contains no provider-specific or format-specific types.
 */
data class TranslationRequest(
    val text: String,
    val pair: LanguagePair,
    val streamPartials: Boolean = true,
) {
    init {
        require(text.isNotBlank()) { "TranslationRequest text must not be blank" }
        require(pair.source.isNotBlank()) { "TranslationRequest source language must not be blank" }
        require(pair.target.isNotBlank()) { "TranslationRequest target language must not be blank" }
    }
}

/** Incremental text emitted while a single bounded request is running. */
data class PartialTranslation(val text: String)

/** Neutral outcome of one bounded [TranslationProvider.translate] call. */
sealed interface ProviderResult {
    data class Completed(
        val text: String,
        val truncated: Boolean,
        val metrics: ProviderMetrics,
    ) : ProviderResult

    data class Cancelled(
        val partialText: String,
        val metrics: ProviderMetrics,
    ) : ProviderResult

    data class Failed(
        val failure: TranslationFailure,
        val partialText: String? = null,
        val metrics: ProviderMetrics? = null,
    ) : ProviderResult
}

/**
 * Provider-neutral single-segment translation port frozen in M2 Stage 0.
 * Implementations serialize native/model inference so concurrent calls never overlap.
 */
interface TranslationProvider {
    val providerId: String
    val supportedLanguages: List<String>

    /**
     * Translates one bounded plain-text segment. Implementations must map provider-specific
     * errors into [ProviderResult.Failed] instead of throwing engine exceptions.
     */
    suspend fun translate(
        request: TranslationRequest,
        onPartial: (PartialTranslation) -> Unit = {},
    ): ProviderResult

    /** Stops any running translation request. Must be thread-safe and idempotent. */
    fun cancel()
}
