package ai.voxnexus.mt.demo.document

import java.util.ArrayList
import java.util.Collections

@JvmInline
value class DocumentId(val value: String)

@JvmInline
value class SourceRevision(val value: String)

/**
 * Opaque block identifier within a [TranslationDocument].
 * Shared translation core must never parse format-specific prefixes from [value].
 */
@JvmInline
value class BlockId(val value: String)

data class LanguagePair(val source: String, val target: String)

enum class ContentKind {
    TEXT,
    HEADING,
    PARAGRAPH,
    LIST_ITEM,
    BLOCKQUOTE,
    CAPTION,
    DEFINITION,
    TABLE_CELL,
}

enum class Separation {
    LINE,
    PARAGRAPH,
    HEADING,
    LIST_ITEM,
    SECTION,
}

enum class BlockStatus { PENDING, RUNNING, COMPLETED, FAILED, CANCELLED, STALE }

/** Opaque adapter-owned locator pointing back to the block origin inside the source artifact. */
data class SourceLocation(val key: String)

data class SectionInfo(
    val key: String,
    val order: Int,
    val label: String? = null,
) {
    init {
        require(key.isNotBlank()) { "Section key must not be blank" }
    }
}

class DocumentMetadata(
    val title: String? = null,
    val author: String? = null,
    val declaredLanguage: String? = null,
    sections: List<SectionInfo> = emptyList(),
) {
    val sections: List<SectionInfo> = Collections.unmodifiableList(ArrayList(sections))

    init {
        require(this.sections.map { it.order } == this.sections.map { it.order }.sorted()) {
            "Document sections must be in canonical reading order"
        }
        require(this.sections.map { it.order }.distinct().size == this.sections.size) {
            "Document section order values must be unique"
        }
        require(this.sections.map { it.key }.distinct().size == this.sections.size) {
            "Document section keys must be unique"
        }
    }

    override fun equals(other: Any?): Boolean = other is DocumentMetadata &&
        title == other.title && author == other.author && declaredLanguage == other.declaredLanguage &&
        sections == other.sections

    override fun hashCode(): Int = listOf(title, author, declaredLanguage, sections).hashCode()

    override fun toString(): String =
        "DocumentMetadata(title=$title, author=$author, declaredLanguage=$declaredLanguage, sections=$sections)"
}

data class BlockStructure(
    val separation: Separation,
    val parentKey: String? = null,
    val ordinalWithinParent: Int? = null,
)

/**
 * One translatable semantic block in a [TranslationDocument].
 *
 * [order] is strictly increasing in canonical reading order and is NOT required to be dense `0..N-1`
 * (Decision 1 / Option 1A: text blocks retain canonical line-slot ordinals while blank lines remain
 * adapter-owned separator slots).
 */
data class ContentBlock(
    val id: BlockId,
    val order: Int,
    val kind: ContentKind,
    val sourceText: String,
    val sourceLocation: SourceLocation,
    val structure: BlockStructure,
    val sourceHash: String = ContentHashes.canonicalBlockHash(sourceLocation.key, sourceText),
    val expectedPlaceholders: List<String> = emptyList(),
) {
    init {
        require(sourceText.isNotBlank()) { "ContentBlock sourceText must not be blank" }
        require(sourceHash.isNotBlank()) { "ContentBlock sourceHash must not be blank" }
        require(expectedPlaceholders.all { it.isNotBlank() }) { "Placeholder tokens must not be blank" }
        require(expectedPlaceholders.distinct().size == expectedPlaceholders.size) {
            "Placeholder tokens within a block must be unique"
        }
    }
}

/**
 * Flat ordered, format-neutral source document. The input list is defensively copied.
 *
 * Block [ContentBlock.order] values are strictly increasing (unique and sorted) in canonical reading order,
 * and may be sparse across adapter-owned separators (Decision 1 / Option 1A).
 */
class TranslationDocument(
    val id: DocumentId,
    val sourceRevision: SourceRevision,
    val sourceFormat: String,
    blocks: List<ContentBlock>,
    val metadata: DocumentMetadata? = null,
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
        blocks == other.blocks && metadata == other.metadata

    override fun hashCode(): Int = listOf(id, sourceRevision, sourceFormat, blocks, metadata).hashCode()

    override fun toString(): String =
        "TranslationDocument(id=$id, sourceRevision=$sourceRevision, sourceFormat=$sourceFormat, blocks=$blocks, metadata=$metadata)"
}

data class TranslationRecord(
    val documentId: DocumentId,
    val blockId: BlockId,
    val sourceRevision: SourceRevision,
    val sourceHash: String,
    val pair: LanguagePair,
    val status: BlockStatus,
    /** May contain provisional text for failed/cancelled blocks; [status] remains authoritative. */
    val translatedText: String? = null,
    val failure: TranslationFailure? = null,
    val metrics: ProviderMetrics? = null,
    val warnings: List<TranslationWarning> = emptyList(),
) {
    init {
        require(status != BlockStatus.COMPLETED || translatedText != null) {
            "Completed translation records require translated text"
        }
        require(status != BlockStatus.COMPLETED || failure == null) {
            "Completed translation records must not carry a failure"
        }
        require(status != BlockStatus.FAILED || failure != null) {
            "Failed translation records require a typed failure"
        }
    }
}
