package ai.voxnexus.mt.demo.cloud

sealed interface SingleTextValidationResult {
    data class Valid(val text: String) : SingleTextValidationResult

    data class PlaceholderMismatch(
        val missing: Map<String, Int>,
        val duplicated: Map<String, Int>,
        val unexpected: Map<String, Int>,
    ) : SingleTextValidationResult
}

/**
 * Pure-JVM validator for Home single-text Cloud responses (Rev 3).
 *
 * Applies the narrowly guarded Option 2A outer-wrapper unwrap (single
 * matching pair, zero outer text, zero malformed/nested/repeated wrappers,
 * source-tag preservation, zero inner-content sanitization) and then verifies
 * exact multiset placeholder equality with zero normalization.
 */
object SingleTextOutputValidator {

    fun unwrapSingleOuterDelimiter(
        sourceText: String,
        rawOutput: String,
        delimiterTag: String?,
    ): String {
        if (delimiterTag.isNullOrEmpty() ||
            PromptComposer.containsDelimiterTag(sourceText, delimiterTag)
        ) {
            return rawOutput
        }
        val openTag = "<$delimiterTag>"
        val closeTag = "</$delimiterTag>"
        val trimmedOuter = rawOutput.trim()
        if (!trimmedOuter.startsWith(openTag) ||
            !trimmedOuter.endsWith(closeTag) ||
            trimmedOuter.length < openTag.length + closeTag.length
        ) {
            return rawOutput
        }
        val innerRaw = trimmedOuter.substring(
            openTag.length,
            trimmedOuter.length - closeTag.length,
        )
        val innerTagRegex = Regex(
            "(?i)</?${Regex.escape(delimiterTag)}(?![A-Za-z0-9_])",
        )
        if (innerTagRegex.containsMatchIn(innerRaw)) {
            return rawOutput
        }
        var unwrapped = innerRaw
        if (unwrapped.startsWith("\r\n")) {
            unwrapped = unwrapped.substring(2)
        } else if (unwrapped.startsWith("\n")) {
            unwrapped = unwrapped.substring(1)
        }
        if (unwrapped.endsWith("\r\n")) {
            unwrapped = unwrapped.substring(0, unwrapped.length - 2)
        } else if (unwrapped.endsWith("\n")) {
            unwrapped = unwrapped.substring(0, unwrapped.length - 1)
        }
        return unwrapped
    }

    fun validate(
        sourceText: String,
        rawOutput: String,
        delimiterTag: String?,
    ): SingleTextValidationResult {
        val candidate = unwrapSingleOuterDelimiter(
            sourceText = sourceText,
            rawOutput = rawOutput,
            delimiterTag = delimiterTag,
        )
        val sourceCounts = PromptComposer.countSingleTextPlaceholders(sourceText)
        val outputCounts = PromptComposer.countSingleTextPlaceholders(candidate)
        if (sourceCounts == outputCounts) {
            return SingleTextValidationResult.Valid(candidate)
        }
        val missing = linkedMapOf<String, Int>()
        val duplicated = linkedMapOf<String, Int>()
        val unexpected = linkedMapOf<String, Int>()
        val allTokens = LinkedHashSet<String>(sourceCounts.size + outputCounts.size).apply {
            addAll(sourceCounts.keys)
            addAll(outputCounts.keys)
        }
        for (token in allTokens) {
            val src = sourceCounts[token] ?: 0
            val out = outputCounts[token] ?: 0
            when {
                src == 0 && out > 0 -> unexpected[token] = out
                out < src -> missing[token] = src - out
                out > src -> duplicated[token] = out - src
            }
        }
        return SingleTextValidationResult.PlaceholderMismatch(
            missing = missing,
            duplicated = duplicated,
            unexpected = unexpected,
        )
    }
}
