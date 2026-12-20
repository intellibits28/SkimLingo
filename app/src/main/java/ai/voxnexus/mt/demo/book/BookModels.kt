package ai.voxnexus.mt.demo.book

import ai.voxnexus.mt.demo.document.BookImportReport
import ai.voxnexus.mt.demo.document.ContentBlock
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.epub.EpubExtractionMetadata
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.epub.ValidatedEpubWorkspace
import ai.voxnexus.mt.demo.markdown.MarkdownDocumentModel
import ai.voxnexus.mt.demo.txt.TxtDocumentModel
import java.io.File

data class BookChapterInfo(
    val index: Int,
    val key: String,
    val label: String?,
)

data class BookWorkspace(
    val workspaceId: String,
    val workspaceDir: File,
    val sourceCopyFile: File,
    val displayName: String,
    val sourceRevision: SourceRevision,
    val sourceSha256: String,
    val format: BookFormat,
    val detectedEncoding: String? = null,
    val encodingFallbackUsed: Boolean = false,
    val epubWorkspace: ValidatedEpubWorkspace? = null,
) {
    companion object {
        fun fromEpub(workspace: ValidatedEpubWorkspace): BookWorkspace = BookWorkspace(
            workspaceId = workspace.workspaceId,
            workspaceDir = workspace.workspaceDir,
            sourceCopyFile = workspace.sourceCopyFile,
            displayName = workspace.displayName,
            sourceRevision = workspace.sourceRevision,
            sourceSha256 = workspace.sourceSha256,
            format = BookFormat.EPUB,
            detectedEncoding = null,
            encodingFallbackUsed = false,
            epubWorkspace = workspace,
        )
    }
}

sealed interface BookReconstructionPayload {
    data class Epub(
        val workspace: ValidatedEpubWorkspace,
        val metadata: EpubExtractionMetadata,
    ) : BookReconstructionPayload

    data class Markdown(
        val model: MarkdownDocumentModel,
    ) : BookReconstructionPayload

    data class Text(
        val model: TxtDocumentModel,
    ) : BookReconstructionPayload
}

data class LoadedBook(
    val workspace: BookWorkspace,
    val document: TranslationDocument,
    val chapters: List<BookChapterInfo>,
    val payload: BookReconstructionPayload,
) {
    val importReport: BookImportReport by lazy(LazyThreadSafetyMode.NONE) {
        val rawNotes = when (payload) {
            is BookReconstructionPayload.Epub -> payload.metadata.importNotes
            is BookReconstructionPayload.Markdown -> payload.model.importNotes
            is BookReconstructionPayload.Text -> payload.model.importNotes
        }
        val titlesByKey = LinkedHashMap<String, String>(chapters.size)
        for (ch in chapters) {
            titlesByKey[ch.key] = ch.label?.takeIf { it.isNotBlank() } ?: "Chapter ${ch.index + 1}"
        }
        BookImportReport.fromNotes(rawNotes, titlesByKey)
    }

    fun chapterPathFor(block: ContentBlock): String = when (payload) {
        is BookReconstructionPayload.Epub ->
            payload.metadata.blocksById[block.id]?.chapterPath ?: block.structure.parentKey.orEmpty()
        is BookReconstructionPayload.Markdown,
        is BookReconstructionPayload.Text,
        -> block.structure.parentKey.orEmpty()
    }

    fun asEpubOrNull(): LoadedEpubBook? = when (payload) {
        is BookReconstructionPayload.Epub -> LoadedEpubBook(
            workspace = payload.workspace,
            document = document,
            reconstruction = payload.metadata,
        )
        else -> null
    }

    companion object {
        fun fromEpub(book: LoadedEpubBook): LoadedBook = LoadedBook(
            workspace = BookWorkspace.fromEpub(book.workspace),
            document = book.document,
            chapters = book.reconstruction.spineChapters.map { ch ->
                BookChapterInfo(
                    index = ch.index,
                    key = ch.resolvedPath,
                    label = ch.label,
                )
            },
            payload = BookReconstructionPayload.Epub(
                workspace = book.workspace,
                metadata = book.reconstruction,
            ),
        )
    }
}

sealed interface BookIntakeResult {
    data class Valid(
        val workspace: BookWorkspace,
        val decodedText: String? = null,
    ) : BookIntakeResult

    data class Rejected(
        val issue: EpubValidationIssue,
    ) : BookIntakeResult
}

sealed interface BookExtractionResult {
    data class Success(val book: LoadedBook) : BookExtractionResult
    data class Failure(val issue: EpubValidationIssue) : BookExtractionResult
}
