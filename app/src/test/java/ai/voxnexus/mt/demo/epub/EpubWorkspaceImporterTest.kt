package ai.voxnexus.mt.demo.epub

import ai.voxnexus.mt.demo.document.ContentHashes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubWorkspaceImporterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun importsValidEpubIntoPrivateWorkspaceWithoutModifyingSource() {
        val sourceBytes = buildValidEpubBytes()
        val sourceFile = tempFolder.newFile("original.epub").apply { writeBytes(sourceBytes) }
        val beforeSha = ContentHashes.sha256Hex(sourceFile.readBytes())
        val root = tempFolder.newFolder("workspaces")
        val progress = mutableListOf<Float>()

        val importer = EpubWorkspaceImporter(
            workspaceRoot = root,
            freeSpaceProvider = { 500L * 1024L * 1024L },
            idGenerator = { "ws-1" },
        )

        val result = importer.importStream(
            openStream = { sourceFile.inputStream() },
            displayName = "novel.epub",
            knownSizeBytes = sourceBytes.size.toLong(),
            onProgress = { progress += it },
        )

        assertTrue(result is EpubIntakeResult.Valid)
        val workspace = (result as EpubIntakeResult.Valid).workspace
        assertEquals("ws-1", workspace.workspaceId)
        assertEquals("novel.epub", workspace.displayName)
        assertEquals(beforeSha, workspace.sourceSha256)
        assertEquals("epub-v1:${sourceBytes.size}:$beforeSha", workspace.sourceRevision.value)
        assertEquals("Imported Novel", workspace.summary.title)
        assertTrue(workspace.sourceCopyFile.isFile)
        assertTrue(progress.isNotEmpty() && progress.last() == 1f)
        // Original source file SHA-256 remains untouched.
        assertEquals(beforeSha, ContentHashes.sha256Hex(sourceFile.readBytes()))

        assertTrue(importer.deleteWorkspace(workspace))
        assertFalse(workspace.workspaceDir.exists())
    }

    @Test
    fun rejectsOversizedStreamWhenKnownSizeIsUnknownAndCleansUpTempWorkspace() {
        val sourceBytes = buildValidEpubBytes()
        val root = tempFolder.newFolder("workspaces_oversize")
        val importer = EpubWorkspaceImporter(
            workspaceRoot = root,
            freeSpaceProvider = { 500L * 1024L * 1024L },
            config = EpubSafetyConfig(maxCompressedArchiveBytes = sourceBytes.size.toLong() - 10L),
            idGenerator = { "ws-oversize" },
        )

        val result = importer.importStream(
            openStream = { ByteArrayInputStream(sourceBytes) },
            displayName = "unknown_size.epub",
            knownSizeBytes = null,
        )

        assertTrue(result is EpubIntakeResult.Rejected)
        assertEquals(
            EpubValidationErrorCode.ARCHIVE_TOO_LARGE,
            (result as EpubIntakeResult.Rejected).issue.code,
        )
        assertFalse(File(root, "ws-oversize").exists())
    }

    @Test
    fun rejectsWhenFreeSpaceIsBelowSafetyMargin() {
        val root = tempFolder.newFolder("workspaces_space")
        val importer = EpubWorkspaceImporter(
            workspaceRoot = root,
            freeSpaceProvider = { 10L * 1024L * 1024L },
        )

        val result = importer.importStream(
            openStream = { ByteArrayInputStream(buildValidEpubBytes()) },
            displayName = "book.epub",
            knownSizeBytes = 1024L,
        )

        assertEquals(
            EpubValidationErrorCode.INSUFFICIENT_STORAGE,
            (result as EpubIntakeResult.Rejected).issue.code,
        )
    }

    @Test
    fun cancelsMidImportAndCleansUpTempFiles() {
        val root = tempFolder.newFolder("workspaces_cancel")
        val cancelFlag = AtomicBoolean(false)
        val importer = EpubWorkspaceImporter(
            workspaceRoot = root,
            freeSpaceProvider = { 500L * 1024L * 1024L },
            idGenerator = { "ws-cancel" },
        )

        val result = importer.importStream(
            openStream = { ByteArrayInputStream(buildValidEpubBytes()) },
            displayName = "cancel.epub",
            knownSizeBytes = buildValidEpubBytes().size.toLong(),
            onProgress = { cancelFlag.set(true) },
            isCancelled = { cancelFlag.get() },
        )

        assertEquals(
            EpubValidationErrorCode.CANCELLED,
            (result as EpubIntakeResult.Rejected).issue.code,
        )
        assertFalse(File(root, "ws-cancel").exists())
    }

    @Test
    fun cleansUpWorkspaceWhenValidationRejectsCopiedArchive() {
        val badBytes = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zos ->
                zos.putNextEntry(ZipEntry("META-INF/encryption.xml"))
                zos.write("<encryption/>".toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }.toByteArray()

        val root = tempFolder.newFolder("workspaces_drm")
        val importer = EpubWorkspaceImporter(
            workspaceRoot = root,
            freeSpaceProvider = { 500L * 1024L * 1024L },
            idGenerator = { "ws-drm" },
        )

        val result = importer.importStream(
            openStream = { ByteArrayInputStream(badBytes) },
            displayName = "drm.epub",
        )

        assertEquals(
            EpubValidationErrorCode.DRM_OR_ENCRYPTION_DETECTED,
            (result as EpubIntakeResult.Rejected).issue.code,
        )
        assertFalse(File(root, "ws-drm").exists())
    }

    @Test
    fun stage1EpubPackageHasZeroEngineTextAdapterOrUiDependencies() {
        val epubClasses = listOf(
            EpubValidationErrorCode::class.java,
            EpubValidationIssue::class.java,
            EpubValidationWarning::class.java,
            EpubPackageSummary::class.java,
            ValidatedEpubWorkspace::class.java,
            EpubIntakeResult::class.java,
            EpubSafetyConfig::class.java,
            EpubPathValidator::class.java,
            SafeXmlParser::class.java,
            EpubArchiveValidator::class.java,
            EpubWorkspaceImporter::class.java,
            AndroidEpubIntake::class.java,
        )
        val forbiddenPrefixes = listOf(
            "ai.voxnexus.mt.demo.engine.",
            "ai.voxnexus.mt.demo.document.text.",
            "ai.voxnexus.mt.demo.ui.",
            "androidx.room.",
            "androidx.work.",
        )

        epubClasses.forEach { clazz ->
            clazz.declaredFields.forEach { field ->
                assertNoForbiddenType(field.genericType, forbiddenPrefixes, "${clazz.simpleName}.${field.name}")
            }
            clazz.declaredMethods.forEach { method ->
                assertNoForbiddenType(method.genericReturnType, forbiddenPrefixes, "${clazz.simpleName}.${method.name}()")
                method.genericParameterTypes.forEach { param ->
                    assertNoForbiddenType(param, forbiddenPrefixes, "${clazz.simpleName}.${method.name}(param)")
                }
            }
        }
    }

    private fun buildValidEpubBytes(): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            val mime = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            zos.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    compressedSize = mime.size.toLong()
                    crc = CRC32().apply { update(mime) }.value
                },
            )
            zos.write(mime)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent().toByteArray(StandardCharsets.UTF_8),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Imported Novel</dc:title>
                    <dc:creator>Writer</dc:creator>
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="ch1"/></spine>
                </package>""".trimIndent().toByteArray(StandardCharsets.UTF_8),
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("OEBPS/ch1.xhtml"))
            zos.write("<html xmlns=\"http://www.w3.org/1999/xhtml\"><body><p>Chapter 1</p></body></html>".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }

    private fun assertNoForbiddenType(type: Type, forbiddenPrefixes: List<String>, location: String) {
        when (type) {
            is Class<*> -> {
                val name = type.name
                assertTrue(
                    "$location must not reference forbidden type $name",
                    forbiddenPrefixes.none { name.startsWith(it) },
                )
            }
            is ParameterizedType -> {
                assertNoForbiddenType(type.rawType, forbiddenPrefixes, location)
                type.actualTypeArguments.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
            is WildcardType -> {
                type.upperBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
                type.lowerBounds.forEach { assertNoForbiddenType(it, forbiddenPrefixes, location) }
            }
        }
    }
}
