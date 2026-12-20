package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import android.content.Context
import android.net.Uri
import android.os.storage.StorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thin Android SAF bridge over [EpubOutputAdapter].
 * Exports reconstructed EPUBs into a private temporary file under `noBackupFilesDir/epub-exports`,
 * streams it to a user-selected destination [Uri], and cleans up temporary files on completion or failure.
 */
class AndroidEpubExporter(
    private val context: Context,
    config: EpubSafetyConfig = EpubSafetyConfig(),
) {
    private val stagingRoot = File(context.noBackupFilesDir, EXPORT_STAGE_DIR)
    private val outputAdapter = EpubOutputAdapter(
        config = config,
        freeSpaceProvider = { dir ->
            val storage = context.getSystemService(StorageManager::class.java)
            runCatching { storage.getAllocatableBytes(storage.getUuidForPath(dir)) }
                .getOrElse { dir.usableSpace }
        },
    )

    suspend fun exportToUri(
        workspace: ValidatedEpubWorkspace,
        document: TranslationDocument,
        reconstruction: EpubExtractionMetadata,
        records: Collection<TranslationRecord>,
        destinationUri: Uri,
        options: EpubExportOptions = EpubExportOptions(),
        cancelled: AtomicBoolean = AtomicBoolean(false),
    ): EpubExportResult = withContext(Dispatchers.IO) {
        stagingRoot.mkdirs()
        val stagedFile = File(stagingRoot, "export-${UUID.randomUUID()}.epub")
        try {
            val effectiveOptions = resolveEffectiveOptions(options)
            val exportOutcome = outputAdapter.export(
                workspace = workspace,
                document = document,
                reconstruction = reconstruction,
                records = records,
                outputFile = stagedFile,
                options = effectiveOptions,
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
                                "Unable to open destination output stream for EPUB export",
                            ),
                            exportOutcome.warnings,
                        )
                    outStream.use { dest ->
                        stagedFile.inputStream().use { src ->
                            val buf = ByteArray(STREAM_BUFFER_BYTES)
                            while (true) {
                                if (cancelled.get()) {
                                    return@withContext EpubExportResult.Failure(
                                        EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB export cancelled"),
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
                    "Failed writing exported EPUB to destination: ${e.message?.take(120) ?: "I/O error"}",
                ),
            )
        } finally {
            stagedFile.delete()
        }
    }

    private fun resolveEffectiveOptions(options: EpubExportOptions): EpubExportOptions {
        if (!options.embedBurmeseFont || !isBurmeseLanguageTag(options.targetLanguageTag)) {
            return if (options.embeddedFont == null) options else options.copy(embeddedFont = null)
        }
        val font = options.embeddedFont ?: loadBundledBurmeseFontOrNull()
        return if (font == options.embeddedFont) options else options.copy(embeddedFont = font)
    }

    private fun loadBundledBurmeseFontOrNull(): EmbeddedEpubFont? = runCatching {
        context.assets.open(EmbeddedEpubFont.BURMESE_ASSET_PATH).use { stream ->
            val bytes = stream.readBytes()
            if (bytes.isEmpty()) null else EmbeddedEpubFont(bytes = bytes)
        }
    }.getOrNull()

    companion object {
        private const val EXPORT_STAGE_DIR = "epub-exports"
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}
