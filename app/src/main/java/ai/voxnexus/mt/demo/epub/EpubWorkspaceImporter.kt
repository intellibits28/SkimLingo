package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.SourceRevision
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Pure-JVM bounded EPUB intake and private workspace staging service.
 *
 * Streams untrusted input into an isolated private directory via `.tmp` + `fsync` + atomic rename,
 * verifies ZIP magic, compressed byte cap, free-space margin, and full [EpubArchiveValidator] rules,
 * and cleans up any workspace immediately on cancellation or rejection. Never modifies the source.
 */
class EpubWorkspaceImporter(
    private val workspaceRoot: File,
    private val freeSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
    private val config: EpubSafetyConfig = EpubSafetyConfig(),
    private val validator: EpubArchiveValidator = EpubArchiveValidator(config),
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
) {
    fun importStream(
        openStream: () -> InputStream,
        displayName: String,
        knownSizeBytes: Long? = null,
        onProgress: (Float) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): EpubIntakeResult {
        if (isCancelled()) {
            return EpubIntakeResult.Rejected(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB import cancelled"),
            )
        }
        val positiveKnownSize = knownSizeBytes?.takeIf { it > 0L }
        if (positiveKnownSize != null && positiveKnownSize > config.maxCompressedArchiveBytes) {
            return EpubIntakeResult.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                    "EPUB archive exceeds maximum compressed size (${config.maxCompressedArchiveBytes} bytes)",
                ),
            )
        }

        workspaceRoot.mkdirs()
        val requiredFreeBytes = (positiveKnownSize ?: 0L) + config.freeSpaceMarginBytes
        val availableBytes = runCatching { freeSpaceProvider(workspaceRoot) }.getOrDefault(0L)
        if (availableBytes < requiredFreeBytes) {
            return EpubIntakeResult.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.INSUFFICIENT_STORAGE,
                    "Insufficient private storage space (need $requiredFreeBytes bytes, available $availableBytes bytes)",
                ),
            )
        }

        val workspaceId = idGenerator()
        val workspaceDir = File(workspaceRoot, workspaceId)
        val tmpFile = File(workspaceDir, SOURCE_TMP_FILE)
        val finalFile = File(workspaceDir, SOURCE_FILE)
        var succeeded = false

        return try {
            if (!workspaceDir.mkdirs() && !workspaceDir.isDirectory) {
                return EpubIntakeResult.Rejected(
                    EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to create private EPUB workspace"),
                )
            }

            val copyResult = copyBoundedStream(
                openStream = openStream,
                tmpFile = tmpFile,
                finalFile = finalFile,
                knownSizeBytes = positiveKnownSize,
                onProgress = onProgress,
                isCancelled = isCancelled,
            )

            when (val validation = validator.validate(finalFile, isCancelled)) {
                is EpubArchiveValidator.ValidationOutcome.Rejected -> {
                    EpubIntakeResult.Rejected(validation.issue, validation.warnings)
                }
                is EpubArchiveValidator.ValidationOutcome.Valid -> {
                    succeeded = true
                    EpubIntakeResult.Valid(
                        ValidatedEpubWorkspace(
                            workspaceId = workspaceId,
                            workspaceDir = workspaceDir,
                            sourceCopyFile = finalFile,
                            displayName = displayName.ifBlank { DEFAULT_DISPLAY_NAME },
                            sourceRevision = SourceRevision("epub-v1:${copyResult.bytesWritten}:${copyResult.sha256}"),
                            sourceSha256 = copyResult.sha256,
                            summary = validation.summary,
                            warnings = validation.warnings,
                        ),
                    )
                }
            }
        } catch (e: EpubValidationException) {
            EpubIntakeResult.Rejected(e.issue)
        } catch (e: IOException) {
            EpubIntakeResult.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "Failed importing EPUB: ${e.message?.take(120) ?: "I/O error"}",
                ),
            )
        } finally {
            if (!succeeded) {
                tmpFile.delete()
                workspaceDir.deleteRecursively()
            }
        }
    }

    fun deleteWorkspace(workspace: ValidatedEpubWorkspace): Boolean =
        workspace.workspaceDir.deleteRecursively()

    private fun copyBoundedStream(
        openStream: () -> InputStream,
        tmpFile: File,
        finalFile: File,
        knownSizeBytes: Long?,
        onProgress: (Float) -> Unit,
        isCancelled: () -> Boolean,
    ): CopyResult {
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L

        openStream().use { input ->
            val magic = ByteArray(4)
            val magicRead = readFully(input, magic)
            if (magicRead != 4 ||
                magic[0] != 0x50.toByte() || magic[1] != 0x4B.toByte() ||
                magic[2] != 0x03.toByte() || magic[3] != 0x04.toByte()
            ) {
                throw EpubValidationException(
                    EpubValidationIssue(EpubValidationErrorCode.NOT_A_ZIP, "Selected file is not a valid ZIP/EPUB archive"),
                )
            }

            tmpFile.outputStream().use { output ->
                digest.update(magic)
                output.write(magic)
                written += 4L
                if (written > config.maxCompressedArchiveBytes) {
                    throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                            "EPUB archive exceeds maximum compressed size (${config.maxCompressedArchiveBytes} bytes)",
                        ),
                    )
                }

                val buf = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    if (isCancelled()) {
                        throw EpubValidationException(
                            EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB import cancelled"),
                        )
                    }
                    val n = input.read(buf)
                    if (n < 0) break
                    written += n
                    if (written > config.maxCompressedArchiveBytes) {
                        throw EpubValidationException(
                            EpubValidationIssue(
                                EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                                "EPUB archive exceeds maximum compressed size (${config.maxCompressedArchiveBytes} bytes)",
                            ),
                        )
                    }
                    digest.update(buf, 0, n)
                    output.write(buf, 0, n)
                    if (knownSizeBytes != null) {
                        onProgress((written.toFloat() / knownSizeBytes.toFloat()).coerceIn(0f, 1f))
                    }
                }
                output.fd.sync()
            }
        }

        if (knownSizeBytes != null && written != knownSizeBytes) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.CORRUPT_ARCHIVE,
                    "Copied EPUB size ($written bytes) did not match reported source size ($knownSizeBytes bytes)",
                ),
            )
        }
        if (!tmpFile.renameTo(finalFile)) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Failed finalizing private EPUB workspace copy"),
            )
        }
        return CopyResult(
            bytesWritten = written,
            sha256 = digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) },
        )
    }

    private fun readFully(input: InputStream, target: ByteArray): Int {
        var offset = 0
        while (offset < target.size) {
            val n = input.read(target, offset, target.size - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }

    private data class CopyResult(val bytesWritten: Long, val sha256: String)

    companion object {
        private const val SOURCE_TMP_FILE = "source.epub.tmp"
        private const val SOURCE_FILE = "source.epub"
        private const val DEFAULT_DISPLAY_NAME = "book.epub"
        private const val COPY_BUFFER_BYTES = 64 * 1024
    }
}
