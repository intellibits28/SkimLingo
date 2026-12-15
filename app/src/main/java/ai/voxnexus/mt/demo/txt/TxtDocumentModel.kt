package ai.voxnexus.mt.demo.txt

import ai.voxnexus.mt.demo.book.BookChapterInfo
import ai.voxnexus.mt.demo.document.BlockId

data class TxtParagraphItem(
    val blockId: BlockId,
    val originalText: String,
    val chapterKey: String,
    val isHeading: Boolean,
)

data class TxtDocumentModel(
    val paragraphs: List<TxtParagraphItem>,
    val chapters: List<BookChapterInfo>,
    val title: String?,
)
