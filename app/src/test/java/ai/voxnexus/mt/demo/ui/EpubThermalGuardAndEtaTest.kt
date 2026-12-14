package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.ProviderMetrics
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubInputAdapter
import ai.voxnexus.mt.demo.epub.EpubOutputAdapter
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubWorkspaceImporter
import ai.voxnexus.mt.demo.translation.BlockProgress
import ai.voxnexus.mt.demo.translation.BlockRecordSink
import ai.voxnexus.mt.demo.translation.DocumentTranslationOptions
import ai.voxnexus.mt.demo.translation.DocumentTranslationResult
import ai.voxnexus.mt.demo.translation.DocumentTranslator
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

private class FakeDeviceHealthMonitor(
    initial: DeviceHealthSnapshot = DeviceHealthSnapshot(ThermalLevel.NONE, 85, true),
) : DeviceHealthMonitor {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<DeviceHealthSnapshot> = _state.asStateFlow()

    fun update(snapshot: DeviceHealthSnapshot) {
        _state.value = snapshot
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class EpubThermalGuardAndEtaTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun thermalStatusMappingAndPauseThresholdMatchPolicy() {
        assertEquals(ThermalLevel.UNAVAILABLE, EpubThermalPolicy.mapAndroidThermalStatus(-1))
        assertEquals(ThermalLevel.NONE, EpubThermalPolicy.mapAndroidThermalStatus(0))
        assertEquals(ThermalLevel.LIGHT, EpubThermalPolicy.mapAndroidThermalStatus(1))
        assertEquals(ThermalLevel.MODERATE, EpubThermalPolicy.mapAndroidThermalStatus(2))
        assertEquals(ThermalLevel.SEVERE, EpubThermalPolicy.mapAndroidThermalStatus(3))
        assertEquals(ThermalLevel.CRITICAL, EpubThermalPolicy.mapAndroidThermalStatus(4))
        assertEquals(ThermalLevel.EMERGENCY, EpubThermalPolicy.mapAndroidThermalStatus(5))
        assertEquals(ThermalLevel.SHUTDOWN, EpubThermalPolicy.mapAndroidThermalStatus(6))

        assertTrue(ThermalLevel.UNAVAILABLE.isCooledDown)
        assertTrue(ThermalLevel.NONE.isCooledDown)
        assertTrue(ThermalLevel.LIGHT.isCooledDown)
        assertTrue(ThermalLevel.MODERATE.isCooledDown)
        assertTrue(ThermalLevel.SEVERE.requiresPause)
        assertTrue(ThermalLevel.CRITICAL.requiresPause)
        assertTrue(ThermalLevel.EMERGENCY.requiresPause)
        assertTrue(ThermalLevel.SHUTDOWN.requiresPause)
    }

    @Test
    fun batteryAdvisoryDetectsLowBatteryAndUnpluggedLongRunsOnlyWhenNotCharging() {
        assertNull(
            EpubThermalPolicy.evaluateBatteryAdvisory(
                DeviceHealthSnapshot(ThermalLevel.NONE, batteryPercent = 5, isCharging = true),
                remainingBlocks = 500,
                estimatedDurationMs = 600_000L,
            ),
        )
        assertNull(
            EpubThermalPolicy.evaluateBatteryAdvisory(
                DeviceHealthSnapshot(ThermalLevel.NONE, batteryPercent = 10, isCharging = false),
                remainingBlocks = 0,
            ),
        )

        val lowBattery = EpubThermalPolicy.evaluateBatteryAdvisory(
            DeviceHealthSnapshot(ThermalLevel.NONE, batteryPercent = 20, isCharging = false),
            remainingBlocks = 12,
            estimatedDurationMs = 24_000L,
        )
        assertNotNull(lowBattery)
        assertEquals(BatteryAdvisoryKind.LOW_BATTERY, lowBattery?.kind)
        assertEquals(20, lowBattery?.batteryPercent)
        assertEquals(12, lowBattery?.remainingBlocks)

        val longRun = EpubThermalPolicy.evaluateBatteryAdvisory(
            DeviceHealthSnapshot(ThermalLevel.NONE, batteryPercent = 68, isCharging = false),
            remainingBlocks = 150,
            estimatedDurationMs = 300_000L,
        )
        assertNotNull(longRun)
        assertEquals(BatteryAdvisoryKind.UNPLUGGED_LONG_RUN, longRun?.kind)

        assertNull(
            EpubThermalPolicy.evaluateBatteryAdvisory(
                DeviceHealthSnapshot(ThermalLevel.NONE, batteryPercent = 68, isCharging = false),
                remainingBlocks = 25,
            ),
        )
    }

    @Test
    fun etaEstimatorMaintainsRollingWindowAndIgnoresNonPositiveSamples() {
        val estimator = EpubEtaEstimator(windowSize = 3)
        assertNull(estimator.averageBlockMs)
        assertNull(estimator.estimateRemainingMs(5))

        estimator.recordBlockDurationMs(0L)
        estimator.recordBlockDurationMs(-50L)
        assertEquals(0, estimator.sampleCount)

        estimator.recordBlockDurationMs(1_000L)
        estimator.recordBlockDurationMs(2_000L)
        estimator.recordBlockDurationMs(3_000L)
        assertEquals(3, estimator.sampleCount)
        assertEquals(2_000L, estimator.averageBlockMs)
        assertEquals(8_000L, estimator.estimateRemainingMs(4))

        estimator.recordBlockDurationMs(4_000L)
        assertEquals(3, estimator.sampleCount)
        assertEquals(3_000L, estimator.averageBlockMs)
        assertEquals(6_000L, estimator.estimateRemainingMs(2))

        estimator.reset()
        assertEquals(0, estimator.sampleCount)
        assertNull(estimator.averageBlockMs)
    }

    @Test
    fun midTranslationThermalPauseWaitsCooldownResumesAndExcludesPauseFromEta() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceEpub = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_pause"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val monitor = FakeDeviceHealthMonitor(
            DeviceHealthSnapshot(ThermalLevel.NONE, batteryPercent = 80, isCharging = true),
        )

        val translatedBlockOrder = mutableListOf<Int>()
        val translator = object : DocumentTranslator {
            override suspend fun translate(
                document: TranslationDocument,
                pair: DocumentLanguagePair,
                options: DocumentTranslationOptions,
                onProgress: (BlockProgress) -> Unit,
                onPartialText: (BlockId, String) -> Unit,
                onRecord: BlockRecordSink,
            ): DocumentTranslationResult {
                val records = mutableListOf<TranslationRecord>()
                for ((idx, b) in document.blocks.withIndex()) {
                    delay(1_000L)
                    translatedBlockOrder += idx
                    if (idx == 0) {
                        monitor.update(DeviceHealthSnapshot(ThermalLevel.SEVERE, batteryPercent = 80, isCharging = true))
                    }
                    val rec = TranslationRecord(
                        documentId = document.id,
                        blockId = b.id,
                        sourceRevision = document.sourceRevision,
                        sourceHash = b.sourceHash,
                        pair = pair,
                        status = BlockStatus.COMPLETED,
                        translatedText = "tr:${b.sourceText}",
                    )
                    records += rec
                    onRecord.onRecord(rec)
                }
                return DocumentTranslationResult(
                    documentId = document.id,
                    sourceRevision = document.sourceRevision,
                    pair = pair,
                    records = records,
                    cancelled = false,
                    truncated = false,
                    aggregateMetrics = ProviderMetrics(wallMs = 3_000.0),
                )
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pipeline = EpubTranslationPipeline(
                inputAdapter = EpubInputAdapter(),
                outputAdapter = EpubOutputAdapter(freeSpaceProvider = { 512L * 1024L * 1024L }),
            ),
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { translator },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            deviceMonitor = monitor,
            clockMs = { testScheduler.currentTime },
            thermalCooldownMs = 3_000L,
            thermalTickMs = 1_000L,
        )

        val observer = controller.observeDeviceHealth()
        controller.importBook { _, _ -> importer.importStream(sourceEpub::inputStream, "pause.epub") }
        advanceUntilIdle()

        controller.translateOrStop()
        advanceTimeBy(1_000L)
        runCurrent()

        val paused = controller.state.value
        assertEquals(EpubPhase.PAUSED_THERMAL, paused.phase)
        assertTrue(paused.busy)
        assertTrue(paused.isTranslatingActive)
        assertEquals(1, paused.thermalPauseCount)
        assertEquals(1, paused.completedBlocks)
        assertNull(paused.thermalCooldownRemainingMs)
        assertEquals(1_000L, paused.averageBlockMs)
        assertEquals(2_000L, paused.estimatedRemainingMs)
        assertEquals(listOf(0), translatedBlockOrder)

        // Remains paused while still SEVERE
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)
        assertEquals(listOf(0), translatedBlockOrder)

        // Drops to MODERATE -> starts 3s cooldown countdown
        monitor.update(DeviceHealthSnapshot(ThermalLevel.MODERATE, batteryPercent = 79, isCharging = true))
        runCurrent()
        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)
        assertEquals(3_000L, controller.state.value.thermalCooldownRemainingMs)

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)
        assertEquals(1_000L, controller.state.value.thermalCooldownRemainingMs)
        assertEquals(listOf(0), translatedBlockOrder)

        // Cooldown completes -> block 1 runs for 1,000ms without including the 8,000ms thermal pause
        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(EpubPhase.TRANSLATING, controller.state.value.phase)
        assertEquals(2, controller.state.value.completedBlocks)
        assertEquals(1_000L, controller.state.value.averageBlockMs)
        assertEquals(1_000L, controller.state.value.estimatedRemainingMs)

        advanceUntilIdle()
        val done = controller.state.value
        assertEquals(EpubPhase.TRANSLATED, done.phase)
        assertFalse(done.busy)
        assertEquals(3, done.completedBlocks)
        assertEquals(1, done.thermalPauseCount)
        assertNull(done.thermalCooldownRemainingMs)
        assertNull(done.estimatedRemainingMs)
        assertEquals(listOf(0, 1, 2), translatedBlockOrder)
        observer.cancel()
    }

    @Test
    fun thermalSpikeDuringCooldownResetsCooldownWindow() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceEpub = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_reheat"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val monitor = FakeDeviceHealthMonitor(DeviceHealthSnapshot(ThermalLevel.NONE, 90, true))

        val translator = object : DocumentTranslator {
            override suspend fun translate(
                document: TranslationDocument,
                pair: DocumentLanguagePair,
                options: DocumentTranslationOptions,
                onProgress: (BlockProgress) -> Unit,
                onPartialText: (BlockId, String) -> Unit,
                onRecord: BlockRecordSink,
            ): DocumentTranslationResult {
                val records = mutableListOf<TranslationRecord>()
                for ((idx, b) in document.blocks.withIndex()) {
                    delay(500L)
                    if (idx == 0) monitor.update(DeviceHealthSnapshot(ThermalLevel.SEVERE, 90, true))
                    val rec = TranslationRecord(
                        document.id,
                        b.id,
                        document.sourceRevision,
                        b.sourceHash,
                        pair,
                        BlockStatus.COMPLETED,
                        translatedText = "tr:${b.sourceText}",
                    )
                    records += rec
                    onRecord.onRecord(rec)
                }
                return DocumentTranslationResult(
                    document.id,
                    document.sourceRevision,
                    pair,
                    records,
                    cancelled = false,
                    truncated = false,
                    aggregateMetrics = ProviderMetrics(wallMs = 1500.0),
                )
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { translator },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            deviceMonitor = monitor,
            clockMs = { testScheduler.currentTime },
            thermalCooldownMs = 3_000L,
            thermalTickMs = 1_000L,
        )

        controller.importBook { _, _ -> importer.importStream(sourceEpub::inputStream, "reheat.epub") }
        advanceUntilIdle()

        controller.translateOrStop()
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)

        monitor.update(DeviceHealthSnapshot(ThermalLevel.LIGHT, 90, true))
        runCurrent()
        assertEquals(3_000L, controller.state.value.thermalCooldownRemainingMs)

        // Spike back to CRITICAL after 1s -> pauses without cooldown timer
        advanceTimeBy(1_000L)
        runCurrent()
        monitor.update(DeviceHealthSnapshot(ThermalLevel.CRITICAL, 90, true))
        runCurrent()
        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)
        assertNull(controller.state.value.thermalCooldownRemainingMs)

        // Cools again -> full 3s cooldown resets cleanly
        monitor.update(DeviceHealthSnapshot(ThermalLevel.NONE, 90, true))
        runCurrent()
        assertEquals(3_000L, controller.state.value.thermalCooldownRemainingMs)

        advanceUntilIdle()
        assertEquals(EpubPhase.TRANSLATED, controller.state.value.phase)
        assertEquals(3, controller.state.value.completedBlocks)
    }

    @Test
    fun manualStopDuringThermalPauseCancelsCleanlyAndRetainsCompletedBlocks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceEpub = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_stop_thermal"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val monitor = FakeDeviceHealthMonitor(DeviceHealthSnapshot(ThermalLevel.NONE, 75, true))
        var cancelRequested = false

        val translator = object : DocumentTranslator {
            override suspend fun translate(
                document: TranslationDocument,
                pair: DocumentLanguagePair,
                options: DocumentTranslationOptions,
                onProgress: (BlockProgress) -> Unit,
                onPartialText: (BlockId, String) -> Unit,
                onRecord: BlockRecordSink,
            ): DocumentTranslationResult {
                val records = mutableListOf<TranslationRecord>()
                for ((idx, b) in document.blocks.withIndex()) {
                    if (cancelRequested) {
                        records += TranslationRecord(
                            document.id,
                            b.id,
                            document.sourceRevision,
                            b.sourceHash,
                            pair,
                            BlockStatus.CANCELLED,
                        )
                        continue
                    }
                    delay(500L)
                    if (idx == 0) monitor.update(DeviceHealthSnapshot(ThermalLevel.SEVERE, 75, true))
                    val rec = TranslationRecord(
                        document.id,
                        b.id,
                        document.sourceRevision,
                        b.sourceHash,
                        pair,
                        BlockStatus.COMPLETED,
                        translatedText = "tr:${b.sourceText}",
                    )
                    records += rec
                    onRecord.onRecord(rec)
                }
                return DocumentTranslationResult(
                    document.id,
                    document.sourceRevision,
                    pair,
                    records,
                    cancelled = cancelRequested,
                    truncated = false,
                    aggregateMetrics = ProviderMetrics(wallMs = 500.0),
                )
            }

            override fun cancel() {
                cancelRequested = true
            }
        }

        val controller = EpubSessionController(
            scope = this,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { translator },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            deviceMonitor = monitor,
            clockMs = { testScheduler.currentTime },
            thermalCooldownMs = 3_000L,
            thermalTickMs = 1_000L,
        )

        controller.importBook { _, _ -> importer.importStream(sourceEpub::inputStream, "stop_t.epub") }
        advanceUntilIdle()

        controller.translateOrStop()
        advanceTimeBy(500L)
        runCurrent()
        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)

        controller.translateOrStop()
        advanceUntilIdle()

        val afterStop = controller.state.value
        assertEquals(EpubPhase.TRANSLATED, afterStop.phase)
        assertTrue(afterStop.stopped)
        assertEquals(1, afterStop.completedBlocks)
        assertTrue(afterStop.canExport)
        assertNull(afterStop.thermalCooldownRemainingMs)
    }

    @Test
    fun preStartThermalOverheatWaitsBeforeFirstBlockAndBatteryAdvisoryReactsLive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceEpub = buildThreeBlockEpub()
        val importer = EpubWorkspaceImporter(
            workspaceRoot = File(tempFolder.root, "ws_prestart"),
            freeSpaceProvider = { 512L * 1024L * 1024L },
        )
        val monitor = FakeDeviceHealthMonitor(
            DeviceHealthSnapshot(ThermalLevel.SEVERE, batteryPercent = 15, isCharging = false),
        )

        var startedBlocks = 0
        val translator = object : DocumentTranslator {
            override suspend fun translate(
                document: TranslationDocument,
                pair: DocumentLanguagePair,
                options: DocumentTranslationOptions,
                onProgress: (BlockProgress) -> Unit,
                onPartialText: (BlockId, String) -> Unit,
                onRecord: BlockRecordSink,
            ): DocumentTranslationResult {
                val records = mutableListOf<TranslationRecord>()
                for (b in document.blocks) {
                    startedBlocks++
                    val rec = TranslationRecord(
                        document.id,
                        b.id,
                        document.sourceRevision,
                        b.sourceHash,
                        pair,
                        BlockStatus.COMPLETED,
                        translatedText = "tr:${b.sourceText}",
                    )
                    records += rec
                    onRecord.onRecord(rec)
                }
                return DocumentTranslationResult(
                    document.id,
                    document.sourceRevision,
                    pair,
                    records,
                    cancelled = false,
                    truncated = false,
                    aggregateMetrics = ProviderMetrics(wallMs = 10.0),
                )
            }

            override fun cancel() {}
        }

        val controller = EpubSessionController(
            scope = this,
            pairProvider = { LanguagePair("en", "my") },
            translatorFactory = { translator },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher,
            deviceMonitor = monitor,
            clockMs = { testScheduler.currentTime },
            thermalCooldownMs = 2_000L,
            thermalTickMs = 1_000L,
        )

        val observer = controller.observeDeviceHealth()
        controller.importBook { _, _ -> importer.importStream(sourceEpub::inputStream, "pre.epub") }
        advanceUntilIdle()

        assertEquals(BatteryAdvisoryKind.LOW_BATTERY, controller.state.value.batteryAdvisory?.kind)

        controller.translateOrStop()
        runCurrent()
        assertEquals(EpubPhase.PAUSED_THERMAL, controller.state.value.phase)
        assertEquals(0, startedBlocks)

        // Plug in charger and cool down
        monitor.update(DeviceHealthSnapshot(ThermalLevel.NONE, batteryPercent = 15, isCharging = true))
        runCurrent()
        assertNull(controller.state.value.batteryAdvisory)

        advanceUntilIdle()
        assertEquals(EpubPhase.TRANSLATED, controller.state.value.phase)
        assertEquals(3, startedBlocks)
        assertEquals(3, controller.state.value.completedBlocks)
        observer.cancel()
    }

    private fun buildThreeBlockEpub(): File {
        val file = File(tempFolder.root, "th_${System.nanoTime()}.epub")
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
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Thermal Book</dc:title><dc:language>en</dc:language></metadata>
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
                <html xmlns="http://www.w3.org/1999/xhtml"><body><h1>Title</h1><p>One.</p><p>Two.</p></body></html>""".trimIndent(),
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
