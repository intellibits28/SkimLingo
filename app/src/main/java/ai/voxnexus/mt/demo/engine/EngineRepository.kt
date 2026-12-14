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
import org.json.JSONObject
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

/** Loads the model and keeps it for the life of the process; owned by [ai.voxnexus.mt.demo.VnmtApp]. */
class EngineRepository(private val app: Application) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = ModelStore(app)
    private val started = AtomicBoolean(false)
    private val loading = Mutex()
    private val _state = MutableStateFlow<ModelState>(ModelState.Preparing(0f))
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private val _importErrors = MutableSharedFlow<Throwable>(extraBufferCapacity = 1)
    /** Failed imports while another model stays loaded. */
    val importErrors: SharedFlow<Throwable> = _importErrors.asSharedFlow()

    fun start() {
        if (started.compareAndSet(false, true)) scope.launch { load(importing = false) { store.prepare(it) } }
    }

    fun retry() {
        if (_state.value is ModelState.Failed || _state.value is ModelState.NoModel) {
            scope.launch { load(importing = false) { store.prepare(it) } }
        }
    }

    /** Imports a GGUF picked by the user and loads it in place of the current model. */
    fun import(uri: Uri) {
        scope.launch { load(importing = true) { store.import(uri, it) } }
    }

    private suspend fun load(importing: Boolean, prepare: suspend ((Float) -> Unit) -> PreparedModel) = loading.withLock {
        val previous = _state.value
        try {
            _state.value = if (importing) ModelState.Importing(0f) else ModelState.Preparing(0f)
            val model = prepare { _state.value = if (importing) ModelState.Importing(it) else ModelState.Preparing(it) }
            _state.value = ModelState.Loading
            // free the old model first: two of them may not fit in memory
            (previous as? ModelState.Ready)?.translator?.let { old ->
                old.cancel()
                withContext(Translator.ENGINE) { old.close() }
            }
            val t0 = SystemClock.elapsedRealtime()
            val backend = withContext(Translator.ENGINE) { NativeBackend.open(app.applicationInfo.nativeLibraryDir, model.file.path) }
            val translator = Translator(backend)
            warmUp(translator)
            val info = EngineInfo(
                modelName = model.name,
                modelBytes = model.sizeBytes,
                modelSource = model.source,
                engineVersion = NativeBackend.engineVersion,
                cpuVariant = NativeBackend.cpuVariant,
                languages = translator.languages,
                copyMs = model.copyMs,
                initMs = SystemClock.elapsedRealtime() - t0,
            )
            Log.i(LOG_TAG, "VNMT_READY " + JSONObject().apply {
                put("model", info.modelName)
                put("bytes", info.modelBytes)
                put("source", info.modelSource.name.lowercase())
                put("copy_ms", info.copyMs)
                put("init_ms", info.initMs)
                put("cpu_variant", info.cpuVariant)
                put("engine", info.engineVersion)
                put("languages", info.languages.size)
                model.sha256?.let { put("sha256_prefix", it.take(12)) }
            })
            _state.value = ModelState.Ready(translator, info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.e(LOG_TAG, "VNMT_FAILED model load", e)
            when {
                // a bad pick must not take away the model that was working
                importing && previous is ModelState.Ready && _state.value !is ModelState.Loading -> {
                    _state.value = previous
                    _importErrors.tryEmit(e)
                }
                e is ModelException && e.kind == ModelException.Kind.NO_MODEL -> _state.value = ModelState.NoModel
                else -> _state.value = ModelState.Failed(e)
            }
        }
    }

    /** The first call pays one-time costs (threadpools, graph allocation); keep them out of the user's first translation. */
    private suspend fun warmUp(translator: Translator) {
        val langs = translator.languages
        val target = langs.firstOrNull { it != "en" } ?: return
        if ("en" !in langs) return
        try {
            val r = translator.translate("Hello.", "en", target)
            Log.i(LOG_TAG, "warm-up translation: ${r.wallMs.toInt()} ms")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "warm-up translation failed", e)
        }
    }

    companion object {
        const val LOG_TAG = "VNMT"
    }
}
