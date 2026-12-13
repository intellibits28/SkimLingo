package ai.voxnexus.mt.demo.document.text

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.document.adapter.AdaptedDocument

class TextOutputAdapter(private val sessions: TextAdapterSessions) {
    /** Rebuilds the legacy line result. Missing trailing records are allowed only after failure/cancellation. */
    fun render(
        adapted: AdaptedDocument,
        records: Collection<TranslationRecord>,
        pair: LanguagePair,
        processedLineCount: Int,
    ): String {
        val session = sessions.resolve(adapted)
        require(processedLineCount in 0..session.lineSlots.size) { "Invalid processed line count" }
        val blocks = adapted.document.blocks.associateBy { it.id }
        val byId = LinkedHashMap<BlockId, TranslationRecord>()
        records.forEach { record ->
            val block = blocks[record.blockId]
                ?: throw IllegalArgumentException("Translation record does not belong to this document")
            require(record.documentId == adapted.document.id) {
                "Translation record belongs to another document"
            }
            require(record.sourceRevision == adapted.document.sourceRevision) {
                "Translation record has a stale source revision"
            }
            require(record.sourceHash == block.sourceHash && record.sourceHash == TextInputAdapter.sourceHash(block)) {
                "Translation record source does not match its block"
            }
            require(record.pair == pair) { "Translation record language pair does not match this output" }
            require(byId.put(record.blockId, record) == null) { "Duplicate block translation record" }
        }

        val rendered = ArrayList<String>(processedLineCount)
        session.lineSlots.take(processedLineCount).forEach { slot ->
            when (slot) {
                TextAdapterSessions.LineSlot.Separator -> rendered += ""
                is TextAdapterSessions.LineSlot.Block -> {
                    val record = byId[slot.blockId]
                        ?: throw IllegalStateException("Missing translation record for text block ${slot.blockId.value}")
                    require(record.translatedText != null || record.status != BlockStatus.COMPLETED) {
                        "Completed text block has no translated text"
                    }
                    rendered += record.translatedText.orEmpty()
                }
            }
        }
        require(byId.keys.all { id -> blocks.containsKey(id) })
        val renderedBlockIds = session.lineSlots.take(processedLineCount)
            .filterIsInstance<TextAdapterSessions.LineSlot.Block>()
            .map { it.blockId }
            .toSet()
        require(byId.keys.all { it in renderedBlockIds }) { "Translation record is beyond the processed source prefix" }
        return rendered.joinToString("\n")
    }
}
