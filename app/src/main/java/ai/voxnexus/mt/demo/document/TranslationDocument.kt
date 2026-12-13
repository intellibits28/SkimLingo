package ai.voxnexus.mt.demo.document

import java.util.ArrayList
import java.util.Collections

@JvmInline
value class DocumentId(val value: String)

@JvmInline
value class SourceRevision(val value: String)

@JvmInline
value class BlockId(val value: String)

data class LanguagePair(val source: String, val target: String)

enum class ContentKind { TEXT, HEADING, PARAGRAPH, LIST_ITEM }

enum class Separation { LINE, PARAGRAPH, HEADING, LIST_ITEM }

enum class BlockStatus { PENDING, RUNNING, COMPLETED, FAILED, CANCELLED, STALE }

data class SourceLocation(val key: String)

data class BlockStructure(
    val separation: Separation,
    val parentKey: String? = null,
    val ordinalWithinParent: Int? = null,
)

data class ContentBlock(
    val id: BlockId,
    val order: Int,
    val kind: ContentKind,
    val sourceText: String,
    val sourceLocation: SourceLocation,
    val structure: BlockStructure,
)

/** Flat ordered, format-neutral source document. The input list is defensively copied. */
class TranslationDocument(
    val id: DocumentId,
    val sourceRevision: SourceRevision,
    val sourceFormat: String,
    blocks: List<ContentBlock>,
) {
    val blocks: List<ContentBlock> = Collections.unmodifiableList(ArrayList(blocks))

    init {
        require(this.blocks.map { it.order } == this.blocks.map { it.order }.sorted()) {
            "Document blocks must be in canonical reading order"
        }
        require(this.blocks.map { it.id }.distinct().size == this.blocks.size) {
            "Document block IDs must be unique"
        }
        require(this.blocks.map { it.order }.distinct().size == this.blocks.size) {
            "Document block order values must be unique"
        }
    }

    override fun equals(other: Any?): Boolean = other is TranslationDocument &&
        id == other.id && sourceRevision == other.sourceRevision && sourceFormat == other.sourceFormat &&
        blocks == other.blocks

    override fun hashCode(): Int = listOf(id, sourceRevision, sourceFormat, blocks).hashCode()

    override fun toString(): String =
        "TranslationDocument(id=$id, sourceRevision=$sourceRevision, sourceFormat=$sourceFormat, blocks=$blocks)"
}

data class TranslationError(val code: String)

data class TranslationRecord(
    val documentId: DocumentId,
    val blockId: BlockId,
    val sourceRevision: SourceRevision,
    val sourceHash: String,
    val pair: LanguagePair,
    val status: BlockStatus,
    /** May contain provisional text for failed/cancelled blocks; status remains authoritative. */
    val translatedText: String? = null,
    val error: TranslationError? = null,
) {
    init {
        require(status != BlockStatus.COMPLETED || translatedText != null) {
            "Completed translation records require translated text"
        }
    }
}
