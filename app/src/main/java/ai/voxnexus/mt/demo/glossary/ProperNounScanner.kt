package ai.voxnexus.mt.demo.glossary

import java.util.Locale

/**
 * Pure-JVM proper-noun candidate extractor scanning capitalized multi-occurrence Latin terms
 * while filtering common sentence-initial stopwords and existing glossary entries.
 */
object ProperNounScanner {
    private val PLACEHOLDER_REGEX = Regex("X[A-Z]+[1-9][0-9]*X")
    private val CAPITALIZED_WORD_REGEX = Regex("\\b[A-Z][a-z]{2,}\\b")

    private val STOPWORDS = setOf(
        "The", "This", "That", "There", "They", "Their", "These", "Those",
        "When", "Where", "What", "Which", "While", "With", "Without", "Within",
        "After", "Before", "Because", "Since", "During", "Under", "Between", "Through",
        "Into", "From", "However", "Although", "Chapter", "Letter",
        "And", "But", "For", "Not", "You", "Your", "She", "Her", "His", "Him", "Our",
        "Who", "Why", "How", "All", "One", "Two", "Now", "Then", "Here",
        "Some", "Many", "Most", "Such", "Only", "Very", "Just", "Still", "Even",
        "Also", "Well", "Yet", "Thus", "Yes", "May", "Can", "Could", "Would",
        "Should", "Might", "Must", "Have", "Had", "Has", "Was", "Were", "Are",
        "Will", "Did", "Does",
    )

    fun scan(
        texts: Sequence<String>,
        existingSourceTerms: Set<String> = emptySet(),
        minOccurrences: Int = 2,
        limit: Int = 20,
    ): List<GlossaryCandidate> {
        if (limit <= 0) return emptyList()
        val threshold = minOccurrences.coerceAtLeast(1)
        val existingLower = existingSourceTerms
            .mapNotNull { it.trim().takeIf(String::isNotEmpty)?.lowercase(Locale.ROOT) }
            .toSet()

        val counts = HashMap<String, Int>()
        for (raw in texts) {
            if (raw.isBlank()) continue
            val stripped = PLACEHOLDER_REGEX.replace(raw, " ")
            for (match in CAPITALIZED_WORD_REGEX.findAll(stripped)) {
                val word = match.value
                if (word in STOPWORDS) continue
                if (word.lowercase(Locale.ROOT) in existingLower) continue
                counts[word] = (counts[word] ?: 0) + 1
            }
        }

        return counts.entries
            .asSequence()
            .filter { it.value >= threshold }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { (term, count) -> GlossaryCandidate(term = term, count = count) }
            .toList()
    }
}
