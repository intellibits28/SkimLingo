package ai.voxnexus.mt.demo.persistence

import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryKeys
import ai.voxnexus.mt.demo.glossary.GlossaryProcessor
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubGlossaryCacheInvalidationTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roomMigration1To2IssuesExpectedNonDestructiveSqlAndEntityRoundTrips() {
        val migration = SkimLingoDatabase.MIGRATION_1_2
        assertEquals(1, migration.startVersion)
        assertEquals(2, migration.endVersion)

        val statements = mutableListOf<String>()
        val dbProxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty() && args[0] is String) {
                statements += args[0] as String
            }
            null
        } as SupportSQLiteDatabase

        migration.migrate(dbProxy)

        assertEquals(3, statements.size)
        assertTrue(statements[0].contains("CREATE TABLE IF NOT EXISTS `glossary_entries`"))
        assertTrue(statements[0].contains("`normalizedSourceTerm` TEXT NOT NULL"))
        assertTrue(statements[1].contains("CREATE INDEX IF NOT EXISTS `index_glossary_entries_sourceLang_targetLang`"))
        assertTrue(
            statements[2].contains(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_glossary_entries_sourceLang_targetLang_normalizedSourceTerm`",
            ),
        )
        for (sql in statements) {
            assertFalse(sql.contains("DROP ", ignoreCase = true))
            assertFalse(sql.contains("DELETE ", ignoreCase = true))
            assertFalse(sql.contains("ALTER TABLE `book_jobs`", ignoreCase = true))
            assertFalse(sql.contains("ALTER TABLE `segment_states`", ignoreCase = true))
            assertFalse(sql.contains("ALTER TABLE `translation_cache`", ignoreCase = true))
        }

        val entry = GlossaryEntry(
            id = GlossaryKeys.entryId("en", "my", "Geneva"),
            sourceTerm = "  Geneva  ",
            targetTerm = "  \u1002\u103B\u1014\u102E\u1017\u102C ",
            sourceLang = " en ",
            targetLang = " my ",
            caseSensitive = true,
            updatedAtMs = 999L,
        )
        val entity = GlossaryEntryEntity.fromEntry(entry)
        assertEquals("geneva", entity.normalizedSourceTerm)
        assertEquals("en", entity.sourceLang)
        assertEquals("my", entity.targetLang)
        assertEquals(
            entry.copy(
                sourceTerm = "Geneva",
                targetTerm = "\u1002\u103B\u1014\u102E\u1017\u102C",
                sourceLang = "en",
                targetLang = "my",
            ),
            entity.toEntry(),
        )
    }

    @Test
    fun inMemoryStoreGlossaryCrudEnforcesLanguagePairAndCanonicalUniqueness() = runTest {
        val store = InMemoryEpubPersistenceStore()
        val firstId = GlossaryKeys.entryId("en", "my", "Geneva")
        store.upsertGlossaryEntry(
            GlossaryEntry(
                id = firstId,
                sourceTerm = "Geneva",
                targetTerm = "\u1002\u103B\u1014\u102E\u1017\u102C",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = false,
                updatedAtMs = 300L,
            ),
        )
        store.upsertGlossaryEntry(
            GlossaryEntry(
                id = "custom-id",
                sourceTerm = "geneva",
                targetTerm = "\u1002\u103B\u102E\u1014\u102E\u1017\u102C",
                sourceLang = "en",
                targetLang = "my",
                caseSensitive = true,
                updatedAtMs = 400L,
            ),
        )
        store.upsertGlossaryEntry(
            GlossaryEntry(
                id = GlossaryKeys.entryId("en", "zh", "Geneva"),
                sourceTerm = "Geneva",
                targetTerm = "Rineiwa",
                sourceLang = "en",
                targetLang = "zh",
                updatedAtMs = 500L,
            ),
        )

        val enMy = store.loadGlossaryEntries("en", "my")
        assertEquals(1, enMy.size)
        assertEquals("custom-id", enMy.first().id)
        assertEquals("\u1002\u103B\u102E\u1014\u102E\u1017\u102C", enMy.first().targetTerm)
        assertTrue(enMy.first().caseSensitive)

        val enZh = store.loadGlossaryEntries("en", "zh")
        assertEquals(1, enZh.size)
        assertNull(store.loadGlossaryEntries("my", "en").firstOrNull())

        store.deleteGlossaryEntry("custom-id")
        assertTrue(store.loadGlossaryEntries("en", "my").isEmpty())
        assertEquals(1, store.loadGlossaryEntries("en", "zh").size)
    }

    @Test
    fun glossaryChangeInvalidatesOnlyMatchingNonEditedSegmentsAndCacheKeyIncludesFingerprint() = runTest {
        val store = InMemoryEpubPersistenceStore()
        val coordinator = EpubPersistenceCoordinator(store)
        val book = loadBook(
            buildEpub(
                listOf(
                    "Welcome to Geneva.",
                    "The weather stays calm.",
                    "Edited mention of Geneva.",
                ),
            ),
            "glossary_cache.epub",
        )
        val pair = LanguagePair("en", "my")
        val initial = coordinator.rehydrateBook(book, pair, EpubOutputMode.BILINGUAL, null, nowMs = 100L)
        val blocks = book.document.blocks
        assertEquals(3, blocks.size)

        for ((idx, tr) in listOf("old-geneva", "steady-weather", "user-edited").withIndex()) {
            val rec = TranslationRecord(
                documentId = book.document.id,
                blockId = blocks[idx].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = blocks[idx].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = tr,
            )
            coordinator.persistBlockOutcome(initial.jobId, book, rec, 0, nowMs = 110L + idx)
        }
        coordinator.markSegmentEdited(initial.jobId, book, blocks[2].id, pair, "user-edited", nowMs = 120L)

        val genevaV1 = listOf(GlossaryEntry("g1", "Geneva", "my-Geneva-1", "en", "my", updatedAtMs = 200L))
        val afterAdd = coordinator.rehydrateBook(
            book = book,
            pair = pair,
            mode = EpubOutputMode.BILINGUAL,
            selectedChapterPaths = null,
            nowMs = 200L,
            glossaryEntries = genevaV1,
        )
        assertNull(afterAdd.reusableRecords[blocks[0].id])
        assertEquals("steady-weather", afterAdd.reusableRecords[blocks[1].id]?.translatedText)
        assertEquals("user-edited", afterAdd.reusableRecords[blocks[2].id]?.translatedText)
        assertEquals(SegmentStatus.PENDING, store.loadSegments(initial.jobId)[0].status)

        coordinator.persistBlockOutcome(
            jobId = initial.jobId,
            book = book,
            record = TranslationRecord(
                documentId = book.document.id,
                blockId = blocks[0].id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = blocks[0].sourceHash,
                pair = pair,
                status = BlockStatus.COMPLETED,
                translatedText = "with-geneva-1",
            ),
            previousAttempts = 1,
            nowMs = 250L,
            glossaryEntries = genevaV1,
        )
        val fpV1 = GlossaryProcessor.blockFingerprint(blocks[0].sourceText, genevaV1)
        assertEquals(
            "with-geneva-1",
            store.getCachedTranslation(
                TranslationCacheKeys.cacheSourceHash(blocks[0].sourceText, emptyList(), fpV1),
                "en",
                "my",
            )?.translation,
        )

        val afterDelete = coordinator.rehydrateBook(
            book = book,
            pair = pair,
            mode = EpubOutputMode.BILINGUAL,
            selectedChapterPaths = null,
            nowMs = 300L,
            glossaryEntries = emptyList(),
        )
        assertEquals("old-geneva", afterDelete.reusableRecords[blocks[0].id]?.translatedText)
        assertEquals("steady-weather", afterDelete.reusableRecords[blocks[1].id]?.translatedText)
        assertEquals("user-edited", afterDelete.reusableRecords[blocks[2].id]?.translatedText)
        assertEquals(1, afterDelete.cacheHitCount)
        assertFalse(
            TranslationCacheKeys.cacheSourceHash(blocks[0].sourceText, emptyList(), fpV1, chunkingVersion = 1) ==
                TranslationCacheKeys.cacheSourceHash(blocks[0].sourceText, emptyList(), fpV1, chunkingVersion = 2),
        )
    }

    private fun loadBook(epubFile: File, displayName: String): LoadedEpubBook {
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_${System.nanoTime()}"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val ws = (importer.importStream(epubFile::inputStream, displayName) as ai.voxnexus.mt.demo.epub.EpubIntakeResult.Valid).workspace
        val extracted = EpubInputAdapter().extract(ws) as ai.voxnexus.mt.demo.epub.EpubExtractionResult.Success
        return LoadedEpubBook(ws, extracted.document, extracted.reconstruction)
    }

    private fun buildEpub(paragraphs: List<String>): File {
        val body = paragraphs.joinToString("\n") { "    <p>$it</p>" }
        val entries = mapOf(
            "META-INF/container.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""".toByteArray(StandardCharsets.UTF_8),
            "OEBPS/content.opf" to """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
    <dc:identifier id="uid">urn:uuid:gloss-test-1</dc:identifier>
    <dc:title>Glossary Test Book</dc:title>
    <dc:language>en</dc:language>
  </metadata>
  <manifest><item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
  <spine><itemref idref="ch1"/></spine>
</package>""".toByteArray(StandardCharsets.UTF_8),
            "OEBPS/ch1.xhtml" to """<?xml version="1.0" encoding="UTF-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Ch 1</title></head><body>
$body
</body></html>""".toByteArray(StandardCharsets.UTF_8),
        )
        val out = tempFolder.newFile("src_${System.nanoTime()}.epub")
        ZipOutputStream(out.outputStream()).use { zip ->
            val mimetypeBytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            val crc = CRC32().apply { update(mimetypeBytes) }.value
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimetypeBytes.size.toLong()
                compressedSize = mimetypeBytes.size.toLong()
                this.crc = crc
            }
            zip.putNextEntry(mimeEntry)
            zip.write(mimetypeBytes)
            zip.closeEntry()
            for ((path, data) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out
    }
}
