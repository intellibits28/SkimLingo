package ai.voxnexus.mt.demo.epub

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal data class PackagingSummary(
    val entriesWritten: Int,
    val outputCompressedBytes: Long,
    val outputUncompressedBytes: Long,
)

/**
 * Pure-JVM spec-compliant EPUB ZIP packager enforcing [EpubSafetyConfig] and atomic staging.
 *
 * - Always writes `mimetype` as entry #1 using [ZipEntry.STORED] (uncompressed `"application/epub+zip"`).
 * - Copies all untouched resources (images, fonts, CSS, `<script>`/`<style>`/`<svg>`) verbatim.
 * - Enforces bounded entry sizes, entry counts, total uncompressed cap, compressed archive cap,
 *   free-space margin, path traversal / duplicate-path guards, and full temp-file cleanup on failure.
 */
internal class EpubArchivePackager(
    private val config: EpubSafetyConfig = EpubSafetyConfig(),
    private val freeSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
) {
    fun packageArchive(
        sourceZip: ZipFile,
        sourceArchiveFile: File,
        replacementsByCollisionKey: Map<String, ByteArray>,
        outputFile: File,
        isCancelled: () -> Boolean,
        additionalEntries: Map<String, ByteArray> = emptyMap(),
    ): PackagingSummary {
        checkCancelled(isCancelled)
        if (outputFile.canonicalFile == sourceArchiveFile.canonicalFile) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "Export output file must not overwrite the source EPUB file",
                ),
            )
        }

        val parentDir = outputFile.absoluteFile.parentFile
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Invalid export output directory"),
            )
        if (!parentDir.exists() && !parentDir.mkdirs() && !parentDir.isDirectory) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to create export directory"),
            )
        }

        val additionalBytes = additionalEntries.values.sumOf { it.size.toLong() }
        val requiredFreeBytes = sourceArchiveFile.length().coerceAtLeast(0L) +
            additionalBytes +
            config.freeSpaceMarginBytes
        val availableBytes = runCatching { freeSpaceProvider(parentDir) }.getOrDefault(0L)
        if (availableBytes < requiredFreeBytes) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.INSUFFICIENT_STORAGE,
                    "Insufficient storage for EPUB export (need $requiredFreeBytes bytes, available $availableBytes bytes)",
                ),
            )
        }

        val tmpFile = File(parentDir, "${outputFile.name}.tmp.${UUID.randomUUID()}")
        var succeeded = false

        try {
            var entryCount = 0
            var totalUncompressedBytes = 0L

            FileOutputStream(tmpFile).use { fos ->
                ZipOutputStream(fos).use { zos ->
                    // EPUB OCF requirement: `mimetype` MUST be the very first entry and STORED (uncompressed).
                    val mimetypeKey = EpubPathValidator.normalizedCollisionKey(MIMETYPE_PATH)
                    val mimetypeCrc = CRC32().apply { update(MIMETYPE_BYTES) }.value
                    val mimetypeEntry = ZipEntry(MIMETYPE_PATH).apply {
                        method = ZipEntry.STORED
                        size = MIMETYPE_BYTES.size.toLong()
                        compressedSize = MIMETYPE_BYTES.size.toLong()
                        crc = mimetypeCrc
                        extra = null
                    }
                    zos.putNextEntry(mimetypeEntry)
                    zos.write(MIMETYPE_BYTES)
                    zos.closeEntry()

                    entryCount = 1
                    totalUncompressedBytes = MIMETYPE_BYTES.size.toLong()
                    if (entryCount > config.maxEntryCount) {
                        throw EpubValidationException(
                            EpubValidationIssue(
                                EpubValidationErrorCode.ENTRY_COUNT_EXCEEDED,
                                "EPUB exceeds maximum entry count (${config.maxEntryCount})",
                                MIMETYPE_PATH,
                            ),
                        )
                    }
                    if (totalUncompressedBytes > config.maxTotalUncompressedBytes) {
                        throw EpubValidationException(
                            EpubValidationIssue(
                                EpubValidationErrorCode.UNCOMPRESSED_SIZE_EXCEEDED,
                                "EPUB exceeds total uncompressed size limit (${config.maxTotalUncompressedBytes} bytes)",
                                MIMETYPE_PATH,
                            ),
                        )
                    }

                    val seenCollisionKeys = HashSet<String>().apply { add(mimetypeKey) }
                    val buffer = ByteArray(STREAM_BUFFER_BYTES)
                    val entries = sourceZip.entries()

                    while (entries.hasMoreElements()) {
                        checkCancelled(isCancelled)
                        val sourceEntry = entries.nextElement()
                        if (sourceEntry.isDirectory) continue

                        val validatedPath = EpubPathValidator.validateEntryPath(sourceEntry.name)
                        val collisionKey = EpubPathValidator.normalizedCollisionKey(validatedPath)
                        if (collisionKey == mimetypeKey) {
                            // Deduplicate any non-first or compressed mimetype entry from source.
                            continue
                        }
                        if (!seenCollisionKeys.add(collisionKey)) {
                            throw EpubValidationException(
                                EpubValidationIssue(
                                    EpubValidationErrorCode.DUPLICATE_ENTRY_PATH,
                                    "Duplicate normalized entry path in EPUB archive",
                                    validatedPath,
                                ),
                            )
                        }

                        entryCount++
                        if (entryCount > config.maxEntryCount) {
                            throw EpubValidationException(
                                EpubValidationIssue(
                                    EpubValidationErrorCode.ENTRY_COUNT_EXCEEDED,
                                    "EPUB exceeds maximum entry count (${config.maxEntryCount})",
                                    validatedPath,
                                ),
                            )
                        }

                        val replacement = replacementsByCollisionKey[collisionKey]
                        if (replacement != null) {
                            val sizeLong = replacement.size.toLong()
                            if (sizeLong > config.maxSingleTextEntryBytes) {
                                throw EpubValidationException(
                                    EpubValidationIssue(
                                        EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
                                        "Reconstructed entry exceeds limit (${config.maxSingleTextEntryBytes} bytes)",
                                        validatedPath,
                                    ),
                                )
                            }
                            if (totalUncompressedBytes + sizeLong > config.maxTotalUncompressedBytes) {
                                throw EpubValidationException(
                                    EpubValidationIssue(
                                        EpubValidationErrorCode.UNCOMPRESSED_SIZE_EXCEEDED,
                                        "EPUB exceeds total uncompressed size limit (${config.maxTotalUncompressedBytes} bytes)",
                                        validatedPath,
                                    ),
                                )
                            }
                            zos.putNextEntry(ZipEntry(validatedPath).apply { method = ZipEntry.DEFLATED })
                            zos.write(replacement)
                            zos.closeEntry()
                            totalUncompressedBytes += sizeLong
                        } else {
                            val entryLimit = if (EpubPathValidator.isTextLikeEntry(validatedPath)) {
                                config.maxSingleTextEntryBytes
                            } else {
                                config.maxSingleBinaryEntryBytes
                            }
                            zos.putNextEntry(ZipEntry(validatedPath).apply { method = ZipEntry.DEFLATED })
                            val copiedBytes = copyBoundedEntry(
                                sourceZip = sourceZip,
                                sourceEntry = sourceEntry,
                                validatedPath = validatedPath,
                                zos = zos,
                                entryLimit = entryLimit,
                                currentTotal = totalUncompressedBytes,
                                buffer = buffer,
                                isCancelled = isCancelled,
                            )
                            zos.closeEntry()
                            totalUncompressedBytes += copiedBytes
                        }
                    }

                    for ((rawPath, entryBytes) in additionalEntries.entries.sortedBy { it.key }) {
                        checkCancelled(isCancelled)
                        val validatedPath = EpubPathValidator.validateEntryPath(rawPath)
                        val collisionKey = EpubPathValidator.normalizedCollisionKey(validatedPath)
                        if (!seenCollisionKeys.add(collisionKey)) {
                            throw EpubValidationException(
                                EpubValidationIssue(
                                    EpubValidationErrorCode.DUPLICATE_ENTRY_PATH,
                                    "Duplicate normalized entry path in EPUB archive",
                                    validatedPath,
                                ),
                            )
                        }

                        entryCount++
                        if (entryCount > config.maxEntryCount) {
                            throw EpubValidationException(
                                EpubValidationIssue(
                                    EpubValidationErrorCode.ENTRY_COUNT_EXCEEDED,
                                    "EPUB exceeds maximum entry count (${config.maxEntryCount})",
                                    validatedPath,
                                ),
                            )
                        }

                        val entryLimit = if (EpubPathValidator.isTextLikeEntry(validatedPath)) {
                            config.maxSingleTextEntryBytes
                        } else {
                            config.maxSingleBinaryEntryBytes
                        }
                        val sizeLong = entryBytes.size.toLong()
                        if (sizeLong > entryLimit) {
                            throw EpubValidationException(
                                EpubValidationIssue(
                                    EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
                                    "Added EPUB entry exceeds limit ($entryLimit bytes)",
                                    validatedPath,
                                ),
                            )
                        }
                        if (totalUncompressedBytes + sizeLong > config.maxTotalUncompressedBytes) {
                            throw EpubValidationException(
                                EpubValidationIssue(
                                    EpubValidationErrorCode.UNCOMPRESSED_SIZE_EXCEEDED,
                                    "EPUB exceeds total uncompressed size limit (${config.maxTotalUncompressedBytes} bytes)",
                                    validatedPath,
                                ),
                            )
                        }

                        zos.putNextEntry(ZipEntry(validatedPath).apply { method = ZipEntry.DEFLATED })
                        zos.write(entryBytes)
                        zos.closeEntry()
                        totalUncompressedBytes += sizeLong
                    }

                    zos.finish()
                    zos.flush()
                    fos.fd.sync()
                }
            }

            checkCancelled(isCancelled)
            val compressedSize = tmpFile.length()
            if (compressedSize > config.maxCompressedArchiveBytes) {
                throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                        "Exported EPUB exceeds maximum compressed size (${config.maxCompressedArchiveBytes} bytes)",
                    ),
                )
            }

            moveAtomically(tmpFile, outputFile)
            succeeded = true
            return PackagingSummary(
                entriesWritten = entryCount,
                outputCompressedBytes = compressedSize,
                outputUncompressedBytes = totalUncompressedBytes,
            )
        } finally {
            if (!succeeded) {
                tmpFile.delete()
            }
        }
    }

    private fun copyBoundedEntry(
        sourceZip: ZipFile,
        sourceEntry: ZipEntry,
        validatedPath: String,
        zos: ZipOutputStream,
        entryLimit: Long,
        currentTotal: Long,
        buffer: ByteArray,
        isCancelled: () -> Boolean,
    ): Long {
        var entryBytes = 0L
        sourceZip.getInputStream(sourceEntry).use { input ->
            while (true) {
                checkCancelled(isCancelled)
                val read = input.read(buffer)
                if (read < 0) break
                entryBytes += read
                if (entryBytes > entryLimit) {
                    throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
                            "EPUB entry exceeds size limit ($entryLimit bytes)",
                            validatedPath,
                        ),
                    )
                }
                if (currentTotal + entryBytes > config.maxTotalUncompressedBytes) {
                    throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.UNCOMPRESSED_SIZE_EXCEEDED,
                            "EPUB exceeds total uncompressed size limit (${config.maxTotalUncompressedBytes} bytes)",
                            validatedPath,
                        ),
                    )
                }
                zos.write(buffer, 0, read)
            }
        }
        return entryBytes
    }

    private fun moveAtomically(tmpFile: File, targetFile: File) {
        val moved = runCatching {
            Files.move(tmpFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            true
        }.getOrDefault(false)
        if (moved) return

        if (targetFile.exists() && !targetFile.delete()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to replace existing export file"),
            )
        }
        if (!tmpFile.renameTo(targetFile)) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Failed finalizing exported EPUB file"),
            )
        }
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB export cancelled"),
            )
        }
    }

    companion object {
        private const val MIMETYPE_PATH = "mimetype"
        private val MIMETYPE_BYTES = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}
