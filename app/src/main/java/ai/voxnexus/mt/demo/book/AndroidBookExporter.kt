package ai.voxnexus.mt.demo.book

import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.AndroidEpubExporter
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubSafetyConfig
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android SAF bridge dispatching exports across EPUB, Markdown, and Plain Text.
 */
class AndroidBookExporter(
    private val context: Context,
    config: EpubSafetyConfig = EpubSafetyConfig(),
) {
    private val stagingRoot = File(context.noBackupFilesDir, EXPORT_STAGE_DIR)
    private val epubExporter = AndroidEpubExporter(context, config)
    private val pipeline = BookTranslationPipeline()

    suspend fun exportToUri(
        book: LoadedBook,
        records: Collection<TranslationRecord>,
        destinationUri: Uri,
        options: EpubExportOptions = EpubExportOptions(),
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): EpubExportResult = when (val payload = book.payload) {
        is BookReconstructionPayload.Epub -> epubExporter.exportToUri(
            workspace = payload.workspace,
            document = book.document,
            reconstruction = payload.metadata,
            records = records,
            destinationUri = destinationUri,
            options = options,
            cancelled = cancelled,
        )
        is BookReconstructionPayload.Markdown,
        is BookReconstructionPayload.Text,
        -> exportTextFileToUri(book, records, destinationUri, options, cancelled)
    }

    private suspend fun exportTextFileToUri(
        book: LoadedBook,
        records: Collection<TranslationRecord>,
        destinationUri: Uri,
        options: EpubExportOptions,
        cancelled: AtomicBoolean,
    ): EpubExportResult = withContext(Dispatchers.IO) {
        stagingRoot.mkdirs()
        val stagedFile = File(stagingRoot, "export-${UUID.randomUUID()}.${book.workspace.format.extension}")
        try {
            val exportOutcome = pipeline.exportBook(
                book = book,
                records = records,
                outputFile = stagedFile,
                options = options,
                isCancelled = { cancelled.get() },
            )
            when (exportOutcome) {
                is EpubExportResult.Failure -> exportOutcome
                is EpubExportResult.Success -> {
                    val outStream = (
                        context.contentResolver.openOutputStream(destinationUri, "wt")
                            ?: context.contentResolver.openOutputStream(destinationUri, "w")
                        ) ?: return@withContext EpubExportResult.Failure(
                            EpubValidationIssue(
                                EpubValidationErrorCode.IO_ERROR,
                                "Unable to open destination output stream for export",
                            ),
                            exportOutcome.warnings,
                        )
                    outStream.use { dest ->
                        stagedFile.inputStream().use { src ->
                            val buf = ByteArray(STREAM_BUFFER_BYTES)
                            while (true) {
                                if (cancelled.get()) {
                                    return@withContext EpubExportResult.Failure(
                                        EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Export cancelled"),
                                        exportOutcome.warnings,
                                    )
                                }
                                val read = src.read(buf)
                                if (read < 0) break
                                dest.write(buf, 0, read)
                            }
                        }
                        dest.flush()
                    }
                    exportOutcome
                }
            }
        } catch (e: IOException) {
            EpubExportResult.Failure(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "Failed writing exported file: ${e.message?.take(120) ?: "I/O error"}",
                ),
            )
        } finally {
            stagedFile.delete()
        }
    }

    companion object {
        private const val EXPORT_STAGE_DIR = "epub-exports"
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}
