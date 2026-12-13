package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.VnmtApp
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.TranslationDocument
import ai.voxnexus.mt.demo.document.adapter.AdaptedDocument
import ai.voxnexus.mt.demo.document.text.TextAdapterSessions
import ai.voxnexus.mt.demo.document.text.TextInputAdapter
import ai.voxnexus.mt.demo.document.text.TextOutputAdapter
import ai.voxnexus.mt.demo.document.text.TextTranslationCoordinator
import ai.voxnexus.mt.demo.document.text.TextTranslationResult
import ai.voxnexus.mt.demo.engine.EngineRepository
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.engine.Translation
import ai.voxnexus.mt.demo.engine.Translator
import ai.voxnexus.mt.demo.epub.AndroidEpubExporter
import ai.voxnexus.mt.demo.epub.AndroidEpubIntake
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import android.app.Application
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

data class UiState(
    val pair: LanguagePair,
    val input: String = "",
    val output: String = "",
    /** Target language of [output]; it stays with the result when the pair changes afterwards. */
    val outputLanguage: String? = null,
    val running: Boolean = false,
    val result: Translation? = null,
    val error: UiText? = null,
    /** Dark theme, switched on in the app; the app starts light whatever the system theme is. */
    val dark: Boolean = false,
) {
    /** A translation or a hold is running: the languages and the input stay as they are. */
    val busy: Boolean get() = running
}

class TranslateViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val engine: EngineRepository = (app as VnmtApp).engine
    private val prefs = app.getSharedPreferences("vnmt", Context.MODE_PRIVATE)
    private val textAdapterSessions = TextAdapterSessions()
    private val textInputAdapter = TextInputAdapter(textAdapterSessions)
    private val textOutputAdapter = TextOutputAdapter(textAdapterSessions)
    private val textTranslationCoordinator = TextTranslationCoordinator(textInputAdapter, textOutputAdapter)
    private var retainedTextResult: Pair<TranslationDocument, TextTranslationResult>? = null

    private val epubIntake = AndroidEpubIntake(app)
    private val epubExporter = AndroidEpubExporter(app)
    private var epubIoCancel = AtomicBoolean(false)
    private val epubController = EpubSessionController(
        scope = viewModelScope,
        pairProvider = { _ui.value.pair },
        translatorFactory = {
            val ready = engine.state.value as? ModelState.Ready ?: return@EpubSessionController null
            SequentialDocumentTranslator(ready.provider)
        },
        workspaceCleaner = { epubIntake.deleteWorkspace(it) },
    )

    val model: StateFlow<ModelState> = engine.state
    val importErrors: SharedFlow<Throwable> = engine.importErrors
    val epubUi: StateFlow<EpubUiState> = epubController.state

    private val _ui = MutableStateFlow(
        UiState(
            pair = LanguagePair(
                prefs.getString(KEY_SOURCE, null) ?: LanguagePair.DEFAULT.source,
                prefs.getString(KEY_TARGET, null) ?: LanguagePair.DEFAULT.target,
            ),
            input = saved[KEY_INPUT] ?: "",
            dark = prefs.getBoolean(KEY_DARK, false),
        )
    )
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private var job: Job? = null

    init {
        engine.start()
        // keep the pair supported by whichever model gets loaded
        viewModelScope.launch {
            engine.state.collect { state ->
                if (state is ModelState.Ready) {
                    _ui.update { it.copy(pair = it.pair.supportedBy(state.info.languages)) }
                    savePair()
                }
            }
        }
    }

    private val translator: Translator? get() = (engine.state.value as? ModelState.Ready)?.translator

    fun setInput(text: String) {
        val t = text.take(MAX_INPUT_CHARS)
        if (t != _ui.value.input) discardRetainedTextResult()
        saved[KEY_INPUT] = t
        _ui.update { it.copy(input = t) }
    }

    fun clearInput() {
        if (_ui.value.busy || epubUi.value.busy) return
        setInput("")
        _ui.update { it.copy(output = "", result = null, error = null, outputLanguage = null) }
        discardRetainedTextResult()
    }

    fun swap() {
        if (_ui.value.busy || epubUi.value.busy || !_ui.value.pair.canSwap) return
        // the translation becomes the new input, like a conversation turning around
        val s = _ui.value
        if (s.output.isNotBlank() && s.error == null) setInput(s.output)
        _ui.update { it.copy(pair = it.pair.swapped(), output = "", result = null, outputLanguage = null, error = null) }
        discardRetainedTextResult()
        savePair()
    }

    fun pick(side: LanguagePair.Side, code: String) {
        if (_ui.value.busy || epubUi.value.busy) return
        val updatedPair = _ui.value.pair.pick(side, code)
        if (updatedPair != _ui.value.pair) discardRetainedTextResult()
        _ui.update { it.copy(pair = updatedPair) }
        savePair()
    }

    /** Switches between the light (default) and the dark theme; the choice is kept. */
    fun toggleTheme() {
        val dark = !_ui.value.dark
        _ui.update { it.copy(dark = dark) }
        prefs.edit { putBoolean(KEY_DARK, dark) }
    }

    fun retryModel() = engine.retry()

    fun importModel(uri: Uri) {
        if (_ui.value.running) translator?.cancel()
        cancelEpub()
        engine.import(uri)
    }

    fun importEpub(uri: Uri) {
        if (_ui.value.busy || epubUi.value.busy) return
        val cancelFlag = AtomicBoolean(false)
        epubIoCancel = cancelFlag
        epubController.importBook { onProgress, _ ->
            epubIntake.importUri(uri, onProgress, cancelFlag)
        }
    }

    fun exportEpub(destinationUri: Uri) {
        if (_ui.value.busy || !epubUi.value.canExport) return
        val cancelFlag = AtomicBoolean(false)
        epubIoCancel = cancelFlag
        epubController.exportBook { book, records, options, _ ->
            epubExporter.exportToUri(
                workspace = book.workspace,
                document = book.document,
                reconstruction = book.reconstruction,
                records = records,
                destinationUri = destinationUri,
                options = options,
                cancelled = cancelFlag,
            )
        }
    }

    fun setEpubOutputMode(mode: EpubOutputMode) = epubController.setOutputMode(mode)

    fun toggleEpubChapter(chapterPath: String) = epubController.toggleChapter(chapterPath)

    fun selectAllEpubChapters(selected: Boolean) = epubController.selectAllChapters(selected)

    fun translateOrStopEpub() {
        if (_ui.value.running && epubUi.value.phase != EpubPhase.TRANSLATING) return
        epubController.translateOrStop()
    }

    fun cancelEpub() {
        epubIoCancel.set(true)
        epubController.cancelCurrentOperation()
    }

    fun clearEpub() {
        epubIoCancel.set(true)
        epubController.clearBook()
    }

    fun suggestedEpubExportFileName(): String = epubController.suggestedExportFileName()

    /** Translate, or stop the running translation. */
    fun translateOrStop() {
        if (_ui.value.running) stop() else translate()
    }

    fun stop() {
        translator?.cancel()
    }

    private fun translate() {
        val s = _ui.value
        if (s.input.isBlank() || translator == null || epubUi.value.busy) return
        job = viewModelScope.launch { run(s.input, s.pair, cancelAfterMs = null) }
    }

    /** Runs one translation through the same path as the Translate button and shows it. */
    private suspend fun run(text: String, pair: LanguagePair, cancelAfterMs: Long?): Translation? {
        val tr = translator ?: return null
        discardRetainedTextResult()
        _ui.update { it.copy(running = true, output = "", outputLanguage = pair.target, result = null, error = null) }
        val canceller = cancelAfterMs?.let { ms -> viewModelScope.launch { delay(ms); tr.cancel() } }
        var adapted: AdaptedDocument? = null
        return try {
            val currentAdapted = textInputAdapter.adapt(text)
            adapted = currentAdapted
            val result = textTranslationCoordinator.translate(
                currentAdapted,
                tr,
                DocumentLanguagePair(pair.source, pair.target),
            ) { partial -> _ui.update { it.copy(output = partial) } }
            // Keep source blocks and block-keyed results for future comparison; the adapter session is released below.
            retainedTextResult = currentAdapted.document to result
            if (!result.outputAdapterMatchedLegacy) {
                Log.e(EngineRepository.LOG_TAG, "Text adapter reconstruction diverged; legacy output retained")
            }
            val r = result.translation
            val error = r.failure?.let { Messages.translation(it) }
            _ui.update { it.copy(output = r.text, result = r.takeIf { error == null }, error = error, running = false) }
            r
        } catch (e: CancellationException) {
            _ui.update { it.copy(running = false) }
            throw e
        } catch (e: Exception) {
            Log.e(EngineRepository.LOG_TAG, "translation failed", e)
            _ui.update { it.copy(error = Messages.translation(e), running = false) }
            null
        } finally {
            adapted?.let(textInputAdapter::release)
            canceller?.cancel()
        }
    }

    // -----------------------------------------------------------------------------------------
    // Debug builds only (see MainActivity): runs the cases of a TSV file from the app's external
    // files dir (format: TestCases) and logs every result, so a test script can drive the real UI path.

    fun runCases(fileName: String) {
        job?.cancel()
        translator?.cancel()
        job = viewModelScope.launch {
            val state = engine.state.first { it is ModelState.Ready || it is ModelState.Failed || it is ModelState.NoModel }
            if (state !is ModelState.Ready) {
                Log.i(EngineRepository.LOG_TAG, "VNMT_DONE " + JSONObject().put("error", "model not ready"))
                return@launch
            }
            // only a plain file name: the hook must not read outside the app's own directory
            val file = File(getApplication<Application>().getExternalFilesDir(null), File(fileName).name)
            val cases = runCatching { TestCases.parse(file.readLines()) }.getOrElse {
                Log.i(EngineRepository.LOG_TAG, "VNMT_DONE " + JSONObject().put("error", "cannot read ${file.name}"))
                return@launch
            }
            for (c in cases) {
                val pair = LanguagePair(c.source, c.target)
                setInput(c.text)
                _ui.update { it.copy(pair = pair) }
                val r = run(c.text, pair, c.cancelAfterMs)
                val json = JSONObject().put("id", c.id).put("source", c.source).put("target", c.target)
                if (r == null) {
                    json.put("error", "exception")
                } else {
                    json.put("text", r.text)
                        .put("cancelled", r.cancelled)
                        .put("truncated", r.truncated)
                        .put("input_tokens", r.inputTokens)
                        .put("output_tokens", r.outputTokens)
                        .put("encode_ms", r.encodeMs)
                        .put("first_token_ms", r.firstTokenMs)
                        .put("decode_ms", r.decodeMs)
                        .put("wall_ms", r.wallMs)
                        .put("tok_s", r.tokensPerSecond)
                    r.failure?.let { json.put("error", it.message) }
                }
                Log.i(EngineRepository.LOG_TAG, "VNMT_RESULT $json")
            }
            savePair()
            Log.i(EngineRepository.LOG_TAG, "VNMT_DONE " + JSONObject().put("cases", cases.size))
        }
    }

    private fun savePair() {
        val p = _ui.value.pair
        prefs.edit { putString(KEY_SOURCE, p.source).putString(KEY_TARGET, p.target) }
    }

    private fun discardRetainedTextResult() {
        retainedTextResult = null
    }

    override fun onCleared() {
        translator?.cancel()
        epubIoCancel.set(true)
        epubController.clearBook()
        discardRetainedTextResult()
    }

    private companion object {
        const val KEY_SOURCE = "source"
        const val KEY_TARGET = "target"
        const val KEY_DARK = "dark"
        const val KEY_INPUT = "input"
        const val MAX_INPUT_CHARS = 5000
    }
}
