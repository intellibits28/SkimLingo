package ai.voxnexus.mt.demo.markdown

import ai.voxnexus.mt.demo.book.BookChapterInfo
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.PreservedBlockNote

data class MarkdownTableCell(
    val rawText: String,
    val blockId: BlockId?,
    val protectedText: MarkdownProtectedText?,
)

data class MarkdownTableRow(
    val rawLine: String,
    val cells: List<MarkdownTableCell>,
    val hasLeadingPipe: Boolean,
    val hasTrailingPipe: Boolean,
)

sealed interface MarkdownElement {
    data class BlankLines(val count: Int) : MarkdownElement

    data class FrontMatter(val rawLines: List<String>) : MarkdownElement

    data class FencedCodeBlock(val rawLines: List<String>) : MarkdownElement

    data class IndentedCodeBlock(val rawLines: List<String>) : MarkdownElement

    data class DisplayMathBlock(val rawLines: List<String>) : MarkdownElement

    data class HorizontalRule(val rawLine: String) : MarkdownElement

    data class ImageBlock(val rawLine: String) : MarkdownElement

    data class HtmlBlock(val rawLines: List<String>) : MarkdownElement

    data class RawLine(val rawLine: String) : MarkdownElement

    data class Heading(
        val level: Int,
        val prefix: String,
        val rawContent: String,
        val closingHashes: String,
        val isSetext: Boolean,
        val setextUnderline: String?,
        val rawLines: List<String>,
        val blockId: BlockId?,
        val protectedText: MarkdownProtectedText?,
        val chapterKey: String,
    ) : MarkdownElement

    data class Paragraph(
        val rawLines: List<String>,
        val blockId: BlockId?,
        val protectedText: MarkdownProtectedText?,
        val chapterKey: String,
    ) : MarkdownElement

    data class ListItem(
        val indent: String,
        val marker: String,
        val taskPrefix: String,
        val rawLines: List<String>,
        val blockId: BlockId?,
        val protectedText: MarkdownProtectedText?,
        val chapterKey: String,
    ) : MarkdownElement

    data class Blockquote(
        val prefix: String,
        val rawLines: List<String>,
        val blockId: BlockId?,
        val protectedText: MarkdownProtectedText?,
        val chapterKey: String,
    ) : MarkdownElement

    data class Table(
        val headerRow: MarkdownTableRow,
        val separatorLine: String,
        val bodyRows: List<MarkdownTableRow>,
        val chapterKey: String,
    ) : MarkdownElement
}

data class MarkdownDocumentModel(
    val trailingNewline: Boolean,
    val elements: List<MarkdownElement>,
    val chapters: List<BookChapterInfo>,
    val title: String?,
    val importNotes: List<PreservedBlockNote> = emptyList(),
)
