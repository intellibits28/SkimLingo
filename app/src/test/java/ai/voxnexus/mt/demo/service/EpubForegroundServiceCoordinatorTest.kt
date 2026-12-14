package ai.voxnexus.mt.demo.service

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.persistence.BookJobStatus
import ai.voxnexus.mt.demo.persistence.InMemoryEpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.TranslationCacheKeys
import ai.voxnexus.mt.demo.translation.PartialTranslation
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TranslationProvider
import ai.voxnexus.mt.demo.translation.TranslationRequest
import ai.voxnexus.mt.demo.ui.DeviceHealthMonitor
import ai.voxnexus.mt.demo.ui.DeviceHealthSnapshot
import ai.voxnexus.mt.demo.ui.EpubPhase
import ai.voxnexus.mt.demo.ui.EpubSessionController
import ai.voxnexus.mt.demo.ui.LanguagePair
import ai.voxnexus.mt.demo.ui.ThermalLevel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

private class RecordingServiceHost(
    private val bridge: BookTranslationBridge = BookTranslationBridge(),
) : BookTranslationServiceHost {
    var startCount: Int = 0
    var finishCount: Int = 0
    val snapshots = mutableListOf<BookTranslationNotificationState>()

    override fun onTranslationStarted(snapshot: BookTranslationNotificationState) {
        startCount++
        snapshots += snapshot
        bridge.updateState(snapshot)
    }

    override fun onTranslationUpdated(snapshot: BookTranslationNotificationState) {
        snapshots += snapshot
        bridge.updateState(snapshot)
    }

    override fun onTranslationFinished() {
        finishCount++
        bridge.updateState(null)
    }
}

private class TestThermalMonitor(
    initial: DeviceHealthSnapshot = DeviceHealthSnapshot(ThermalLevel.NONE, 85, true),
) : DeviceHealthMonitor {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<DeviceHealthSnapshot> = _state.asStateFlow()

    fun setThermal(level: ThermalLevel) {
        _state.value = _state.value.copy(thermalLevel = level)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class EpubForegroundServiceCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun notificationFormatterFormatsAllStatusesAndEtas() {
        val initial = BookTranslationNotificationFormatter.format(null)
        assertTrue(initial.indeterminate)
        assertFalse(initial.showPauseAction)
        assertFalse(initial.showResumeAction)

        val translating = BookTranslationNotificationFormatter.format(
            BookTranslationNotificationState(
                bookTitle = "Frankenstein",
                chapterTitle = "Letter 1",
                completedBlocks = 4,
                totalBlocks = 10,
                status = BookTranslationRunStatus.TRANSLATING,
                estimatedRemainingMs = 65 * 60_000L,
            ),
        )
        assertEquals("Frankenstein", translating.title)
        assertEquals("Letter 1 - 4/10 blocks (40%) - ~1h 5m", translating.body)
        assertTrue(translating.showPauseAction)
        assertFalse(translating.showResumeAction)
        assertEquals(10, translating.progressMax)
        assertEquals(4, translating.progressCurrent)

        val pausedUser = BookTranslationNotificationFormatter.format(
            BookTranslationNotificationState(
                bookTitle = "Frankenstein",
                chapterTitle = "Letter 1",
                completedBlocks = 2,
                totalBlocks = 5,
                status = BookTranslationRunStatus.PAUSED_USER,
            ),
        )
        assertEquals("Paused - 2/5 blocks (40%)", pausedUser.body)
        assertFalse(pausedUser.showPauseAction)
        assertTrue(pausedUser.showResumeAction)

        val hot = BookTranslationNotificationFormatter.format(
            BookTranslationNotificationState(
                bookTitle = "Frankenstein",
                completedBlocks = 3,
                totalBlocks = 5,
                status = BookTranslationRunStatus.PAUSED_THERMAL,
                thermalCooledDown = false,
            ),
        )
        assertEquals("Paused to cool down - 3/5 blocks (60%)", hot.body)
        assertFalse(hot.showPauseAction)
        assertFalse(hot.showResumeAction)

        val cooling = BookTranslationNotificationFormatter.format(
            BookTranslationNotificationState(
                bookTitle = "Frankenstein",
                completedBlocks = 3,
                totalBlocks = 5,
                status = BookTranslationRunStatus.PAUSED_THERMAL,
                thermalCooldownRemainingMs = 14_200L,
                thermalCooledDown = true,
            ),
        )
        assertEquals("Cooled down, resuming in 15s - 3/5 blocks (60%)", cooling.body)
    }

    @Test
    fun bridgeDispatchesActionsOnlyToAttachedCallbacks() {
        val bridge = BookTranslationBridge()
        val calls = mutableListOf<String>()
        val cb1 = object : BookTranslationControlCallbacks {
            override fun onPauseRequested() { calls += "pause1" }
            override fun onResumeRequested() { calls += "resume1" }
            override fun onStopRequested() { calls += "stop1" }
        }
        val cb2 = object : BookTranslationControlCallbacks {
            override fun onPauseRequested() { calls += "pause2" }
            override fun onResumeRequested() { calls += "resume2" }
            override fun onStopRequested() { calls += "stop2" }
        }

        bridge.attachCallbacks(cb1)
        bridge.dispatchPause()
        bridge.attachCallbacks(cb2)
        // Detaching stale cb1 must not clear cb2
        bridge.detachCallbacks(cb1)
        bridge.dispatchResume()
        bridge.dispatchStop()
        assertEquals(listOf("pause1", "resume2", "stop2"), calls)
    }

    @Test
    fun userPauseResumeAndBridgeStopIntegrateWithControllerPersistenceAndEta() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bridge = BookTranslationBridge()
        val serviceHost = RecordingServiceHost(bridge)
        val store = InMemoryEpubPersistenceStore()
        val epubFile = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_fgs_pause"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )

        val provider = object : TranslationProvider {
            override val providerId: String = "fgs-fake"
            override val supportedLanguages: List<String> = listOf("en", "my")
            @Volatile var cancelled = false

            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                delay(500L)
                return if (cancelled) {
                    ProviderResult.Cancelled("", ProviderMetrics(wallMs = 5.0))
                } else {
                    ProviderResult.Completed("tr:${request.text}", truncated = false, metrics = ProviderMetrics(wallMs = 500.0))
                }
            }

            override fun cancel() {
                cancelled = true
            }
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = EpubTranslationPipeline(
                inputAdapter = EpubInputAdapter(),
                outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
            ),
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
            persistenceStore = store,
            serviceHost = serviceHost,
        )
        bridge.attachCallbacks(
            object : BookTranslationControlCallbacks {
                override fun onPauseRequested() = controller.pauseTranslation()
                override fun onResumeRequested() = controller.resumeTranslation()
                override fun onStopRequested() = controller.cancelCurrentOperation()
            },
        )

        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "fgs.epub") }
        advanceUntilIdle()

        controller.translateOrStop()
        runCurrent()
        assertEquals(1, serviceHost.startCount)
        assertEquals("Chapter 1", bridge.state.value?.chapterTitle)

        // Pause after block 0 completes
        bridge.dispatchPause()
        advanceTimeBy(500L)
        runCurrent()

        assertEquals(EpubPhase.PAUSED_USER, controller.state.value.phase)
        assertEquals(1, controller.state.value.completedBlocks)
        assertEquals(500L, controller.state.value.averageBlockMs)
        assertEquals(BookTranslationRunStatus.PAUSED_USER, bridge.state.value?.status)
        assertEquals(BookJobStatus.PAUSED_USER, findJobByDisplayName(store, "fgs.epub")?.status)

        // Remain paused for 4s, then resume; pause time must not inflate ETA
        advanceTimeBy(4_000L)
        runCurrent()
        assertEquals(EpubPhase.PAUSED_USER, controller.state.value.phase)

        bridge.dispatchResume()
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(EpubPhase.TRANSLATING, controller.state.value.phase)
        assertEquals(2, controller.state.value.completedBlocks)
        assertEquals(500L, controller.state.value.averageBlockMs)
        assertEquals(500L, controller.state.value.estimatedRemainingMs)

        advanceUntilIdle()
        assertEquals(EpubPhase.TRANSLATED, controller.state.value.phase)
        assertEquals(3, controller.state.value.completedBlocks)
        assertEquals(1, serviceHost.finishCount)
        assertNull(bridge.state.value)
        assertEquals(BookJobStatus.COMPLETED, findJobByDisplayName(store, "fgs.epub")?.status)
    }

    @Test
    fun stopDuringUserPauseEndsImmediatelyAndKeepsPersistedProgress() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bridge = BookTranslationBridge()
        val serviceHost = RecordingServiceHost(bridge)
        val store = InMemoryEpubPersistenceStore()
        val epubFile = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_fgs_stop"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )

        val provider = object : TranslationProvider {
            override val providerId: String = "fgs-stop"
            override val supportedLanguages: List<String> = listOf("en", "my")
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                delay(300L)
                return ProviderResult.Completed("tr:${request.text}", truncated = false, metrics = ProviderMetrics(wallMs = 300.0))
            }
            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            clockMs = { testScheduler.currentTime },
            persistenceStore = store,
            serviceHost = serviceHost,
        )
        bridge.attachCallbacks(
            object : BookTranslationControlCallbacks {
                override fun onPauseRequested() = controller.pauseTranslation()
                override fun onResumeRequested() = controller.resumeTranslation()
                override fun onStopRequested() = controller.stopTranslation()
            },
        )

        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "stop_pause.epub") }
        advanceUntilIdle()

        controller.translateOrStop()
        runCurrent()
        bridge.dispatchPause()
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(EpubPhase.PAUSED_USER, controller.state.value.phase)
        assertEquals(1, controller.state.value.completedBlocks)

        bridge.dispatchStop()
        advanceUntilIdle()

        assertEquals(EpubPhase.TRANSLATED, controller.state.value.phase)
        assertTrue(controller.state.value.stopped)
        assertEquals(1, controller.state.value.completedBlocks)
        assertTrue(controller.state.value.canExport)
        assertEquals(1, serviceHost.finishCount)
        assertNull(bridge.state.value)
        assertEquals(BookJobStatus.STOPPED, findJobByDisplayName(store, "stop_pause.epub")?.status)
    }

    @Test
    fun thermalPausePublishesThermalStateAndCountdownToServiceHost() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bridge = BookTranslationBridge()
        val serviceHost = RecordingServiceHost(bridge)
        val monitor = TestThermalMonitor(DeviceHealthSnapshot(ThermalLevel.NONE, 85, true))
        val epubFile = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_fgs_thermal"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )

        val provider = object : TranslationProvider {
            override val providerId: String = "fgs-thermal"
            override val supportedLanguages: List<String> = listOf("en", "my")
            var count = 0
            override suspend fun translate(
                request: TranslationRequest,
                onPartial: (PartialTranslation) -> Unit,
            ): ProviderResult {
                delay(200L)
                if (count == 0) monitor.setThermal(ThermalLevel.SEVERE)
                count++
                return ProviderResult.Completed("tr:${request.text}", truncated = false, metrics = ProviderMetrics(wallMs = 200.0))
            }
            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { SequentialDocumentTranslator(provider) },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            deviceMonitor = monitor,
            clockMs = { testScheduler.currentTime },
            thermalCooldownMs = 2_000L,
            thermalTickMs = 1_000L,
            serviceHost = serviceHost,
        )

        controller.importBook { _, _ -> importer.importStream(epubFile::inputStream, "thermal.epub") }
        advanceUntilIdle()

        controller.translateOrStop()
        advanceTimeBy(200L)
        runCurrent()

        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)
        assertEquals(BookTranslationRunStatus.PAUSED_THERMAL, bridge.state.value?.status)
        assertFalse(bridge.state.value?.thermalCooledDown ?: true)

        monitor.setThermal(ThermalLevel.MODERATE)
        runCurrent()
        assertEquals(BookTranslationRunStatus.PAUSED_THERMAL, bridge.state.value?.status)
        assertTrue(bridge.state.value?.thermalCooledDown ?: false)
        assertEquals(2_000L, bridge.state.value?.thermalCooldownRemainingMs)

        advanceUntilIdle()
        assertEquals(EpubPhase.TRANSLATED, controller.state.value.phase)
        assertEquals(3, controller.state.value.completedBlocks)
        assertNull(bridge.state.value)
        assertEquals(1, serviceHost.finishCount)
    }

    private suspend fun findJobByDisplayName(
        store: InMemoryEpubPersistenceStore,
        displayName: String,
    ): ai.voxnexus.mt.demo.persistence.BookJobRecord? {
        for (sourceCopy in tempFolder.root.walkTopDown()) {
            if (!sourceCopy.isFile || sourceCopy.name != "source.epub") continue
            val d = java.security.MessageDigest.getInstance("SHA-256").digest(sourceCopy.readBytes())
            val s = d.joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }
            val job = store.loadJob(TranslationCacheKeys.jobId(s, "en", "my"))
            if (job != null && job.displayName == displayName) return job
        }
        return null
    }

    private fun buildThreeBlockEpub(): File {
        val file = File(tempFolder.root, "fgs_${System.nanoTime()}.epub")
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
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Frankenstein</dc:title><dc:language>en</dc:language></metadata>
                  <manifest>
                    <item id="c1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine><itemref idref="c1"/></spine>
                </package>""".trimIndent(),
            )
            writeDeflated(
                zos,
                "OEBPS/ch1.xhtml",
                """<?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Chapter 1</h1><p>One.</p><p>Two.</p></body></html>""".trimIndent(),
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
