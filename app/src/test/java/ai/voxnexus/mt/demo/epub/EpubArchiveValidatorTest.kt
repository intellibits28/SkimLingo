package ai.voxnexus.mt.demo.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubArchiveValidatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun validEpub3AndEpub2ArchivesPassValidationAndExtractMetadata() {
        val epub3 = writeZip("valid3.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("OEBPS/content.opf"))
            addDeflated(
                "OEBPS/content.opf",
                opfXml(
                    version = "3.0",
                    title = "Sample EPUB 3",
                    author = "Author Three",
                    language = "en",
                    manifestItems = listOf(
                        """<item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>""",
                        """<item id="img" href="images/cover.png" media-type="image/png"/>""",
                    ),
                    spineItems = listOf("""<itemref idref="ch1"/>"""),
                ),
            )
            addDeflated("OEBPS/text/ch1.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hi</p></body></html>")
            addDeflated("OEBPS/images/cover.png", byteArrayOf(1, 2, 3, 4))
        }

        val outcome3 = EpubArchiveValidator().validate(epub3)
        assertTrue(outcome3 is EpubArchiveValidator.ValidationOutcome.Valid)
        val valid3 = outcome3 as EpubArchiveValidator.ValidationOutcome.Valid
        assertEquals("OEBPS/content.opf", valid3.summary.opfPath)
        assertEquals("3.0", valid3.summary.epubVersion)
        assertEquals("Sample EPUB 3", valid3.summary.title)
        assertEquals("Author Three", valid3.summary.author)
        assertEquals("en", valid3.summary.declaredLanguage)
        assertEquals(1, valid3.summary.spineItemCount)
        assertTrue(valid3.warnings.isEmpty())

        val epub2 = writeZip("valid2.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                opfXml(
                    version = "2.0",
                    title = "Sample EPUB 2",
                    author = "Author Two",
                    language = "ja",
                    manifestItems = listOf(
                        """<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""",
                        """<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>""",
                    ),
                    spineItems = listOf("""<itemref idref="ch1"/>"""),
                ),
            )
            addDeflated("toc.ncx", "<ncx/>")
            addDeflated("ch1.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hi</p></body></html>")
        }

        val outcome2 = EpubArchiveValidator().validate(epub2)
        assertTrue(outcome2 is EpubArchiveValidator.ValidationOutcome.Valid)
        assertEquals("2.0", (outcome2 as EpubArchiveValidator.ValidationOutcome.Valid).summary.epubVersion)
    }

    @Test
    fun rejectsNonZipAndCorruptTruncatedArchive() {
        val nonZip = tempFolder.newFile("not_zip.epub").apply { writeText("NOTAZIP") }
        val nonZipResult = EpubArchiveValidator().validate(nonZip)
        assertEquals(
            EpubValidationErrorCode.NOT_A_ZIP,
            (nonZipResult as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val valid = buildMinimalValidEpub("truncated.epub")
        val bytes = valid.readBytes()
        val truncated = tempFolder.newFile("corrupt.epub").apply {
            writeBytes(bytes.copyOf(bytes.size / 2))
        }
        val corruptResult = EpubArchiveValidator().validate(truncated)
        assertEquals(
            EpubValidationErrorCode.CORRUPT_ARCHIVE,
            (corruptResult as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsCompressedArchiveExceedingLimit() {
        val epub = buildMinimalValidEpub("oversize_compressed.epub")
        val validator = EpubArchiveValidator(
            EpubSafetyConfig(maxCompressedArchiveBytes = epub.length() - 1L),
        )
        val result = validator.validate(epub)
        assertEquals(
            EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
            (result as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsTotalUncompressedSizeExceedingLimit() {
        val epub = writeZip("total_uncompressed.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                opfXml(
                    manifestItems = listOf(
                        """<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>""",
                        """<item id="blob" href="blob.bin" media-type="application/octet-stream"/>""",
                    ),
                    spineItems = listOf("""<itemref idref="ch1"/>"""),
                ),
            )
            addDeflated("ch1.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hi</p></body></html>")
            addDeflated("blob.bin", ByteArray(4096) { 0x41 })
        }

        val validator = EpubArchiveValidator(
            EpubSafetyConfig(maxTotalUncompressedBytes = 2048L),
        )
        val result = validator.validate(epub)
        assertEquals(
            EpubValidationErrorCode.UNCOMPRESSED_SIZE_EXCEEDED,
            (result as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsSingleTextAndBinaryEntryExceedingLimits() {
        val epub = writeZip("entry_limits.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                opfXml(
                    manifestItems = listOf("""<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>"""),
                    spineItems = listOf("""<itemref idref="ch1"/>"""),
                ),
            )
            addDeflated("ch1.xhtml", "<p>${"a".repeat(2048)}</p>")
        }
        val textRejected = EpubArchiveValidator(
            EpubSafetyConfig(maxSingleTextEntryBytes = 1024L),
        ).validate(epub)
        assertEquals(
            EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
            (textRejected as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val binaryEpub = writeZip("binary_limit.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                opfXml(
                    manifestItems = listOf(
                        """<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>""",
                        """<item id="img" href="cover.bin" media-type="application/octet-stream"/>""",
                    ),
                    spineItems = listOf("""<itemref idref="ch1"/>"""),
                ),
            )
            addDeflated("ch1.xhtml", "<p>ok</p>")
            addDeflated("cover.bin", ByteArray(2048) { 7 })
        }
        val binaryRejected = EpubArchiveValidator(
            EpubSafetyConfig(maxSingleBinaryEntryBytes = 1024L),
        ).validate(binaryEpub)
        assertEquals(
            EpubValidationErrorCode.ENTRY_SIZE_EXCEEDED,
            (binaryRejected as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsEntryCountExceedingLimit() {
        val epub = buildMinimalValidEpub("entry_count.epub")
        val validator = EpubArchiveValidator(EpubSafetyConfig(maxEntryCount = 2))
        val result = validator.validate(epub)
        assertEquals(
            EpubValidationErrorCode.ENTRY_COUNT_EXCEEDED,
            (result as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsZipBombExceedingCompressionRatioAboveThresholdAndAllowsSmallCompressibleEntry() {
        val bombEpub = writeZip("zip_bomb.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                opfXml(
                    manifestItems = listOf("""<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>"""),
                    spineItems = listOf("""<itemref idref="ch1"/>"""),
                ),
            )
            addDeflated("ch1.xhtml", "<p>${"A".repeat(40_000)}</p>")
        }

        // Below ratioGuardMinUncompressedBytes (e.g., 100_000), small highly-compressible text is allowed.
        val allowed = EpubArchiveValidator(
            EpubSafetyConfig(ratioGuardMinUncompressedBytes = 100_000L, maxCompressionRatio = 5),
        ).validate(bombEpub)
        assertTrue(allowed is EpubArchiveValidator.ValidationOutcome.Valid)

        // Above ratioGuardMinUncompressedBytes (e.g., 10_000), high ratio (> 5:1) is rejected.
        val rejected = EpubArchiveValidator(
            EpubSafetyConfig(ratioGuardMinUncompressedBytes = 10_000L, maxCompressionRatio = 5),
        ).validate(bombEpub)
        assertEquals(
            EpubValidationErrorCode.SUSPICIOUS_COMPRESSION_RATIO,
            (rejected as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsPathTraversalAndDuplicateNormalizedEntryPaths() {
        val traversalEpub = writeZip("traversal.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("../evil.txt", "oops")
        }
        val traversalResult = EpubArchiveValidator().validate(traversalEpub)
        assertEquals(
            EpubValidationErrorCode.PATH_TRAVERSAL,
            (traversalResult as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val duplicateCaseEpub = writeZip("dup_case.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated("meta-inf/container.xml", containerXml("content.opf"))
        }
        val dupResult = EpubArchiveValidator().validate(duplicateCaseEpub)
        assertEquals(
            EpubValidationErrorCode.DUPLICATE_ENTRY_PATH,
            (dupResult as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsEncryptionXmlAndRightsXmlDrmMarkers() {
        val encrypted = writeZip("drm_enc.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/encryption.xml", "<encryption/>")
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
        }
        assertEquals(
            EpubValidationErrorCode.DRM_OR_ENCRYPTION_DETECTED,
            (EpubArchiveValidator().validate(encrypted) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val rights = writeZip("drm_rights.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("meta-inf/RIGHTS.xml", "<rights/>")
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
        }
        assertEquals(
            EpubValidationErrorCode.DRM_OR_ENCRYPTION_DETECTED,
            (EpubArchiveValidator().validate(rights) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsXxeEntityAndExternalDtdInContainerAndOpfAndMalformedXml() {
        val xxeContainer = writeZip("xxe.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated(
                "META-INF/container.xml",
                """<?xml version="1.0"?>
                <!DOCTYPE container [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
        }
        assertEquals(
            EpubValidationErrorCode.UNSAFE_XML,
            (EpubArchiveValidator().validate(xxeContainer) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val externalDtdOpf = writeZip("dtd.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                """<?xml version="1.0"?>
                <!DOCTYPE package SYSTEM "http://example.invalid/opf.dtd">
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf"></package>""".trimIndent(),
            )
        }
        assertEquals(
            EpubValidationErrorCode.UNSAFE_XML,
            (EpubArchiveValidator().validate(externalDtdOpf) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val malformedOpf = writeZip("malformed.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated("content.opf", "<package><unclosed></package>")
        }
        assertEquals(
            EpubValidationErrorCode.MALFORMED_XML,
            (EpubArchiveValidator().validate(malformedOpf) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsPrePaginatedFixedLayoutAtPackageAndSpineLevel() {
        val packageFixed = writeZip("fixed_pkg.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                opfXml(
                    extraMeta = """<meta property="rendition:layout">pre-paginated</meta>""",
                    manifestItems = listOf("""<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>"""),
                    spineItems = listOf("""<itemref idref="ch1"/>"""),
                ),
            )
            addDeflated("ch1.xhtml", "<p>Fixed</p>")
        }
        assertEquals(
            EpubValidationErrorCode.FIXED_LAYOUT_UNSUPPORTED,
            (EpubArchiveValidator().validate(packageFixed) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val spineFixed = writeZip("fixed_spine.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated(
                "content.opf",
                opfXml(
                    manifestItems = listOf("""<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>"""),
                    spineItems = listOf("""<itemref idref="ch1" properties="rendition:layout-pre-paginated"/>"""),
                ),
            )
            addDeflated("ch1.xhtml", "<p>Fixed spine</p>")
        }
        assertEquals(
            EpubValidationErrorCode.FIXED_LAYOUT_UNSUPPORTED,
            (EpubArchiveValidator().validate(spineFixed) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    @Test
    fun rejectsMissingContainerMissingOpfAndEmptyOrBrokenSpine() {
        val noContainer = writeZip("no_container.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
        }
        assertEquals(
            EpubValidationErrorCode.MISSING_CONTAINER,
            (EpubArchiveValidator().validate(noContainer) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val missingOpf = writeZip("no_opf.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("OEBPS/missing.opf"))
        }
        assertEquals(
            EpubValidationErrorCode.MISSING_OPF,
            (EpubArchiveValidator().validate(missingOpf) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )

        val emptySpine = writeZip("empty_spine.epub") {
            addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
            addDeflated("META-INF/container.xml", containerXml("content.opf"))
            addDeflated("content.opf", opfXml(manifestItems = emptyList(), spineItems = emptyList()))
        }
        assertEquals(
            EpubValidationErrorCode.EMPTY_SPINE,
            (EpubArchiveValidator().validate(emptySpine) as EpubArchiveValidator.ValidationOutcome.Rejected).issue.code,
        )
    }

    private fun buildMinimalValidEpub(name: String): File = writeZip(name) {
        addStored("mimetype", "application/epub+zip".toByteArray(StandardCharsets.US_ASCII))
        addDeflated("META-INF/container.xml", containerXml("content.opf"))
        addDeflated(
            "content.opf",
            opfXml(
                manifestItems = listOf("""<item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>"""),
                spineItems = listOf("""<itemref idref="ch1"/>"""),
            ),
        )
        addDeflated("ch1.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Hello</p></body></html>")
    }

    private fun writeZip(fileName: String, build: ZipBuilder.() -> Unit): File {
        val outFile = tempFolder.newFile(fileName)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            ZipBuilder(zos).build()
        }
        outFile.writeBytes(baos.toByteArray())
        return outFile
    }

    private class ZipBuilder(private val zos: ZipOutputStream) {
        fun addStored(path: String, bytes: ByteArray) {
            val crc = CRC32().apply { update(bytes) }.value
            val entry = ZipEntry(path).apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = bytes.size.toLong()
                this.crc = crc
            }
            zos.putNextEntry(entry)
            zos.write(bytes)
            zos.closeEntry()
        }

        fun addDeflated(path: String, text: String) =
            addDeflated(path, text.toByteArray(StandardCharsets.UTF_8))

        fun addDeflated(path: String, bytes: ByteArray) {
            zos.putNextEntry(ZipEntry(path))
            zos.write(bytes)
            zos.closeEntry()
        }
    }

    private fun containerXml(opfPath: String): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="$opfPath" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
    """.trimIndent().trimStart()

    private fun opfXml(
        version: String = "3.0",
        title: String = "Book",
        author: String = "Author",
        language: String = "en",
        extraMeta: String = "",
        manifestItems: List<String>,
        spineItems: List<String>,
    ): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <package version="$version" xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid">
          <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:title>$title</dc:title>
            <dc:creator>$author</dc:creator>
            <dc:language>$language</dc:language>
            $extraMeta
          </metadata>
          <manifest>
            ${manifestItems.joinToString("\n            ")}
          </manifest>
          <spine>
            ${spineItems.joinToString("\n            ")}
          </spine>
        </package>
    """.trimIndent().trimStart()
}
