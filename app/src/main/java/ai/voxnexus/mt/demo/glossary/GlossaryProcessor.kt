package ai.voxnexus.mt.demo.glossary

import ai.voxnexus.mt.demo.document.ContentHashes
import java.nio.charset.StandardCharsets

data class GlossaryPlaceholderMapping(
    val token: String,
    val sourceTerm: String,
    val targetTerm: String,
    val expectedCount: Int,
)

data class AppliedGlossary(
    val maskedText: String,
    val mappings: List<GlossaryPlaceholderMapping>,
    val preExistingXnameTokens: Set<String> = emptySet(),
)

data class RestoredGlossary(
    val text: String,
    val droppedTerms: List<String>,
    val leakedTokensRemoved: List<String> = emptyList(),
)

/**
 * Pure-JVM `XNAME<N>X` placeholder substitution and post-translation restoration for [GlossaryEntry].
 *
 * Pre-existing `X<TYPE><N>X` inline markup placeholders are preserved untouched, longest source terms
 * match first, and ASCII word boundaries guard Latin terms from partial-word corruption.
 */
object GlossaryProcessor {
    private val EXISTING_PLACEHOLDER_REGEX = Regex("X[A-Z]+[1-9][0-9]*X")
    private val EXISTING_XNAME_REGEX = Regex("XNAME([1-9][0-9]*)X")
    private val ANY_XNAME_VARIANT_REGEX = Regex(
        "(?<![A-Za-z0-9])X\\s*NAME\\s*[1-9][0-9]*\\s*X(?![A-Za-z0-9])",
        RegexOption.IGNORE_CASE,
    )
    private val MULTI_SPACE_REGEX = Regex(" {2,}")

    private data class SpanMatch(
        val start: Int,
        val endExclusive: Int,
        val entry: GlossaryEntry,
    )

    fun apply(
        text: String,
        entries: List<GlossaryEntry>,
    ): AppliedGlossary {
        if (text.isEmpty() || entries.isEmpty()) {
            return AppliedGlossary(maskedText = text, mappings = emptyList())
        }
        val preExisting = EXISTING_XNAME_REGEX.findAll(text).map { it.value }.toSet()
        val matches = collectNonOverlappingMatches(text, entries)
        if (matches.isEmpty()) {
            return AppliedGlossary(
                maskedText = text,
                mappings = emptyList(),
                preExistingXnameTokens = preExisting,
            )
        }

        val usedIndices = HashSet<Int>()
        for (m in EXISTING_XNAME_REGEX.findAll(text)) {
            m.groupValues[1].toIntOrNull()?.let { usedIndices += it }
        }

        var nextIndex = 1
        fun allocateToken(): String {
            while (nextIndex in usedIndices) {
                nextIndex++
            }
            val allocated = "XNAME${nextIndex}X"
            usedIndices += nextIndex
            nextIndex++
            return allocated
        }

        val tokenByCanonicalKey = LinkedHashMap<String, String>()
        val targetByToken = LinkedHashMap<String, GlossaryEntry>()
        val countByToken = LinkedHashMap<String, Int>()

        val sb = StringBuilder(text.length)
        var cursor = 0
        for (span in matches) {
            if (span.start > cursor) {
                sb.append(text, cursor, span.start)
            }
            val key = GlossaryKeys.canonicalKey(
                sourceLang = span.entry.sourceLang,
                targetLang = span.entry.targetLang,
                sourceTerm = span.entry.sourceTerm,
            ) + "\u0000" + span.entry.targetTerm.trim()
            val token = tokenByCanonicalKey.getOrPut(key) {
                allocateToken().also { created ->
                    targetByToken[created] = span.entry
                }
            }
            countByToken[token] = (countByToken[token] ?: 0) + 1
            sb.append(token)
            cursor = span.endExclusive
        }
        if (cursor < text.length) {
            sb.append(text, cursor, text.length)
        }

        val mappings = targetByToken.entries.map { (token, entry) ->
            GlossaryPlaceholderMapping(
                token = token,
                sourceTerm = entry.sourceTerm.trim(),
                targetTerm = entry.targetTerm.trim(),
                expectedCount = countByToken[token] ?: 1,
            )
        }
        return AppliedGlossary(
            maskedText = sb.toString(),
            mappings = mappings,
            preExistingXnameTokens = preExisting,
        )
    }

    fun restore(
        translatedText: String,
        applied: AppliedGlossary,
    ): RestoredGlossary {
        if (applied.mappings.isEmpty()) {
            return RestoredGlossary(text = translatedText, droppedTerms = emptyList())
        }
        var current = translatedText
        val dropped = mutableListOf<String>()

        for (mapping in applied.mappings) {
            val token = mapping.token
            val target = mapping.targetTerm
            var matchedAny = false
            if (current.contains(token)) {
                current = current.replace(token, target)
                matchedAny = true
            }
            val relaxed = variantRegexFor(token)
            if (relaxed.containsMatchIn(current)) {
                current = relaxed.replace(current) { target }
                matchedAny = true
            }
            if (!matchedAny) {
                dropped += mapping.sourceTerm
            }
        }

        val leaked = mutableListOf<String>()
        if (ANY_XNAME_VARIANT_REGEX.containsMatchIn(current)) {
            current = ANY_XNAME_VARIANT_REGEX.replace(current) { match ->
                if (match.value in applied.preExistingXnameTokens) {
                    match.value
                } else {
                    leaked += match.value
                    ""
                }
            }
            if (leaked.isNotEmpty()) {
                current = current.replace(MULTI_SPACE_REGEX, " ").trim()
            }
        }
        return RestoredGlossary(
            text = current,
            droppedTerms = dropped.distinct(),
            leakedTokensRemoved = leaked.distinct(),
        )
    }

    fun restorePartial(
        partialText: String,
        applied: AppliedGlossary,
    ): String {
        if (partialText.isEmpty() || applied.mappings.isEmpty()) return partialText
        var current = partialText
        for (mapping in applied.mappings) {
            val token = mapping.token
            val target = mapping.targetTerm
            if (current.contains(token)) {
                current = current.replace(token, target)
            }
            val relaxed = variantRegexFor(token)
            if (relaxed.containsMatchIn(current)) {
                current = relaxed.replace(current) { target }
            }
        }
        return current
    }

    private fun variantRegexFor(token: String): Regex {
        val numberPart = token.removePrefix("XNAME").removeSuffix("X")
        return Regex(
            "(?<![A-Za-z0-9])X\\s*NAME\\s*${Regex.escape(numberPart)}\\s*X(?![A-Za-z0-9])",
            RegexOption.IGNORE_CASE,
        )
    }

    fun matchingEntries(
        text: String,
        entries: List<GlossaryEntry>,
    ): List<GlossaryEntry> {
        if (text.isEmpty() || entries.isEmpty()) return emptyList()
        return collectNonOverlappingMatches(text, entries)
            .map { it.entry }
            .distinctBy { it.id to it.targetTerm.trim() }
    }

    /**
     * Returns a deterministic fingerprint for the glossary entries matching [text], or `""` when no
     * entry matches so existing M3-M5 cache hashes remain 100% compatible.
     */
    fun blockFingerprint(
        text: String,
        entries: List<GlossaryEntry>,
    ): String {
        val matched = matchingEntries(text, entries)
        if (matched.isEmpty()) return ""
        val ordered = matched.sortedWith(
            compareBy<GlossaryEntry>(
                { it.sourceTerm.trim() },
                { it.targetTerm.trim() },
                { it.caseSensitive },
            ),
        )
        val descriptor = buildString {
            append("gloss-fp-v1\u0000")
            append(
                ordered.joinToString("\u0001") {
                    "${it.sourceTerm.trim()}\u0000${it.targetTerm.trim()}\u0000${it.caseSensitive}"
                },
            )
        }
        return ContentHashes.sha256Hex(descriptor.toByteArray(StandardCharsets.UTF_8))
    }

    private fun collectNonOverlappingMatches(
        text: String,
        entries: List<GlossaryEntry>,
    ): List<SpanMatch> {
        val validEntries = entries
            .mapNotNull { entry ->
                val cleanSource = entry.sourceTerm.trim()
                val cleanTarget = entry.targetTerm.trim()
                if (cleanSource.isEmpty() || cleanTarget.isEmpty()) null
                else entry.copy(sourceTerm = cleanSource, targetTerm = cleanTarget)
            }
            .sortedWith(
                compareByDescending<GlossaryEntry> { it.sourceTerm.length }
                    .thenBy { !it.caseSensitive }
                    .thenBy { it.sourceTerm },
            )
        if (validEntries.isEmpty()) return emptyList()

        val occupied = BooleanArray(text.length)
        val placeholderMask = BooleanArray(text.length)
        for (tokenMatch in EXISTING_PLACEHOLDER_REGEX.findAll(text)) {
            for (idx in tokenMatch.range) {
                if (idx in occupied.indices) {
                    occupied[idx] = true
                    placeholderMask[idx] = true
                }
            }
        }

        val collected = mutableListOf<SpanMatch>()
        for (entry in validEntries) {
            val term = entry.sourceTerm
            val ignoreCase = !entry.caseSensitive
            val checkStartBoundary = isAsciiWordChar(term.first())
            val checkEndBoundary = isAsciiWordChar(term.last())

            var searchFrom = 0
            while (searchFrom <= text.length - term.length) {
                val found = text.indexOf(term, startIndex = searchFrom, ignoreCase = ignoreCase)
                if (found < 0) break
                val endExclusive = found + term.length

                val startBoundaryOk = !checkStartBoundary ||
                    found == 0 ||
                    placeholderMask[found - 1] ||
                    !isAsciiWordChar(text[found - 1])
                val endBoundaryOk = !checkEndBoundary ||
                    endExclusive == text.length ||
                    placeholderMask[endExclusive] ||
                    !isAsciiWordChar(text[endExclusive])

                var overlaps = false
                if (startBoundaryOk && endBoundaryOk) {
                    for (i in found until endExclusive) {
                        if (occupied[i]) {
                            overlaps = true
                            break
                        }
                    }
                }

                if (startBoundaryOk && endBoundaryOk && !overlaps) {
                    for (i in found until endExclusive) {
                        occupied[i] = true
                    }
                    collected += SpanMatch(start = found, endExclusive = endExclusive, entry = entry)
                    searchFrom = endExclusive
                } else {
                    searchFrom = found + 1
                }
            }
        }
        return collected.sortedBy { it.start }
    }

    private fun isAsciiWordChar(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '_'
}
