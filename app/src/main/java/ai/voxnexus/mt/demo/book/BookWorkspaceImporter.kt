package ai.voxnexus.mt.demo.book

import ai.voxnexus.mt.demo.document.ContentHashes
import ai.voxnexus.mt.demo.document.SourceRevision
import ai.voxnexus.mt.demo.epub.EpubIntakeResult
import ai.voxnexus.mt.demo.epub.EpubSafetyConfig
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.UUID

/**
 * Pure-JVM multi-format bounded intake importer supporting `.epub`, `.md`, and `.txt`.
 *
 * Delegates `.epub` (and ZIP-magic unknown extensions) directly to [EpubWorkspaceImporter] unchanged.
 * Decodes `.md`/`.txt` with [TextEncodingDetector] (rejecting empty or uncertain/binary payloads
 * rather than emitting mojibake) and resolves `.txt`/`.md` ambiguity via [BookFormatDetector].
 */
class BookWorkspaceImporter(
    private val workspaceRoot: File,
    private val freeSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
    private val epubConfig: EpubSafetyConfig = EpubSafetyConfig(),
    private val maxTextFileBytes: Long = DEFAULT_MAX_TEXT_BYTES,
    private val epubImporter: EpubWorkspaceImporter = EpubWorkspaceImporter(
        workspaceRoot = workspaceRoot,
        freeSpaceProvider = freeSpaceProvider,
        config = epubConfig,
    ),
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    fun importStream(
        openStream: () -> InputStream,
        displayName: String,
        knownSizeBytes: Long? = null,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): BookIntakeResult {
        if (isCancelled()) {
            return BookIntakeResult.Rejected(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Import cancelled"),
            )
        }

        val ext = BookFormatDetector.extensionOf(displayName)
        if (ext == "epub") {
            return mapEpubIntake(
                epubImporter.importStream(
                    openStream = openStream,
                    displayName = displayName,
                    knownSizeBytes = knownSizeBytes,
                    onProgress = onProgress,
                    isCancelled = isCancelled,
                ),
            )
        }

        if (ext.isNotEmpty() &&
            !BookFormatDetector.isMarkdownExtension(displayName) &&
            !BookFormatDetector.isTextExtension(displayName)
        ) {
            return BookIntakeResult.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.UNSUPPORTED_FORMAT,
                    "Unsupported file format: .$ext",
                ),
            )
        }

        val positiveKnownSize = knownSizeBytes?.takeIf { it > 0L }
        if (ext.isNotEmpty() && positiveKnownSize != null && positiveKnownSize > maxTextFileBytes) {
            return BookIntakeResult.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                    "Text file exceeds maximum size ($maxTextFileBytes bytes)",
                ),
            )
        }

        return try {
            openStream().use { rawStream ->
                val header = ByteArray(4)
                val headerLen = readUpTo(rawStream, header)
                if (headerLen == 0) {
                    return BookIntakeResult.Rejected(
                        EpubValidationIssue(EpubValidationErrorCode.EMPTY_FILE, "Selected file is empty"),
                    )
                }

                if (ext.isEmpty() && BookFormatDetector.isZipMagic(header.copyOf(headerLen))) {
                    val combinedStream = SequenceInputStream(
                        ByteArrayInputStream(header, 0, headerLen),
                        rawStream,
                    )
                    return mapEpubIntake(
                        epubImporter.importStream(
                            openStream = { combinedStream },
                            displayName = displayName.ifBlank { "book.epub" },
                            knownSizeBytes = knownSizeBytes,
                            onProgress = onProgress,
                            isCancelled = isCancelled,
                        ),
                    )
                }

                if (positiveKnownSize != null && positiveKnownSize > maxTextFileBytes) {
                    return BookIntakeResult.Rejected(
                        EpubValidationIssue(
                            EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                            "Text file exceeds maximum size ($maxTextFileBytes bytes)",
                        ),
                    )
                }

                workspaceRoot.mkdirs()
                val requiredFreeBytes = (positiveKnownSize ?: 0L) + epubConfig.freeSpaceMarginBytes
                val availableBytes = runCatching { freeSpaceProvider(workspaceRoot) }.getOrDefault(0L)
                if (availableBytes < requiredFreeBytes) {
                    return BookIntakeResult.Rejected(
                        EpubValidationIssue(
                            EpubValidationErrorCode.INSUFFICIENT_STORAGE,
                            "Insufficient private storage space",
                        ),
                    )
                }

                val outBytes = ByteArrayOutputStream()
                outBytes.write(header, 0, headerLen)
                var totalRead = headerLen.toLong()
                val buf = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    if (isCancelled()) {
                        return BookIntakeResult.Rejected(
                            EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "Import cancelled"),
                        )
                    }
                    val n = rawStream.read(buf)
                    if (n < 0) break
                    totalRead += n
                    if (totalRead > maxTextFileBytes) {
                        return BookIntakeResult.Rejected(
                            EpubValidationIssue(
                                EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                                "Text file exceeds maximum size ($maxTextFileBytes bytes)",
                            ),
                        )
                    }
                    outBytes.write(buf, 0, n)
                    if (positiveKnownSize != null) {
                        onProgress((totalRead.toFloat() / positiveKnownSize.toFloat()).coerceIn(0f, 1f))
                    }
                }

                val rawBytes = outBytes.toByteArray()
                val decoded = when (val enc = TextEncodingDetector.detectAndDecode(rawBytes)) {
                    is EncodingDetectionResult.Empty -> {
                        return BookIntakeResult.Rejected(
                            EpubValidationIssue(EpubValidationErrorCode.EMPTY_FILE, "Selected file is empty"),
                        )
                    }
                    is EncodingDetectionResult.Uncertain -> {
                        return BookIntakeResult.Rejected(
                            EpubValidationIssue(EpubValidationErrorCode.UNREADABLE_ENCODING, enc.reason),
                        )
                    }
                    is EncodingDetectionResult.Decoded -> enc
                }

                val resolvedFormat = BookFormatDetector.resolveTextFormat(displayName, decoded.text)
                val workspaceId = idGenerator()
                val workspaceDir = File(workspaceRoot, workspaceId)
                if (!workspaceDir.mkdirs() && !workspaceDir.isDirectory) {
                    return BookIntakeResult.Rejected(
                        EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to create workspace directory"),
                    )
                }
                val tmpFile = File(workspaceDir, "source.${resolvedFormat.extension}.tmp")
                val finalFile = File(workspaceDir, "source.${resolvedFormat.extension}")
                var staged = false
                try {
                    tmpFile.outputStream().use { fileOut ->
                        fileOut.write(rawBytes)
                        fileOut.fd.sync()
                    }
                    if (!tmpFile.renameTo(finalFile)) {
                        return BookIntakeResult.Rejected(
                            EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Failed finalizing workspace file"),
                        )
                    }
                    staged = true
                } finally {
                    if (!staged) {
                        tmpFile.delete()
                        workspaceDir.deleteRecursively()
                    }
                }

                val sha256 = ContentHashes.sha256Hex(rawBytes)
                val effectiveDisplayName = displayName.ifBlank { "document.${resolvedFormat.extension}" }
                onProgress(1f)
                BookIntakeResult.Valid(
                    workspace = BookWorkspace(
                        workspaceId = workspaceId,
                        workspaceDir = workspaceDir,
                        sourceCopyFile = finalFile,
                        displayName = effectiveDisplayName,
                        sourceRevision = SourceRevision("${resolvedFormat.id}-v1:${rawBytes.size}:$sha256"),
                        sourceSha256 = sha256,
                        format = resolvedFormat,
                        detectedEncoding = decoded.charsetName,
                        encodingFallbackUsed = decoded.isFallback,
                        epubWorkspace = null,
                    ),
                    decodedText = decoded.text,
                )
            }
        } catch (e: IOException) {
            BookIntakeResult.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "Failed importing file: ${e.message?.take(120) ?: "I/O error"}",
                ),
            )
        }
    }

    fun deleteWorkspace(workspace: BookWorkspace): Boolean =
        workspace.workspaceDir.deleteRecursively()

    private fun mapEpubIntake(result: EpubIntakeResult): BookIntakeResult = when (result) {
        is EpubIntakeResult.Valid -> BookIntakeResult.Valid(
            workspace = BookWorkspace.fromEpub(result.workspace),
            decodedText = null,
        )
        is EpubIntakeResult.Rejected -> BookIntakeResult.Rejected(result.issue)
    }

    private fun readUpTo(input: InputStream, target: ByteArray): Int {
        var offset = 0
        while (offset < target.size) {
            val n = input.read(target, offset, target.size - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    companion object {
        const val DEFAULT_MAX_TEXT_BYTES: Long = 10L * 1024L * 1024L
        private const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
