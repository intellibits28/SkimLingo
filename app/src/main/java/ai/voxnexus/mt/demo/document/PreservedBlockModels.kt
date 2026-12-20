package ai.voxnexus.mt.demo.document

/**
 * Classification of structural or unsupported source blocks that SkimLingo preserves
 * unchanged in exported output by design (never silently dropped and never counted as failed).
 */
enum class PreservedBlockKind {
    TABLE,
    MATH,
    PREFORMATTED_CODE,
    SVG_OR_MEDIA,
    RAW_HTML,
    FRONT_MATTER,
    CODE_OR_SYMBOL_ONLY,
}

data class PreservedBlockNote(
    val chapterKey: String,
    val kind: PreservedBlockKind,
    val location: String,
    val tagOrSyntax: String,
    val preview: String? = null,
)

data class ChapterImportNoteSummary(
    val chapterKey: String,
    val chapterTitle: String,
    val countsByKind: Map<PreservedBlockKind, Int>,
    val notes: List<PreservedBlockNote>,
) {
    val totalCount: Int
        get() = notes.size
}

data class BookImportReport(
    val notes: List<PreservedBlockNote> = emptyList(),
    val chaptersWithNotes: List<ChapterImportNoteSummary> = emptyList(),
) {
    val totalPreservedCount: Int
        get() = notes.size

    val countsByKind: Map<PreservedBlockKind, Int> by lazy(LazyThreadSafetyMode.NONE) {
        if (notes.isEmpty()) {
            emptyMap()
        } else {
            val counts = LinkedHashMap<PreservedBlockKind, Int>()
            for (note in notes) {
                counts[note.kind] = (counts[note.kind] ?: 0) + 1
            }
            counts
        }
    }

    fun countForChapter(chapterKey: String): Int =
        chaptersWithNotes.firstOrNull { it.chapterKey == chapterKey }?.totalCount ?: 0

    companion object {
        val EMPTY: BookImportReport = BookImportReport()

        fun fromNotes(
            notes: List<PreservedBlockNote>,
            chapterTitlesByKey: Map<String, String>,
        ): BookImportReport {
            if (notes.isEmpty()) return EMPTY
            val grouped = LinkedHashMap<String, MutableList<PreservedBlockNote>>()
            for (note in notes) {
                grouped.getOrPut(note.chapterKey) { mutableListOf() } += note
            }
            val summaries = grouped.entries.map { (chapterKey, chapterNotes) ->
                val counts = LinkedHashMap<PreservedBlockKind, Int>()
                for (note in chapterNotes) {
                    counts[note.kind] = (counts[note.kind] ?: 0) + 1
                }
                val title = chapterTitlesByKey[chapterKey]
                    ?.takeIf { it.isNotBlank() }
                    ?: chapterKey.ifBlank { "Document" }
                ChapterImportNoteSummary(
                    chapterKey = chapterKey,
                    chapterTitle = title,
                    countsByKind = counts,
                    notes = chapterNotes.toList(),
                )
            }
            return BookImportReport(
                notes = notes.toList(),
                chaptersWithNotes = summaries,
            )
        }
    }
}
