package ai.voxnexus.mt.demo.glossary

import ai.voxnexus.mt.demo.document.ContentHashes
import java.nio.charset.StandardCharsets
import java.util.Locale

data class GlossaryEntry(
    val id: String,
    val sourceTerm: String,
    val targetTerm: String,
    val sourceLang: String,
    val targetLang: String,
    val caseSensitive: Boolean = false,
    val updatedAtMs: Long = 0L,
)

data class GlossaryCandidate(
    val term: String,
    val count: Int,
)

/**
 * Deterministic normalization and ID helpers for [GlossaryEntry] items.
 */
object GlossaryKeys {
    private val WHITESPACE_RUN = Regex("\\s+")

    fun normalizeTerm(term: String, caseSensitive: Boolean = false): String {
        val collapsed = term.trim().replace(WHITESPACE_RUN, " ")
        return if (caseSensitive) collapsed else collapsed.lowercase(Locale.ROOT)
    }

    fun canonicalKey(
        sourceLang: String,
        targetLang: String,
        sourceTerm: String,
    ): String {
        val sLang = sourceLang.trim().lowercase(Locale.ROOT)
        val tLang = targetLang.trim().lowercase(Locale.ROOT)
        val normalized = normalizeTerm(sourceTerm, caseSensitive = false)
        return "$sLang\u0000$tLang\u0000$normalized"
    }

    fun entryId(
        sourceLang: String,
        targetLang: String,
        sourceTerm: String,
    ): String {
        val descriptor = "gloss-v1\u0000${canonicalKey(sourceLang, targetLang, sourceTerm)}"
        return "gloss-v1:${ContentHashes.sha256Hex(descriptor.toByteArray(StandardCharsets.UTF_8)).take(24)}"
    }
}
