package ai.voxnexus.mt.demo.txt

import ai.voxnexus.mt.demo.book.BookChapterInfo
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.PreservedBlockNote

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
    val importNotes: List<PreservedBlockNote> = emptyList(),
)
