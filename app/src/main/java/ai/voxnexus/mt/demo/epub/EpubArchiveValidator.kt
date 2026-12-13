package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.EpubArchiveSafetyLimits
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Pure-JVM Stage 1 EPUB archive and package validator enforcing [EpubArchiveSafetyLimits].
 *
 * Streams every ZIP entry to verify actual decompressed sizes (never trusting ZIP headers alone),
 * rejects DRM/encryption markers, path traversal, duplicate normalized paths, XXE/external DTDs,
 * and `pre-paginated` fixed-layout EPUBs without performing Stage 2 XHTML block extraction.
 */
class EpubArchiveValidator(
    private val config: EpubSafetyConfig = EpubSafetyConfig(),
) {
    private val rejectedDrmKeys: Set<String> = EpubArchiveSafetyLimits.REJECTED_DRM_PATHS
        .map { EpubPathValidator.normalizedCollisionKey(it) }
        .toSet()

    fun validate(
        archiveFile: File,
        isCancelled: () -> Boolean = { false },
    ): ValidationOutcome {
        val warnings = mutableListOf<EpubValidationWarning>()
        return try {
            val summary = validateInternal(archiveFile, warnings, isCancelled)
            ValidationOutcome.Valid(summary, warnings.toList())
        } catch (e: EpubValidationException) {
            ValidationOutcome.Rejected(e.issue, warnings.toList())
        } catch (e: ZipException) {
            ValidationOutcome.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.CORRUPT_ARCHIVE,
                    "Corrupt ZIP archive: ${e.message?.take(120) ?: "invalid archive"}",
                ),
                warnings.toList(),
            )
        } catch (e: IOException) {
            ValidationOutcome.Rejected(
                EpubValidationIssue(
                    EpubValidationErrorCode.IO_ERROR,
                    "Failed reading EPUB archive: ${e.message?.take(120) ?: "I/O error"}",
                ),
                warnings.toList(),
            )
        }
    }

    private fun validateInternal(
        archiveFile: File,
        warnings: MutableList<EpubValidationWarning>,
        isCancelled: () -> Boolean,
    ): EpubPackageSummary {
        checkCancelled(isCancelled)
        if (!archiveFile.isFile || archiveFile.length() == 0L) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.NOT_A_ZIP, "Archive file is missing or empty"),
            )
        }
        val compressedBytes = archiveFile.length()
        if (compressedBytes > config.maxCompressedArchiveBytes) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
                    "EPUB archive exceeds maximum compressed size (${config.maxCompressedArchiveBytes} bytes)",
                ),
            )
        }
        if (!hasZipMagic(archiveFile)) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.NOT_A_ZIP, "Selected file is not a valid ZIP/EPUB archive"),
            )
        }

        val zipFile = try {
            ZipFile(archiveFile)
        } catch (e: ZipException) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.CORRUPT_ARCHIVE, "EPUB ZIP structure is corrupt or truncated"),
                e,
            )
        }

        zipFile.use { zip ->
            val validatedEntriesByPath = LinkedHashMap<String, ZipEntry>()
            val seenCollisionKeys = HashSet<String>()
            var entryCount = 0
            var totalUncompressed = 0L
            var firstEntryName: String? = null
            var mimetypeEntry: ZipEntry? = null
            val buffer = ByteArray(STREAM_BUFFER_BYTES)

            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                checkCancelled(isCancelled)
                val entry = entries.nextElement()
                entryCount++
                if (entryCount > config.maxEntryCount) {
                    throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.ENTRY_COUNT_EXCEEDED,
                            "EPUB exceeds maximum entry count (${config.maxEntryCount})",
                            entry.name,
                        ),
                    )
                }

                val validatedPath = EpubPathValidator.validateEntryPath(entry.name)
                if (firstEntryName == null) firstEntryName = validatedPath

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

                if (collisionKey in rejectedDrmKeys) {
                    throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.DRM_OR_ENCRYPTION_DETECTED,
                            "Encrypted or DRM-protected EPUB packages are not supported",
                            validatedPath,
                        ),
                    )
                }

                if (entry.isDirectory) continue
                validatedEntriesByPath[validatedPath] = entry
                if (validatedPath == "mimetype") mimetypeEntry = entry

                val entryLimit = if (EpubPathValidator.isTextLikeEntry(validatedPath)) {
                    config.maxSingleTextEntryBytes
                } else {
                    config.maxSingleBinaryEntryBytes
                }

                val actualBytes = streamVerifyEntry(
                    zip = zip,
                    entry = entry,
                    validatedPath = validatedPath,
                    entryLimit = entryLimit,
                    currentTotalUncompressed = totalUncompressed,
                    buffer = buffer,
                    isCancelled = isCancelled,
                )
                totalUncompressed += actualBytes

                if (actualBytes > config.ratioGuardMinUncompressedBytes) {
                    val compressedSize = entry.compressedSize
                    if (compressedSize <= 0L || actualBytes > compressedSize * config.maxCompressionRatio) {
                        throw EpubValidationException(
                            EpubValidationIssue(
                                EpubValidationErrorCode.SUSPICIOUS_COMPRESSION_RATIO,
                                "EPUB entry exceeds maximum safe compression ratio (${config.maxCompressionRatio}:1)",
                                validatedPath,
                            ),
                        )
                    }
                }
            }

            if (mimetypeEntry == null || firstEntryName != "mimetype" || mimetypeEntry.method != ZipEntry.STORED) {
                warnings += EpubValidationWarning(
                    code = "NONSTANDARD_MIMETYPE_ENTRY",
                    message = "EPUB mimetype entry is missing, not first, or compressed",
                    entryPath = "mimetype",
                )
            }

            val containerEntry = validatedEntriesByPath[CONTAINER_PATH]
                ?: throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.MISSING_CONTAINER,
                        "Missing required $CONTAINER_PATH",
                        CONTAINER_PATH,
                    ),
                )

            val containerBytes = readBoundedEntryBytes(zip, containerEntry, CONTAINER_PATH)
            val containerDoc = SafeXmlParser.parse(containerBytes, CONTAINER_PATH)
            val opfPath = extractOpfPath(containerDoc)

            val opfEntry = validatedEntriesByPath[opfPath]
                ?: throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.MISSING_OPF,
                        "Referenced OPF package document is missing: $opfPath",
                        opfPath,
                    ),
                )

            val opfBytes = readBoundedEntryBytes(zip, opfEntry, opfPath)
            val opfDoc = SafeXmlParser.parse(opfBytes, opfPath)
            return parseAndValidateOpf(
                opfDoc = opfDoc,
                opfPath = opfPath,
                validatedEntriesByPath = validatedEntriesByPath,
                entryCount = entryCount,
                compressedBytes = compressedBytes,
                totalUncompressedBytes = totalUncompressed,
            )
        }
    }

    private fun streamVerifyEntry(
        zip: ZipFile,
        entry: ZipEntry,
        validatedPath: String,
        entryLimit: Long,
        currentTotalUncompressed: Long,
        buffer: ByteArray,
        isCancelled: () -> Boolean,
    ): Long {
        var entryBytes = 0L
        try {
            zip.getInputStream(entry).use { stream ->
                while (true) {
                    checkCancelled(isCancelled)
                    val read = stream.read(buffer)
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
                    if (currentTotalUncompressed + entryBytes > config.maxTotalUncompressedBytes) {
                        throw EpubValidationException(
                            EpubValidationIssue(
                                EpubValidationErrorCode.UNCOMPRESSED_SIZE_EXCEEDED,
                                "EPUB exceeds total uncompressed size limit (${config.maxTotalUncompressedBytes} bytes)",
                                validatedPath,
                            ),
                        )
                    }
                }
            }
        } catch (e: EpubValidationException) {
            throw e
        } catch (e: IOException) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.CORRUPT_ARCHIVE,
                    "Corrupt or unreadable ZIP entry: $validatedPath",
                    validatedPath,
                ),
                e,
            )
        }
        return entryBytes
    }

    private fun readBoundedEntryBytes(zip: ZipFile, entry: ZipEntry, entryPath: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        zip.getInputStream(entry).use { stream ->
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                if (total > config.maxSingleTextEntryBytes) {
                    throw EpubValidationException(
                        EpubValidationIssue(
                            EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
                            "XML metadata entry exceeds limit (${config.maxSingleTextEntryBytes} bytes)",
                            entryPath,
                        ),
                    )
                }
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    private fun extractOpfPath(containerDoc: Document): String {
        val root = containerDoc.documentElement
        if (root == null || localName(root) != "container") {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.MALFORMED_XML,
                    "Expected <container> root element in $CONTAINER_PATH",
                    CONTAINER_PATH,
                ),
            )
        }
        val rootfiles = elementsByLocalName(root, "rootfile")
        val chosen = rootfiles.firstOrNull {
            it.getAttribute("media-type").equals(OPF_MEDIA_TYPE, ignoreCase = true)
        } ?: rootfiles.firstOrNull()
            ?: throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.MISSING_OPF,
                    "No <rootfile> entry declared in $CONTAINER_PATH",
                    CONTAINER_PATH,
                ),
            )

        val fullPath = chosen.getAttribute("full-path").trim()
        if (fullPath.isEmpty()) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.MISSING_OPF,
                    "Missing full-path attribute on <rootfile> in $CONTAINER_PATH",
                    CONTAINER_PATH,
                ),
            )
        }
        return EpubPathValidator.validateEntryPath(fullPath)
    }

    private fun parseAndValidateOpf(
        opfDoc: Document,
        opfPath: String,
        validatedEntriesByPath: Map<String, ZipEntry>,
        entryCount: Int,
        compressedBytes: Long,
        totalUncompressedBytes: Long,
    ): EpubPackageSummary {
        val root = opfDoc.documentElement
        if (root == null || localName(root) != "package") {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.MALFORMED_XML,
                    "Expected <package> root element in OPF",
                    opfPath,
                ),
            )
        }

        val version = root.getAttribute("version").trim().ifEmpty { null }
        val metadataEl = elementsByLocalName(root, "metadata").firstOrNull()
        val title = metadataEl?.let { firstChildText(it, "title") }
        val author = metadataEl?.let { firstChildText(it, "creator") }
        val declaredLanguage = metadataEl?.let { firstChildText(it, "language") }

        if (metadataEl != null && declaresPrePaginatedMetadata(metadataEl)) {
            throw EpubValidationException(
                EpubValidationIssue(
                    EpubValidationErrorCode.FIXED_LAYOUT_UNSUPPORTED,
                    "Fixed-layout (pre-paginated) EPUBs are not supported",
                    opfPath,
                ),
            )
        }

        val manifestEl = elementsByLocalName(root, "manifest").firstOrNull()
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.MALFORMED_XML, "OPF is missing <manifest>", opfPath),
            )
        val manifestPathsById = LinkedHashMap<String, String>()
        for (item in elementsByLocalName(manifestEl, "item")) {
            val id = item.getAttribute("id").trim()
            val href = item.getAttribute("href").trim()
            if (id.isNotEmpty() && href.isNotEmpty()) {
                manifestPathsById[id] = EpubPathValidator.resolveRelativePath(opfPath, href)
            }
        }

        val spineEl = elementsByLocalName(root, "spine").firstOrNull()
            ?: throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_SPINE, "OPF is missing <spine>", opfPath),
            )
        val itemrefs = elementsByLocalName(spineEl, "itemref")
        if (itemrefs.isEmpty()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.EMPTY_SPINE, "OPF spine contains no readable items", opfPath),
            )
        }

        for (itemref in itemrefs) {
            val props = itemref.getAttribute("properties")
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
                .map { it.lowercase(Locale.ROOT) }
            if (SPINE_PRE_PAGINATED_PROPERTY in props) {
                throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.FIXED_LAYOUT_UNSUPPORTED,
                        "Fixed-layout (pre-paginated) spine items are not supported",
                        opfPath,
                    ),
                )
            }
            val idref = itemref.getAttribute("idref").trim()
            val targetPath = manifestPathsById[idref]
                ?: throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.CORRUPT_ARCHIVE,
                        "OPF spine references missing manifest item: $idref",
                        opfPath,
                    ),
                )
            if (!validatedEntriesByPath.containsKey(targetPath)) {
                throw EpubValidationException(
                    EpubValidationIssue(
                        EpubValidationErrorCode.CORRUPT_ARCHIVE,
                        "Spine resource missing from archive: $targetPath",
                        targetPath,
                    ),
                )
            }
        }

        return EpubPackageSummary(
            opfPath = opfPath,
            epubVersion = version,
            title = title,
            author = author,
            declaredLanguage = declaredLanguage,
            spineItemCount = itemrefs.size,
            entryCount = entryCount,
            compressedBytes = compressedBytes,
            totalUncompressedBytes = totalUncompressedBytes,
        )
    }

    private fun declaresPrePaginatedMetadata(metadataEl: Element): Boolean {
        val rejectedLayout = EpubArchiveSafetyLimits.REJECTED_RENDITION_LAYOUT.lowercase(Locale.ROOT)
        for (meta in elementsByLocalName(metadataEl, "meta")) {
            val property = meta.getAttribute("property").trim().lowercase(Locale.ROOT)
            val value = meta.textContent?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (property == "rendition:layout" && value == rejectedLayout) {
                return true
            }
            val name = meta.getAttribute("name").trim().lowercase(Locale.ROOT)
            val content = meta.getAttribute("content").trim().lowercase(Locale.ROOT)
            if (name == "fixed-layout" && content == "true") {
                return true
            }
        }
        return false
    }

    private fun hasZipMagic(file: File): Boolean = FileInputStream(file).use { input ->
        val magic = ByteArray(4)
        var offset = 0
        while (offset < 4) {
            val n = input.read(magic, offset, 4 - offset)
            if (n < 0) return false
            offset += n
        }
        magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte() &&
            magic[2] == 0x03.toByte() && magic[3] == 0x04.toByte()
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB validation cancelled"),
            )
        }
    }

    private fun localName(element: Element): String =
        (element.localName ?: element.tagName.substringAfter(':')).lowercase(Locale.ROOT)

    private fun elementsByLocalName(parent: Element, targetLocalName: String): List<Element> {
        val nodes = parent.getElementsByTagNameNS("*", targetLocalName)
        val out = ArrayList<Element>(nodes.length)
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            if (node is Element && localName(node) == targetLocalName) {
                out += node
            }
        }
        return out
    }

    private fun firstChildText(parent: Element, targetLocalName: String): String? =
        elementsByLocalName(parent, targetLocalName)
            .mapNotNull { it.textContent?.trim()?.takeIf { text -> text.isNotEmpty() } }
            .firstOrNull()

    sealed interface ValidationOutcome {
        data class Valid(
            val summary: EpubPackageSummary,
            val warnings: List<EpubValidationWarning>,
        ) : ValidationOutcome

        data class Rejected(
            val issue: EpubValidationIssue,
            val warnings: List<EpubValidationWarning>,
        ) : ValidationOutcome
    }

    companion object {
        private const val CONTAINER_PATH = "META-INF/container.xml"
        private const val OPF_MEDIA_TYPE = "application/oebps-package+xml"
        private const val SPINE_PRE_PAGINATED_PROPERTY = "rendition:layout-pre-paginated"
        private const val STREAM_BUFFER_BYTES = 64 * 1024
    }
}
