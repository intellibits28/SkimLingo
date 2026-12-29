package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.book.BookTranslationPipeline
import ai.voxnexus.mt.demo.book.BookWorkspaceImporter
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationFailure
import ai.voxnexus.mt.demo.document.TranslationFailureKind
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.persistence.TranslationCacheKeys
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import ai.voxnexus.mt.demo.ui.EpubPhase
import ai.voxnexus.mt.demo.ui.EpubSessionController
import ai.voxnexus.mt.demo.ui.LanguagePair
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class CloudSegmentRetranslateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeCloudSession(
        private val providerImpl: (onPause: (CloudPause) -> Unit) -> TranslationProvider,
    ) : CloudBookSession {
        data class CallSpec(
            val kind: String,
            val skillId: String?,
            val confirmed: Boolean,
        )

        val calls = mutableListOf<CallSpec>()
        val completedStaleJobs = mutableListOf<String>()
        val retries = mutableListOf<CloudPause>()
        val discards = mutableListOf<CloudPause>()
        var confirmPersistedCount = 0

        override fun isCloudMode(): Boolean = true

        override fun jobStart(
            pair: DocumentLanguagePair,
            glossary: List<GlossaryEntry>,
        ): CloudJobStart = jobStart(pair, glossary, skillId = null, highTokenSkillConfirmed = false)

        override fun jobStart(
            pair: DocumentLanguagePair,
            glossary: List<GlossaryEntry>,
            skillId: String?,
            highTokenSkillConfirmed: Boolean,
        ): CloudJobStart {
            calls += CallSpec("jobStart", skillId, highTokenSkillConfirmed)
            if (skillId == CloudSkillCatalog.MYA_THAN_TINT_ID &&
                (pair.target != "my" || !highTokenSkillConfirmed)
            ) {
                return CloudJobStart.Paused(CloudPauseReason.NOT_DISPATCHED)
            }
            val digestSeed = "${pair.source}:${pair.target}:${skillId ?: "none"}"
            return CloudJobStart.Ready("digest-$digestSeed")
        }

        override fun provider(
            bookSha256: String,
            jobId: String,
            glossary: List<GlossaryEntry>,
            onPause: (CloudPause) -> Unit,
        ): TranslationProvider = provider(bookSha256, jobId, glossary, onPause, null, false)

        override fun provider(
            bookSha256: String,
            jobId: String,
            glossary: List<GlossaryEntry>,
            onPause: (CloudPause) -> Unit,
            skillId: String?,
            highTokenSkillConfirmed: Boolean,
        ): TranslationProvider {
            calls += CallSpec("provider", skillId, highTokenSkillConfirmed)
            return providerImpl(onPause)
        }

        override fun confirmPersisted() {
            confirmPersistedCount++
        }

        override fun completeStaleReceivedForJob(jobId: String) {
            completedStaleJobs += jobId
        }

        override fun retry(pause: CloudPause) {
            retries += pause
        }

        override fun discard(pause: CloudPause) {
            discards += pause
        }
    }

    @Test
    fun cloudRetranslatePromotesFlaggedAndFailedEpubSegmentsAndRefreshesSummary() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val epubFile = buildEpubWithPreservedPre()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_cloud_retranslate_epub"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        val cleanOne = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B\u104B"
        val loopedLine = ("\u1006\u101B\u102C\u104A ").repeat(12) + "\u101F\u102F \u1019\u1031\u1038\u101E\u100A\u103A\u104B"
        val cleanTwo = "\u1012\u102F\u1010\u102D\u101A \u1005\u102C\u1000\u103C\u1031\u102C\u1004\u103A\u1038 \u1021\u1031\u102C\u1004\u103A\u1019\u103C\u1004\u103A\u101E\u100A\u103A\u104B"
        val cleanThree = "\u1010\u1010\u102D\u101A \u1005\u102C\u1000\u103C\u1031\u102C\u1004\u103A\u1038 \u1021\u1031\u102C\u1004\u103A\u1019\u103C\u1004\u103A\u101E\u100A\u103A\u104B"

        var fixSecond = false
        var fixThird = false
        val session = FakeCloudSession { _ ->
            object : TranslationProvider {
                override val providerId: String = "cloud-fake"
                override val supportedLanguages: List<String> = listOf("en", "my")
                override suspend fun translate(
                    request: TranslationRequest,
                    onPartial: (PartialTranslation) -> Unit,
                ): ProviderResult = when {
                    "First" in request.text -> ProviderResult.Completed(cleanOne, false, ProviderMetrics(wallMs = 4.0))
                    "Second" in request.text -> ProviderResult.Completed(
                        text = if (fixSecond) cleanTwo else loopedLine,
                        truncated = false,
                        metrics = ProviderMetrics(wallMs = 4.0),
                    )
                    fixThird -> ProviderResult.Completed(cleanThree, false, ProviderMetrics(wallMs = 4.0))
                    else -> ProviderResult.Failed(
                        TranslationFailure(TranslationFailureKind.INFERENCE_ERROR, false, "cloud-rejected"),
                    )
                }

                override fun cancel() {}
            }
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { error("Local translator must never be constructed in Cloud mode") },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
            cloudSession = session,
        )

        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "cloud_m5.epub") }
        advanceUntilIdle()
        controller.translateOrStop()
        advanceUntilIdle()

        val afterBook = controller.state.value
        assertEquals(EpubPhase.TRANSLATED, afterBook.phase)
        assertEquals(1, afterBook.passedBlocks)
        assertEquals(1, afterBook.flaggedBlocks)
        assertEquals(1, afterBook.failedBlocks)
        assertEquals(1, afterBook.importReport.totalPreservedCount)
        assertEquals(1, afterBook.preExportSummary?.preservedUnsupportedCount)
        assertEquals(1, afterBook.preExportSummary?.flaggedCount)
        assertEquals(1, afterBook.preExportSummary?.failedCount)

        val flaggedItem = afterBook.reviewItems.first { it.status == SegmentStatus.FLAGGED }
        val failedItem = afterBook.reviewItems.first { it.status == SegmentStatus.FAILED }
        assertTrue(QaFlagReason.REPETITION_LOOP in flaggedItem.qaFlags)

        // Retranslate FLAGGED block in Cloud mode -> DONE, summary refreshed, confirmPersisted called, cache untouched.
        val confirmsBefore = session.confirmPersistedCount
        val staleClearedBefore = session.completedStaleJobs.size
        fixSecond = true
        controller.retranslateSegment(flaggedItem.blockId)
        advanceUntilIdle()

        val afterRetryFlagged = controller.state.value
        assertEquals(2, afterRetryFlagged.passedBlocks)
        assertEquals(0, afterRetryFlagged.flaggedBlocks)
        assertEquals(1, afterRetryFlagged.failedBlocks)
        assertEquals(0, afterRetryFlagged.preExportSummary?.flaggedCount)
        assertEquals(1, afterRetryFlagged.preExportSummary?.failedCount)
        assertEquals(confirmsBefore + 1, session.confirmPersistedCount)
        assertEquals(staleClearedBefore + 1, session.completedStaleJobs.size)

        // Retranslate FAILED block -> DONE, failedCount drops to 0.
        fixThird = true
        controller.retranslateSegment(failedItem.blockId)
        advanceUntilIdle()

        val afterRetryFailed = controller.state.value
        assertEquals(3, afterRetryFailed.passedBlocks)
        assertEquals(0, afterRetryFailed.flaggedBlocks)
        assertEquals(0, afterRetryFailed.failedBlocks)
        assertEquals(0, afterRetryFailed.preExportSummary?.failedCount)
        assertEquals(1, afterRetryFailed.preExportSummary?.preservedUnsupportedCount)
        assertEquals(confirmsBefore + 2, session.confirmPersistedCount)
        assertNull(
            store.getCachedTranslation(
                TranslationCacheKeys.cacheSourceHash(flaggedItem.sourceText),
                "en",
                "my",
            ),
        )
    }

    @Test
    fun cloudRetranslateMarkdownRespectsSelectedSkillAndPreservesCodeBlocks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val importer = BookWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_cloud_retranslate_md"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        val mdBytes = (
            "# Chapter 1\n\n" +
                "First prose block.\n\n" +
                "```kotlin\nval codeBlock = 1\n```\n"
            ).toByteArray(StandardCharsets.UTF_8)

        val loopedLine = ("\u1006\u101B\u102C\u104A ").repeat(12) + "\u101F\u102F \u1019\u1031\u1038\u101E\u100A\u103A\u104B"
        val cleanProse = "\u1015\u1011\u1019 \u1005\u102C\u1015\u102D\u102F\u1012\u103A \u1021\u1031\u102C\u1004\u103A\u1019\u103C\u1004\u103A\u101E\u100A\u103A\u104B"
        var returnClean = false
        val session = FakeCloudSession { _ ->
            object : TranslationProvider {
                override val providerId: String = "cloud-fake-md"
                override val supportedLanguages: List<String> = listOf("en", "my")
                override suspend fun translate(
                    request: TranslationRequest,
                    onPartial: (PartialTranslation) -> Unit,
                ): ProviderResult = when {
                    "Chapter" in request.text -> ProviderResult.Completed(
                        "\u1021\u1001\u1014\u103A\u1038 \u1041",
                        false,
                        ProviderMetrics(wallMs = 3.0),
                    )
                    else -> ProviderResult.Completed(
                        if (returnClean) cleanProse else loopedLine,
                        false,
                        ProviderMetrics(wallMs = 3.0),
                    )
                }

                override fun cancel() {}
            }
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            bookPipeline = BookTranslationPipeline(pipeline),
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { error("Local translator must never run in Cloud mode") },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
            cloudSession = session,
        )

        controller.importAnyBook { _, _ -> importer.importStream({ mdBytes.inputStream() }, "guide.md") }
        advanceUntilIdle()
        controller.setCloudSkill(CloudSkillCatalog.MYA_THAN_TINT_ID, highTokenConfirmed = true)
        controller.translateOrStop()
        advanceUntilIdle()

        val initial = controller.state.value
        assertEquals(1, initial.flaggedBlocks)
        assertTrue(
            initial.importReport.notes.any { it.kind == PreservedBlockKind.PREFORMATTED_CODE },
        )

        val flaggedItem = initial.reviewItems.first { it.status == SegmentStatus.FLAGGED }
        session.calls.clear()
        returnClean = true
        controller.retranslateSegment(flaggedItem.blockId)
        advanceUntilIdle()

        val afterRetry = controller.state.value
        assertEquals(0, afterRetry.flaggedBlocks)
        assertEquals(2, afterRetry.passedBlocks)
        assertEquals(
            listOf(
                FakeCloudSession.CallSpec("jobStart", CloudSkillCatalog.MYA_THAN_TINT_ID, true),
                FakeCloudSession.CallSpec("provider", CloudSkillCatalog.MYA_THAN_TINT_ID, true),
            ),
            session.calls,
        )
    }

    @Test
    fun cloudPauseDuringRetranslatePreservesExistingSegmentStateAndRoutesRetryToSingleSegment() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = InMemoryEpubPersistenceStore()
        val epubFile = buildEpubWithPreservedPre()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_cloud_pause_retry"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val pipeline = EpubTranslationPipeline(
            inputAdapter = EpubInputAdapter(),
            outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
        )

        val cleanOne = "\u1019\u1004\u103A\u1039\u1002\u101C\u102C\u1015\u102B\u104B"
        val loopedLine = ("\u1006\u101B\u102C\u104A ").repeat(12) + "\u101F\u102F \u1019\u1031\u1038\u101E\u100A\u103A\u104B"
        val cleanTwo = "\u1012\u102F\u1010\u102D\u101A \u1005\u102C\u1000\u103C\u1031\u102C\u1004\u103A\u1038 \u1021\u1031\u102C\u1004\u103A\u1019\u103C\u1004\u103A\u101E\u100A\u103A\u104B"
        val cleanThree = "\u1010\u1010\u102D\u101A \u1005\u102C\u1000\u103C\u1031\u102C\u1004\u103A\u1038 \u1021\u1031\u102C\u1004\u103A\u1019\u103C\u1004\u103A\u101E\u100A\u103A\u104B"

        var pauseNextSecond = false
        var translatedSecondCalls = 0
        var translatedThirdCalls = 0
        val session = FakeCloudSession { onPause ->
            object : TranslationProvider {
                override val providerId: String = "cloud-fake-pause"
                override val supportedLanguages: List<String> = listOf("en", "my")
                override suspend fun translate(
                    request: TranslationRequest,
                    onPartial: (PartialTranslation) -> Unit,
                ): ProviderResult = when {
                    "First" in request.text -> ProviderResult.Completed(cleanOne, false, ProviderMetrics(wallMs = 4.0))
                    "Second" in request.text -> {
                        translatedSecondCalls++
                        if (pauseNextSecond) {
                            onPause(CloudPause(CloudPauseReason.OUTCOME_UNKNOWN, "req-seg-1"))
                            ProviderResult.Failed(
                                TranslationFailure(TranslationFailureKind.CANCELLED, false, "cloud-outcome-unknown"),
                            )
                        } else {
                            val text = if (translatedSecondCalls == 1) loopedLine else cleanTwo
                            ProviderResult.Completed(text, false, ProviderMetrics(wallMs = 4.0))
                        }
                    }
                    else -> {
                        translatedThirdCalls++
                        ProviderResult.Completed(cleanThree, false, ProviderMetrics(wallMs = 4.0))
                    }
                }

                override fun cancel() {}
            }
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = pipeline,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { null },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            persistenceStore = store,
            cloudSession = session,
        )

        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "pause.epub") }
        advanceUntilIdle()
        controller.translateOrStop()
        advanceUntilIdle()

        val flaggedItem = controller.state.value.reviewItems.first { it.status == SegmentStatus.FLAGGED }
        val thirdBeforeRetry = translatedThirdCalls

        // Pause during retranslate must NOT wipe flaggedItem back to PENDING!
        pauseNextSecond = true
        controller.retranslateSegment(flaggedItem.blockId)
        advanceUntilIdle()

        val pausedState = controller.state.value
        assertNotNull(pausedState.cloudPause)
        assertEquals("OUTCOME_UNKNOWN", pausedState.cloudPause?.reason)
        assertEquals("req-seg-1", pausedState.cloudPause?.requestId)
        assertEquals(1, pausedState.flaggedBlocks)
        assertEquals(
            flaggedItem.translatedText,
            pausedState.reviewItems.first { it.blockId == flaggedItem.blockId }.translatedText,
        )

        // retryCloudPause() retries ONLY flaggedItem (third block is not re-dispatched).
        pauseNextSecond = false
        controller.retryCloudPause()
        advanceUntilIdle()

        val resolvedState = controller.state.value
        assertNull(resolvedState.cloudPause)
        assertEquals(0, resolvedState.flaggedBlocks)
        assertEquals(3, resolvedState.passedBlocks)
        assertEquals(thirdBeforeRetry, translatedThirdCalls)
        assertEquals(1, session.retries.size)
        assertEquals("req-seg-1", session.retries.first().requestId)

        // Trigger pause again and verify discardCloudPause clears cleanly.
        pauseNextSecond = true
        controller.retranslateSegment(flaggedItem.blockId)
        advanceUntilIdle()
        assertNotNull(controller.state.value.cloudPause)
        controller.discardCloudPause()
        advanceUntilIdle()
        assertNull(controller.state.value.cloudPause)
        assertEquals(1, session.discards.size)
    }

    private fun buildEpubWithPreservedPre(): File {
        val file = File(tempFolder.root, "cloud_m5_${System.nanoTime()}.epub")
        ZipOutputStream(file.outputStream()).use { zos ->
            val mimetypeBytes = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)
            zos.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimetypeBytes.size.toLong()
                    compressedSize = mimetypeBytes.size.toLong()
                    crc = CRC32().apply { update(mimetypeBytes) }.value
                },
            )
            zos.write(mimetypeBytes)
            zos.closeEntry()

            writeDeflated(
                zos,
                "META-INF/container.xml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles><rootfile full-path="OEBPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/package.opf",
                """<?xml version="1.0" encoding="UTF-8"?>
                <package version="3.0" xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Cloud Retry Sample</dc:title><dc:language>en</dc:language></metadata>
                  <manifest><item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/></manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <body>
                    <p>First short block.</p>
                    <p>Second block stalls during decoding.</p>
                    <p>Third block fails initially.</p>
                    <pre>val preserved = true</pre>
                  </body>
                </html>""".trimIndent(),
            )
        }
        return file
    }

    private fun writeDeflated(zos: ZipOutputStream, path: String, content: String) {
        zos.putNextEntry(ZipEntry(path).apply { method = ZipEntry.DEFLATED })
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }
}
