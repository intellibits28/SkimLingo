package ai.voxnexus.mt.demo.glossary

import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest

/**
 * Pure-JVM [TranslationProvider] decorator applying `XNAME<N>X` glossary substitution before
 * sending requests to [delegate] and restoring exact target terms afterwards.
 */
class GlossaryTranslationProvider(
    private val delegate: TranslationProvider,
    private val entries: List<GlossaryEntry>,
    private val onGlossaryDropped: (List<String>) -> Unit = {},
) : TranslationProvider {
    override val providerId: String
        get() = delegate.providerId

    override val supportedLanguages: List<String>
        get() = delegate.supportedLanguages

    override suspend fun translate(
        request: TranslationRequest,
        onPartial: (PartialTranslation) -> Unit,
    ): ProviderResult {
        val scoped = entries.filter { entry ->
            entry.sourceLang.equals(request.pair.source.trim(), ignoreCase = true) &&
                entry.targetLang.equals(request.pair.target.trim(), ignoreCase = true)
        }
        val applied = GlossaryProcessor.apply(request.text, scoped)
        if (applied.mappings.isEmpty()) {
            return delegate.translate(request, onPartial)
        }

        val maskedRequest = request.copy(text = applied.maskedText)
        val rawResult = delegate.translate(maskedRequest) { partial ->
            onPartial(PartialTranslation(GlossaryProcessor.restorePartial(partial.text, applied)))
        }

        return when (rawResult) {
            is ProviderResult.Completed -> {
                val restored = GlossaryProcessor.restore(rawResult.text, applied)
                val issues = (restored.droppedTerms + restored.leakedTokensRemoved).distinct()
                if (issues.isNotEmpty()) {
                    onGlossaryDropped(issues)
                }
                rawResult.copy(text = restored.text)
            }
            is ProviderResult.Cancelled -> rawResult.copy(
                partialText = GlossaryProcessor.restorePartial(rawResult.partialText, applied),
            )
            is ProviderResult.Failed -> rawResult.copy(
                partialText = rawResult.partialText?.let { GlossaryProcessor.restorePartial(it, applied) },
            )
        }
    }

    override fun cancel() {
        delegate.cancel()
    }
}
