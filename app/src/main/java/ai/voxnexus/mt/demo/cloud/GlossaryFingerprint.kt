package ai.voxnexus.mt.demo.cloud

import java.io.ByteArrayOutputStream

/**
 * WP-05 glossary fingerprint (Scope Freeze 6bd5e28c..., E4 ratified
 * 2026-12-24). Algorithm frozen here; Room storage and legacy
 * migration stay in WP-06. Feeds the WP-03A glossary component:
 * absent glossary is null there, present-empty fingerprints to the
 * empty vector -- the two never collapse.
 */
data class GlossaryEntry(val source: String, val target: String) {
    init {
        require(source.isNotEmpty()) { "glossary source must not be empty" }
        require(target.isNotEmpty()) { "glossary target must not be empty" }
    }
}

object GlossaryFingerprint {
    const val DOMAIN_HEADER: String =
        "skimlingo-cloud-glossary-fingerprint-v1"

    /**
     * SHA-256 of canonical bytes: domain header, then entries sorted
     * by (source, target), each as length-prefixed source/target
     * lines. Exact text, no normalization. Duplicate entries are
     * kept (they change the fingerprint) -- deduplication is a
     * storage concern (WP-06), never silent here.
     */
    fun fingerprint(entries: List<GlossaryEntry>): String {
        val sorted = entries.sortedWith(
            compareBy<GlossaryEntry> { it.source }.thenBy { it.target },
        )
        val out = ByteArrayOutputStream()
        out.write(DOMAIN_HEADER.toByteArray(Charsets.UTF_8))
        out.write('\n'.code)
        for (entry in sorted) {
            writeField(out, "source", entry.source)
            writeField(out, "target", entry.target)
        }
        return sha256Hex(out.toByteArray())
    }

    private fun writeField(
        out: ByteArrayOutputStream,
        name: String,
        value: String,
    ) {
        val raw = value.toByteArray(Charsets.UTF_8)
        out.write("$name=${raw.size}:".toByteArray(Charsets.UTF_8))
        out.write(raw)
        out.write('\n'.code)
    }
}
