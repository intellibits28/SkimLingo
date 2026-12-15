package ai.voxnexus.mt.demo.txt

import ai.voxnexus.mt.demo.book.BookChapterInfo
import ai.voxnexus.mt.demo.book.BookExtractionResult
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.book.BookReconstructionPayload
import ai.voxnexus.mt.demo.book.BookWorkspace
import ai.voxnexus.mt.demo.book.LoadedBook
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStructure
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.document.ContentKind
import ai.voxnexus.mt.demo.document.DocumentId
import ai.voxnexus.mt.demo.document.DocumentMetadata
import ai.voxnexus.mt.demo.document.SectionInfo
import ai.voxnexus.mt.demo.document.Separation
import ai.voxnexus.mt.demo.document.SourceLocation
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue

/**
 * Pure-JVM plain text intake adapter with conservative hard-wrap repair and chapter detection.
 */
class TxtInputAdapter {
    fun extract(
        workspace: BookWorkspace,
        decodedText: String,
        isCancelled: () -> Boolean = { false },
    ): BookExtractionResult {
        if (isCancelled()) {
            return BookExtractionResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Text extraction cancelled"),
            )
        }
        val repaired = TxtHardWrapRepair.repair(decodedText)
        if (repaired.isEmpty()) {
            return BookExtractionResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_FILE, "Text file is empty"),
            )
        }

        val defaultTitle = stemFromDisplayName(workspace.displayName)
        val chapters = mutableListOf<BookChapterInfo>()
        val items = mutableListOf<TxtParagraphItem>()
        val blocks = mutableListOf<ContentBlock>()
        val chapterOrdinals = HashMap<String, Int>()

        var currentChapterIdx = 0
        var currentChapterKey = chapterKey(0)
        var openedInitialChapter = false
        var globalOrder = 0

        for (para in repaired) {
            if (isCancelled()) {
                return BookExtractionResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Text extraction cancelled"),
                )
            }
            val isHeading = TxtChapterDetector.isChapterHeadingLine(
                line = para.text,
                surroundedByBlankLines = para.surroundedByBlankLines,
            )
            if (isHeading) {
                if (openedInitialChapter || blocks.isNotEmpty()) {
                    currentChapterIdx++
                    currentChapterKey = chapterKey(currentChapterIdx)
                }
                openedInitialChapter = true
                chapters += BookChapterInfo(
                    index = currentChapterIdx,
                    key = currentChapterKey,
                    label = para.text,
                )
            } else if (!openedInitialChapter) {
                openedInitialChapter = true
                chapters += BookChapterInfo(
                    index = currentChapterIdx,
                    key = currentChapterKey,
                    label = defaultTitle,
                )
            }

            val ordinal = chapterOrdinals[currentChapterKey] ?: 0
            chapterOrdinals[currentChapterKey] = ordinal + 1
            val blockId = BlockId("txt-v1:$currentChapterKey:$ordinal")
            val location = SourceLocation("$currentChapterKey#p[$ordinal]")
            val sourceHash = ContentHashes.canonicalBlockHash(location.key, para.text)

            blocks += ContentBlock(
                id = blockId,
                order = globalOrder++,
                kind = if (isHeading) ContentKind.HEADING else ContentKind.PARAGRAPH,
                sourceText = para.text,
                sourceLocation = location,
                structure = BlockStructure(
                    separation = if (isHeading) Separation.HEADING else Separation.PARAGRAPH,
                    parentKey = currentChapterKey,
                    ordinalWithinParent = ordinal,
                ),
                sourceHash = sourceHash,
            )
            items += TxtParagraphItem(
                blockId = blockId,
                originalText = para.text,
                chapterKey = currentChapterKey,
                isHeading = isHeading,
            )
        }

        if (blocks.isEmpty()) {
            return BookExtractionResult.Failure(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_FILE, "Text file has no translatable content"),
            )
        }

        val resolvedChapters = chapters.mapIndexed { idx, ch -> ch.copy(index = idx) }
        val sections = resolvedChapters.map { ch ->
            SectionInfo(key = ch.key, order = ch.index, label = ch.label)
        }
        val metadata = DocumentMetadata(
            title = defaultTitle,
            sections = sections,
        )
        val document = TranslationDocument(
            id = DocumentId("txt:${workspace.workspaceId}"),
            sourceRevision = workspace.sourceRevision,
            sourceFormat = BookFormat.TEXT.id,
            blocks = blocks,
            metadata = metadata,
        )
        val model = TxtDocumentModel(
            paragraphs = items,
            chapters = resolvedChapters,
            title = defaultTitle,
        )
        return BookExtractionResult.Success(
            LoadedBook(
                workspace = workspace,
                document = document,
                chapters = resolvedChapters,
                payload = BookReconstructionPayload.Text(model),
            ),
        )
    }

    private fun chapterKey(index: Int): String = "txt:ch:$index"

    private fun stemFromDisplayName(displayName: String): String {
        val clean = displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val dot = clean.lastIndexOf('.')
        val stem = if (dot > 0) clean.substring(0, dot) else clean
        return stem.ifBlank { "Document" }
    }
}
