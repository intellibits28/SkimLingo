package ai.voxnexus.mt.demo.epub

import org.w3c.dom.Document
import org.w3c.dom.Node
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

internal object AtomicFileReplacer {
    fun replace(tmpFile: File, targetFile: File) {
        if (!tmpFile.isFile) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Staged export temp file is missing"),
            )
        }
        val atomicMoved = try {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            true
        } catch (_: AtomicMoveNotSupportedException) {
            false
        } catch (_: IOException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }
        if (atomicMoved) return

        val replaced = runCatching {
            Files.move(
                tmpFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            true
        }.getOrDefault(false)
        if (replaced) return

        if (targetFile.exists() && !targetFile.delete()) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Unable to replace existing export file"),
            )
        }
        if (!tmpFile.renameTo(targetFile)) {
            throw EpubValidationException(
                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Failed finalizing exported file"),
            )
        }
    }
}

/**
 * Post-build export validators executed on staged temp files BEFORE atomic replace.
 * Validation failures throw [EpubValidationException] with [EpubValidationErrorCode.EXPORT_VALIDATION_FAILED]
 * so any previously exported file remains completely untouched.
 */
internal object ExportArtifactValidator {
    private val PLACEHOLDER_LEAK_REGEX = Regex("X[A-Z]+[1-9][0-9]*X")
    private val DATA_URI_BASE64_REGEX = Regex("data:[^\\s)>\"]+;base64,[A-Za-z0-9+/=]+")
    private val XHTML_EXTENSIONS = setOf("xhtml", "html", "htm")
    private val XML_EXTENSIONS = setOf("opf", "ncx", "xml")
    private val SKIPPED_TEXT_WALK_SUBTREES = setOf("script", "style")
    private const val MIMETYPE_ENTRY = "mimetype"
    private val EXPECTED_MIMETYPE_BYTES = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)

    fun validateEpubExport(
        archiveFile: File,
        expectedSpinePaths: List<String> = emptyList(),
        config: EpubSafetyConfig = EpubSafetyConfig(),
        isCancelled: () -> Boolean = { false },
    ) {
        if (!archiveFile.isFile || archiveFile.length() <= 0L) {
            fail("Exported EPUB archive is missing or empty")
        }

        val zip = try {
            ZipFile(archiveFile)
        } catch (e: ZipException) {
            fail("Exported EPUB is not a valid ZIP archive: ${e.message?.take(80) ?: "corrupt ZIP"}")
        } catch (e: IOException) {
            fail("Unable to read exported EPUB: ${e.message?.take(80) ?: "I/O error"}")
        }

        zip.use { openZip ->
            val rawEntries = openZip.entries()
            if (!rawEntries.hasMoreElements()) {
                fail("Exported EPUB archive contains no entries")
            }
            val firstEntry = rawEntries.nextElement()
            if (firstEntry.isDirectory || firstEntry.name != MIMETYPE_ENTRY) {
                fail("EPUB mimetype must be the first archive entry (found '${firstEntry.name}')")
            }
            if (firstEntry.method != ZipEntry.STORED) {
                fail("EPUB mimetype entry must be uncompressed (STORED)")
            }
            val mimetypeBytes = openZip.getInputStream(firstEntry).use { it.readBytes() }
            if (!mimetypeBytes.contentEquals(EXPECTED_MIMETYPE_BYTES) ||
                firstEntry.size != EXPECTED_MIMETYPE_BYTES.size.toLong()
            ) {
                fail("EPUB mimetype entry content is invalid")
            }
        }

        when (val outcome = EpubArchiveValidator(config).validate(archiveFile, isCancelled)) {
            is EpubArchiveValidator.ValidationOutcome.Rejected -> {
                if (outcome.issue.code == EpubValidationErrorCode.CANCELLED) {
                    throw EpubValidationException(outcome.issue)
                }
                fail("EPUB structure check failed (${outcome.issue.code}): ${outcome.issue.message}")
            }
            is EpubArchiveValidator.ValidationOutcome.Valid -> {
                val mimetypeWarn = outcome.warnings.firstOrNull { it.code == "NONSTANDARD_MIMETYPE_ENTRY" }
                if (mimetypeWarn != null) {
                    fail(mimetypeWarn.message)
                }
            }
        }

        try {
            ZipFile(archiveFile).use { openZip ->
                val entriesByKey = LinkedHashMap<String, ZipEntry>()
                val entries = openZip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory) {
                        val validated = EpubPathValidator.validateEntryPath(entry.name)
                        entriesByKey[EpubPathValidator.normalizedCollisionKey(validated)] = entry
                    }
                }

                for (spinePath in expectedSpinePaths) {
                    val key = EpubPathValidator.normalizedCollisionKey(spinePath)
                    if (!entriesByKey.containsKey(key)) {
                        fail("Missing expected spine item in exported EPUB: $spinePath")
                    }
                }

                for ((_, entry) in entriesByKey) {
                    if (isCancelled()) {
                        throw EpubValidationException(
                            EpubValidationIssue(EpubValidationErrorCode.CANCELLED, "EPUB validation cancelled"),
                        )
                    }
                    val ext = entry.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    if (ext in XHTML_EXTENSIONS || ext in XML_EXTENSIONS) {
                        val bytes = openZip.getInputStream(entry).use { it.readBytes() }
                        val doc = if (ext in XHTML_EXTENSIONS) {
                            EpubContentXmlParser.parse(bytes, entry.name)
                        } else {
                            SafeXmlParser.parse(bytes, entry.name)
                        }
                        findLeakedPlaceholderInDocument(doc)?.let { leaked ->
                            fail("Placeholder token '$leaked' leaked into ${entry.name}", entry.name)
                        }
                    }
                }
            }
        } catch (e: EpubValidationException) {
            throw e
        } catch (e: ZipException) {
            fail("Exported EPUB ZIP re-read failed: ${e.message?.take(80) ?: "corrupt ZIP"}")
        } catch (e: IOException) {
            fail("Exported EPUB I/O validation failed: ${e.message?.take(80) ?: "I/O error"}")
        }
    }

    fun validateXmlEntryBytes(entryBytes: ByteArray, entryPath: String) {
        val ext = entryPath.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val doc = if (ext in XHTML_EXTENSIONS || ext.isEmpty()) {
            EpubContentXmlParser.parse(entryBytes, entryPath)
        } else {
            SafeXmlParser.parse(entryBytes, entryPath)
        }
        findLeakedPlaceholderInDocument(doc)?.let { leaked ->
            fail("Placeholder token '$leaked' leaked into $entryPath", entryPath)
        }
    }

    fun validateTextExport(
        file: File,
        formatLabel: String,
        expectNonEmpty: Boolean,
    ) {
        if (!file.isFile) {
            fail("$formatLabel export temp file is missing")
        }
        val bytes = try {
            file.readBytes()
        } catch (e: IOException) {
            fail("Unable to re-read exported $formatLabel file: ${e.message?.take(80) ?: "I/O error"}")
        }
        val decoded = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            fail("Exported $formatLabel file is not valid UTF-8")
        }
        if (expectNonEmpty && decoded.isBlank()) {
            fail("Exported $formatLabel file is empty")
        }
        val sanitizedForScan = DATA_URI_BASE64_REGEX.replace(decoded, " ")
        val leaked = PLACEHOLDER_LEAK_REGEX.find(sanitizedForScan)?.value
        if (leaked != null) {
            fail("Placeholder token '$leaked' leaked into $formatLabel export")
        }
    }

    private fun findLeakedPlaceholderInDocument(doc: Document): String? {
        val root = doc.documentElement ?: return null
        fun walk(node: Node): String? {
            if (node.nodeType == Node.TEXT_NODE || node.nodeType == Node.CDATA_SECTION_NODE) {
                val match = PLACEHOLDER_LEAK_REGEX.find(node.nodeValue.orEmpty())
                if (match != null) return match.value
                return null
            }
            if (node.nodeType == Node.ELEMENT_NODE) {
                val local = (node.localName ?: node.nodeName.substringAfter(':')).lowercase(Locale.ROOT)
                if (local in SKIPPED_TEXT_WALK_SUBTREES) return null
            }
            var child = node.firstChild
            while (child != null) {
                walk(child)?.let { return it }
                child = child.nextSibling
            }
            return null
        }
        return walk(root)
    }

    private fun fail(message: String, entryPath: String? = null): Nothing {
        throw EpubValidationException(
            EpubValidationIssue(
                code = EpubValidationErrorCode.EXPORT_VALIDATION_FAILED,
                message = message,
                entryPath = entryPath,
            ),
        )
    }
}
