package ai.voxnexus.mt.demo.engine

import ai.voxnexus.mt.demo.model.ModelException
import ai.voxnexus.mt.demo.model.ModelStore
import ai.voxnexus.mt.demo.model.PreparedModel
import ai.voxnexus.mt.demo.translation.TranslationProvider
import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** What the About page shows about the loaded model and engine. */
data class EngineInfo(
    val modelName: String,
    val modelBytes: Long,
    val modelSource: PreparedModel.Source,
    val engineVersion: String,
    val cpuVariant: String,
    val languages: List<String>,
    val copyMs: Long,
    val initMs: Long,
)

sealed interface ModelState {
    /** Copying the bundled model out of the APK, [progress] in 0..1. */
    data class Preparing(val progress: Float) : ModelState
    /** Copying a model the user picked, [progress] in 0..1. */
    data class Importing(val progress: Float) : ModelState
    data object Loading : ModelState
    data class Ready(
        val translator: Translator,
        val info: EngineInfo,
        val provider: TranslationProvider = translator.asProvider(),
    ) : ModelState
    /** No bundled, imported or pushed model: the user has to import one. */
    data object NoModel : ModelState
    data class Failed(val error: Throwable) : ModelState
}

internal interface ModelStorePort {
    suspend fun prepare(onProgress: (Float) -> Unit): PreparedModel
    suspend fun import(uri: Uri, onProgress: (Float) -> Unit): PreparedModel
    fun hasImportedModel(): Boolean
    suspend fun deleteImported(): Boolean
}

internal interface BackendOpener {
    val engineVersion: String
    val cpuVariant: String
    fun open(modelPath: String): TranslationBackend
}

private class AndroidModelStorePort(private val store: ModelStore) : ModelStorePort {
    override suspend fun prepare(onProgress: (Float) -> Unit): PreparedModel = store.prepare(onProgress)
    override suspend fun import(uri: Uri, onProgress: (Float) -> Unit): PreparedModel = store.import(uri, onProgress)
    override fun hasImportedModel(): Boolean = store.hasImportedModel()
    override suspend fun deleteImported(): Boolean = store.deleteImported()
}

private class AndroidBackendOpener(private val nativeLibraryDir: String) : BackendOpener {
    override val engineVersion: String get() = NativeBackend.engineVersion
    override val cpuVariant: String get() = NativeBackend.cpuVariant
    override fun open(modelPath: String): TranslationBackend = NativeBackend.open(nativeLibraryDir, modelPath)
}

/** Loads the model and keeps it for the life of the process; owned by [ai.voxnexus.mt.demo.VnmtApp]. */
class EngineRepository internal constructor(
    private val store: ModelStorePort,
    private val backendOpener: BackendOpener,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val engineDispatcher: CoroutineDispatcher = Translator.ENGINE,
    private val clockMs: () -> Long = SystemClock::elapsedRealtime,
    private val logInfo: (String) -> Unit = { Log.i(LOG_TAG, it) },
    private val logWarn: (String, Throwable?) -> Unit = { msg, err -> Log.w(LOG_TAG, msg, err) },
    private val logError: (String, Throwable?) -> Unit = { msg, err -> Log.e(LOG_TAG, msg, err) },
) {
    constructor(app: Application) : this(
        store = AndroidModelStorePort(ModelStore(app)),
        backendOpener = AndroidBackendOpener(app.applicationInfo.nativeLibraryDir),
    )

    private val started = AtomicBoolean(false)
    private val loading = Mutex()
    private val _state = MutableStateFlow<ModelState>(ModelState.Preparing(0f))
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private val _hasImportedModel = MutableStateFlow(false)
    val hasImportedModel: StateFlow<Boolean> = _hasImportedModel.asStateFlow()

    private val _importErrors = MutableSharedFlow<Throwable>(extraBufferCapacity = 1)
    /** Failed imports while another model stays loaded. */
    val importErrors: SharedFlow<Throwable> = _importErrors.asSharedFlow()

    fun start() {
        if (started.compareAndSet(false, true)) scope.launch { startNow() }
    }

    fun retry() {
        if (_state.value is ModelState.Failed || _state.value is ModelState.NoModel) {
            scope.launch { retryNow() }
        }
    }

    /** Imports a GGUF picked by the user and loads it in place of the current model. */
    fun import(uri: Uri) {
        scope.launch { importNow(uri) }
    }

    /** Deletes the user-imported GGUF model after closing it and reloads the available model live. */
    fun deleteImportedModel() {
        scope.launch { deleteImportedModelNow() }
    }

    internal suspend fun startNow() = loading.withLock {
        loadLocked(importing = false, previous = _state.value) { store.prepare(it) }
    }

    internal suspend fun retryNow() = loading.withLock {
        val current = _state.value
        if (current is ModelState.Failed || current is ModelState.NoModel) {
            loadLocked(importing = false, previous = current) { store.prepare(it) }
        } else {
            refreshImportedFlag()
        }
    }

    internal suspend fun importNow(uri: Uri) = importWith { store.import(uri, it) }

    internal suspend fun importWith(prepare: suspend ((Float) -> Unit) -> PreparedModel) = loading.withLock {
        loadLocked(importing = true, previous = _state.value, prepare = prepare)
    }

    internal suspend fun deleteImportedModelNow() = loading.withLock {
        when (val previous = _state.value) {
            is ModelState.Ready -> {
                if (previous.info.modelSource == PreparedModel.Source.IMPORTED) {
                    _state.value = ModelState.Loading
                    previous.translator.cancel()
                    withContext(engineDispatcher) { previous.translator.close() }
                    val deleted = runCatching { store.deleteImported() }.getOrDefault(false)
                    refreshImportedFlag()
                    if (!deleted) {
                        _importErrors.tryEmit(ModelException(ModelException.Kind.IO))
                    }
                    loadLocked(importing = false, previous = ModelState.NoModel) { store.prepare(it) }
                } else {
                    val deleted = runCatching { store.deleteImported() }.getOrDefault(false)
                    refreshImportedFlag()
                    if (!deleted) {
                        _importErrors.tryEmit(ModelException(ModelException.Kind.IO))
                    }
                }
            }
            else -> {
                val deleted = runCatching { store.deleteImported() }.getOrDefault(false)
                refreshImportedFlag()
                if (!deleted) {
                    _importErrors.tryEmit(ModelException(ModelException.Kind.IO))
                }
                loadLocked(importing = false, previous = ModelState.NoModel) { store.prepare(it) }
            }
        }
    }

    private suspend fun loadLocked(
        importing: Boolean,
        previous: ModelState,
        prepare: suspend ((Float) -> Unit) -> PreparedModel,
    ) {
        try {
            _state.value = if (importing) ModelState.Importing(0f) else ModelState.Preparing(0f)
            val model = prepare { _state.value = if (importing) ModelState.Importing(it) else ModelState.Preparing(it) }
            _state.value = ModelState.Loading
            // free the old model first: two of them may not fit in memory
            (previous as? ModelState.Ready)?.translator?.let { old ->
                old.cancel()
                withContext(engineDispatcher) { old.close() }
            }
            val t0 = clockMs()
            val backend = withContext(engineDispatcher) { backendOpener.open(model.file.path) }
            val translator = Translator(backend, dispatcher = engineDispatcher)
            warmUp(translator)
            val info = EngineInfo(
                modelName = model.name,
                modelBytes = model.sizeBytes,
                modelSource = model.source,
                engineVersion = backendOpener.engineVersion,
                cpuVariant = backendOpener.cpuVariant,
                languages = translator.languages,
                copyMs = model.copyMs,
                initMs = clockMs() - t0,
            )
            logInfo("VNMT_READY " + formatReadyJson(info, model.sha256))
            _state.value = ModelState.Ready(translator, info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logError("VNMT_FAILED model load", e)
            when {
                // a bad pick must not take away the model that was working
                importing && previous is ModelState.Ready && _state.value !is ModelState.Loading -> {
                    _state.value = previous
                    _importErrors.tryEmit(e)
                }
                e is ModelException && e.kind == ModelException.Kind.NO_MODEL -> _state.value = ModelState.NoModel
                else -> _state.value = ModelState.Failed(e)
            }
        } finally {
            refreshImportedFlag()
        }
    }

    private fun refreshImportedFlag() {
        _hasImportedModel.value = runCatching { store.hasImportedModel() }.getOrDefault(false)
    }

    /** The first call pays one-time costs (threadpools, graph allocation); keep them out of the user's first translation. */
    private suspend fun warmUp(translator: Translator) {
        val langs = translator.languages
        val target = langs.firstOrNull { it != "en" } ?: return
        if ("en" !in langs) return
        try {
            val r = translator.translate("Hello.", "en", target)
            logInfo("warm-up translation: ${r.wallMs.toInt()} ms")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logWarn("warm-up translation failed", e)
        }
    }

    private fun formatReadyJson(info: EngineInfo, sha256: String?): String = buildString {
        append('{')
        append("\"model\":\"").append(escapeJson(info.modelName)).append('"')
        append(",\"bytes\":").append(info.modelBytes)
        append(",\"source\":\"").append(info.modelSource.name.lowercase()).append('"')
        append(",\"copy_ms\":").append(info.copyMs)
        append(",\"init_ms\":").append(info.initMs)
        append(",\"cpu_variant\":\"").append(escapeJson(info.cpuVariant)).append('"')
        append(",\"engine\":\"").append(escapeJson(info.engineVersion)).append('"')
        append(",\"languages\":").append(info.languages.size)
        sha256?.let {
            append(",\"sha256_prefix\":\"").append(escapeJson(it.take(12))).append('"')
        }
        append('}')
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    companion object {
        const val LOG_TAG = "VNMT"
    }
}
