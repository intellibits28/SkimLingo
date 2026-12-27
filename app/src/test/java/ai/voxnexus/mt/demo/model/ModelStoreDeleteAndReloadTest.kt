package ai.voxnexus.mt.demo.model

import ai.voxnexus.mt.demo.engine.EngineRepository
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.engine.NativeResult
import ai.voxnexus.mt.demo.engine.PartialListener
import ai.voxnexus.mt.demo.engine.TranslationBackend
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelStoreDeleteAndReloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deleteImportedRemovesOnlyImportedArtifactsAndPreservesBundledFiles() {
        val dir = tempFolder.newFolder("models")
        val importedGguf = File(dir, ImportedModelFiles.IMPORTED).apply { writeText("gguf-bytes") }
        val importedJson = File(dir, ImportedModelFiles.IMPORTED_INFO).apply { writeText("""{"name":"user.gguf"}""") }
        val importedTmp = File(dir, ImportedModelFiles.IMPORTED_TMP).apply { writeText("partial") }
        val importedInfoTmp = File(dir, ImportedModelFiles.IMPORTED_INFO_TMP).apply { writeText("partial-json") }
        val bundledGguf = File(dir, "voxnexus-mt.gguf").apply { writeText("bundled") }
        val bundledSha = File(dir, "voxnexus-mt.gguf.sha256").apply { writeText("abc") }

        assertTrue(ImportedModelFiles.hasImported(dir))
        assertTrue(ImportedModelFiles.deleteImported(dir))
        assertFalse(ImportedModelFiles.hasImported(dir))
        assertFalse(importedGguf.exists())
        assertFalse(importedJson.exists())
        assertFalse(importedTmp.exists())
        assertFalse(importedInfoTmp.exists())
        assertTrue(bundledGguf.exists())
        assertTrue(bundledSha.exists())
    }

    @Test
    fun writeImportedInfoAtomicallyReplacesMetadataWithoutLeavingTmp() {
        val dir = tempFolder.newFolder("models-atomic")
        val oldJson = File(dir, ImportedModelFiles.IMPORTED_INFO).apply { writeText("""{"name":"old.gguf"}""") }

        ImportedModelFiles.writeImportedInfoAtomically(dir, """{"name":"new.gguf","size":123}""")

        assertEquals("""{"name":"new.gguf","size":123}""", oldJson.readText())
        assertFalse(File(dir, ImportedModelFiles.IMPORTED_INFO_TMP).exists())
    }

    @Test
    fun deleteImportedModelClosesActiveImportedTranslatorBeforeUnlinkAndTransitionsLiveToNoModel() = runBlocking {
        val events = mutableListOf<String>()
        var importedPresent = true
        val port = FakeModelStorePort(
            onHasImported = { importedPresent },
            onPrepare = {
                events += "prepare"
                if (importedPresent) {
                    PreparedModel(
                        file = File(tempFolder.root, "imported.gguf"),
                        name = "imported.gguf",
                        sizeBytes = 64L shl 20,
                        source = PreparedModel.Source.IMPORTED,
                        copyMs = 0L,
                    )
                } else {
                    throw ModelException(ModelException.Kind.NO_MODEL)
                }
            },
            onDeleteImported = {
                events += "deleteImported"
                importedPresent = false
                true
            },
        )
        val repo = createRepo(port, FakeBackendOpener(events))

        repo.startNow()
        assertTrue(repo.state.value is ModelState.Ready)
        assertTrue(repo.hasImportedModel.value)

        repo.deleteImportedModelNow()

        assertEquals(ModelState.NoModel, repo.state.value)
        assertFalse(repo.hasImportedModel.value)
        assertEquals(listOf("prepare", "open", "translate", "cancel", "close", "deleteImported", "prepare"), events)
    }

    @Test
    fun deleteImportedModelFallsBackLiveToBundledModelWhenAvailable() = runBlocking {
        val events = mutableListOf<String>()
        var importedPresent = true
        val port = FakeModelStorePort(
            onHasImported = { importedPresent },
            onPrepare = {
                events += "prepare"
                if (importedPresent) {
                    PreparedModel(
                        file = File(tempFolder.root, "imported.gguf"),
                        name = "user-imported.gguf",
                        sizeBytes = 64L shl 20,
                        source = PreparedModel.Source.IMPORTED,
                        copyMs = 0L,
                    )
                } else {
                    PreparedModel(
                        file = File(tempFolder.root, "bundled.gguf"),
                        name = "VoxNexus-MT-0.6B-Q4_0.gguf",
                        sizeBytes = 32L shl 20,
                        source = PreparedModel.Source.BUNDLED,
                        copyMs = 0L,
                    )
                }
            },
            onDeleteImported = {
                events += "deleteImported"
                importedPresent = false
                true
            },
        )
        val repo = createRepo(port, FakeBackendOpener(events))

        repo.startNow()
        val initialReady = repo.state.value as ModelState.Ready
        assertEquals(PreparedModel.Source.IMPORTED, initialReady.info.modelSource)

        repo.deleteImportedModelNow()

        val fallbackReady = repo.state.value as ModelState.Ready
        assertEquals(PreparedModel.Source.BUNDLED, fallbackReady.info.modelSource)
        assertEquals("VoxNexus-MT-0.6B-Q4_0.gguf", fallbackReady.info.modelName)
        assertFalse(repo.hasImportedModel.value)
    }

    @Test
    fun deleteImportedModelRecoversFromFailedStateToNoModel() = runBlocking {
        val events = mutableListOf<String>()
        var importedPresent = true
        var failPrepare = true
        val port = FakeModelStorePort(
            onHasImported = { importedPresent },
            onPrepare = {
                if (failPrepare) throw ModelException(ModelException.Kind.DAMAGED)
                throw ModelException(ModelException.Kind.NO_MODEL)
            },
            onDeleteImported = {
                events += "deleteImported"
                importedPresent = false
                failPrepare = false
                true
            },
        )
        val repo = createRepo(port, FakeBackendOpener(events))

        repo.startNow()
        assertTrue(repo.state.value is ModelState.Failed)
        assertTrue(repo.hasImportedModel.value)

        repo.deleteImportedModelNow()

        assertEquals(ModelState.NoModel, repo.state.value)
        assertFalse(repo.hasImportedModel.value)
        assertEquals(listOf("deleteImported"), events)
    }

    @Test
    fun deleteImportedModelPreservesActivePushedTranslator() = runBlocking {
        val events = mutableListOf<String>()
        var importedPresent = true
        val port = FakeModelStorePort(
            onHasImported = { importedPresent },
            onPrepare = {
                PreparedModel(
                    file = File(tempFolder.root, "pushed.gguf"),
                    name = "model.gguf",
                    sizeBytes = 64L shl 20,
                    source = PreparedModel.Source.PUSHED,
                    copyMs = 0L,
                )
            },
            onDeleteImported = {
                events += "deleteImported"
                importedPresent = false
                true
            },
        )
        val repo = createRepo(port, FakeBackendOpener(events))

        repo.startNow()
        assertTrue(repo.state.value is ModelState.Ready)
        assertTrue(repo.hasImportedModel.value)

        repo.deleteImportedModelNow()

        val ready = repo.state.value as ModelState.Ready
        assertEquals(PreparedModel.Source.PUSHED, ready.info.modelSource)
        assertFalse(repo.hasImportedModel.value)
        assertFalse("close" in events)
        assertTrue("deleteImported" in events)
    }

    @Test
    fun importFromNoModelTransitionsLiveToReadyAndUpdatesHasImportedFlag() = runBlocking {
        val events = mutableListOf<String>()
        var importedPresent = false
        val port = FakeModelStorePort(
            onHasImported = { importedPresent },
            onPrepare = { throw ModelException(ModelException.Kind.NO_MODEL) },
            onDeleteImported = {
                importedPresent = false
                true
            },
        )
        val repo = createRepo(port, FakeBackendOpener(events))

        repo.startNow()
        assertEquals(ModelState.NoModel, repo.state.value)
        assertFalse(repo.hasImportedModel.value)

        repo.importWith {
            importedPresent = true
            PreparedModel(
                file = File(tempFolder.root, "imported.gguf"),
                name = "custom-imported.gguf",
                sizeBytes = 128L shl 20,
                source = PreparedModel.Source.IMPORTED,
                copyMs = 15L,
            )
        }

        val ready = repo.state.value as ModelState.Ready
        assertEquals("custom-imported.gguf", ready.info.modelName)
        assertEquals(PreparedModel.Source.IMPORTED, ready.info.modelSource)
        assertTrue(repo.hasImportedModel.value)
    }

    @Test
    fun failedReplacementImportKeepsPreviousReadyModelAndEmitsImportError() = runBlocking {
        val events = mutableListOf<String>()
        var importedPresent = true
        val port = FakeModelStorePort(
            onHasImported = { importedPresent },
            onPrepare = {
                PreparedModel(
                    file = File(tempFolder.root, "imported.gguf"),
                    name = "existing.gguf",
                    sizeBytes = 64L shl 20,
                    source = PreparedModel.Source.IMPORTED,
                    copyMs = 0L,
                )
            },
            onDeleteImported = {
                importedPresent = false
                true
            },
        )
        val repo = createRepo(port, FakeBackendOpener(events))

        repo.startNow()
        val firstReady = repo.state.value as ModelState.Ready
        val errorDeferred = async(start = CoroutineStart.UNDISPATCHED) { repo.importErrors.first() }

        repo.importWith {
            throw ModelException(ModelException.Kind.NOT_GGUF)
        }

        val emitted = withTimeout(5_000L) { errorDeferred.await() }
        assertTrue(emitted is ModelException)
        assertEquals(ModelException.Kind.NOT_GGUF, (emitted as ModelException).kind)
        assertEquals(firstReady, repo.state.value)
        assertTrue(repo.hasImportedModel.value)
        assertFalse("close" in events)
    }

    private fun createRepo(
        port: FakeModelStorePort,
        opener: FakeBackendOpener,
    ): EngineRepository = EngineRepository(
        store = port,
        backendOpener = opener,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        engineDispatcher = Dispatchers.Unconfined,
        clockMs = { 100L },
        logInfo = {},
        logWarn = { _, _ -> },
        logError = { _, _ -> },
    )

    private class FakeModelStorePort(
        private val onHasImported: () -> Boolean,
        private val onPrepare: suspend ((Float) -> Unit) -> PreparedModel,
        private val onDeleteImported: suspend () -> Boolean,
    ) : ai.voxnexus.mt.demo.engine.ModelStorePort {
        override suspend fun prepare(onProgress: (Float) -> Unit): PreparedModel = onPrepare(onProgress)
        override suspend fun import(uri: Uri, onProgress: (Float) -> Unit): PreparedModel =
            throw UnsupportedOperationException("Use importWith in pure-JVM tests")
        override fun hasImportedModel(): Boolean = onHasImported()
        override suspend fun deleteImported(): Boolean = onDeleteImported()
    }

    private class FakeBackendOpener(private val events: MutableList<String>) : ai.voxnexus.mt.demo.engine.BackendOpener {
        override val engineVersion: String = "0.1.0-test"
        override val cpuVariant: String = "armv8"

        override fun open(modelPath: String): TranslationBackend {
            events += "open"
            return object : TranslationBackend {
                override val languages = listOf("en", "my")
                override fun translate(
                    text: String,
                    source: String,
                    target: String,
                    listener: PartialListener?,
                ): NativeResult {
                    events += "translate"
                    return NativeResult(
                        text = "ok",
                        nInputTokens = 2,
                        nOutputTokens = 1,
                        truncated = false,
                        cancelled = false,
                        encodeMs = 1.0,
                        firstTokenMs = 1.0,
                        decodeMs = 1.0,
                        totalMs = 3.0,
                    )
                }

                override fun cancel() {
                    events += "cancel"
                }

                override fun close() {
                    events += "close"
                }
            }
        }
    }
}
