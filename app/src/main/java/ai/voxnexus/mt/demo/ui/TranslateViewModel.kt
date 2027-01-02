package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.VnmtApp
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.cloud.CloudPause
import ai.voxnexus.mt.demo.cloud.SharedPreferencesAppModeStore
import ai.voxnexus.mt.demo.cloud.SingleTextCloudProvider
import ai.voxnexus.mt.demo.document.LanguagePair as DocPair
import ai.voxnexus.mt.demo.translation.ProviderResult
import ai.voxnexus.mt.demo.translation.TranslationRequest
import ai.voxnexus.mt.demo.document.BlockId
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
import ai.voxnexus.mt.demo.qa.QaFlagReason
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

data class UiState(
    val pair: LanguagePair,
    val input: String = "",
    val output: String = "",
    /** Target language of [output]; it stays with the result when the pair changes afterwards. */
    val outputLanguage: String? = null,
    val running: Boolean = false,
    val result: Translation? = null,
    val error: UiText? = null,
    /** WP-07 Cloud pause for Home strip; explicit retry/discard only. */
    val cloudPause: CloudPause? = null,
    /** Dark theme, switched on in the app; the app starts light whatever the system theme is. */
    val dark: Boolean = false,
) {
    /** A translation or a hold is running: the languages and the input stay as they are. */
    val busy: Boolean get() = running
}

class TranslateViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val vnmtApp: VnmtApp = app as VnmtApp
    private val engine: EngineRepository = vnmtApp.engine
    private val epubRuntime: EpubSessionRuntime = vnmtApp.epubRuntime
    private val prefs = app.getSharedPreferences("vnmt", Context.MODE_PRIVATE)
    private val textAdapterSessions = TextAdapterSessions()
    private val textInputAdapter = TextInputAdapter(textAdapterSessions)
    private val textOutputAdapter = TextOutputAdapter(textAdapterSessions)
    private val textTranslationCoordinator = TextTranslationCoordinator(textInputAdapter, textOutputAdapter)
    private val modeStore = SharedPreferencesAppModeStore(app)
    private val cloudProvider: SingleTextCloudProvider by lazy {
        SingleTextCloudProvider.create(app) { pause ->
            _ui.update { it.copy(cloudPause = pause) }
        }
    }
    private var retainedTextResult: Pair<TranslationDocument, TextTranslationResult>? = null

    val model: StateFlow<ModelState> = engine.state
    val hasImportedModel: StateFlow<Boolean> = engine.hasImportedModel
    val importErrors: SharedFlow<Throwable> = engine.importErrors
    val epubUi: StateFlow<EpubUiState> = epubRuntime.state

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
        epubRuntime.syncLanguagePair(_ui.value.pair, notifyIfChanged = false)
        // keep the pair supported by whichever model gets loaded
        viewModelScope.launch {
            engine.state.collect { state ->
                when (state) {
                    is ModelState.Ready -> {
                        val supported = _ui.value.pair.supportedBy(state.info.languages)
                        _ui.update { current ->
                            current.copy(
                                pair = supported,
                                error = if (modeStore.load() == AppMode.LOCAL) null else current.error,
                            )
                        }
                        savePair()
                        epubRuntime.syncLanguagePair(supported, notifyIfChanged = true)
                    }
                    ModelState.NoModel -> {
                        discardRetainedTextResult()
                        _ui.update { current ->
                            if (modeStore.load() == AppMode.LOCAL || current.result != null) {
                                current.copy(
                                    output = "",
                                    outputLanguage = null,
                                    result = null,
                                    error = null,
                                )
                            } else {
                                current
                            }
                        }
                    }
                    else -> Unit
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
        val swapped = s.pair.swapped()
        _ui.update { it.copy(pair = swapped, output = "", result = null, outputLanguage = null, error = null) }
        discardRetainedTextResult()
        savePair()
        epubRuntime.syncLanguagePair(swapped, notifyIfChanged = true)
    }

    fun pick(side: LanguagePair.Side, code: String) {
        if (_ui.value.busy || epubUi.value.busy) return
        val previousPair = _ui.value.pair
        val updatedPair = previousPair.pick(side, code)
        if (updatedPair != previousPair) discardRetainedTextResult()
        _ui.update { it.copy(pair = updatedPair) }
        savePair()
        if (updatedPair != previousPair) {
            epubRuntime.syncLanguagePair(updatedPair, notifyIfChanged = true)
        }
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

    fun deleteImportedModel() {
        if (_ui.value.busy || epubUi.value.busy) return
        if (_ui.value.running) translator?.cancel()
        cancelEpub()
        engine.deleteImportedModel()
    }

    fun importEpub(uri: Uri) {
        if (_ui.value.busy || epubUi.value.busy) return
        epubRuntime.importEpub(uri)
    }

    fun exportEpub(destinationUri: Uri) {
        if (_ui.value.busy || !epubUi.value.canExport) return
        epubRuntime.exportEpub(destinationUri)
    }

    fun setEpubOutputMode(mode: EpubOutputMode) = epubRuntime.setOutputMode(mode)

    fun setEpubCloudSkill(skillId: String?, highTokenConfirmed: Boolean = false) =
        epubRuntime.setCloudSkill(skillId, highTokenConfirmed)

    fun importEpubCloudSkill(uri: Uri) {
        if (_ui.value.busy || epubUi.value.busy) return
        epubRuntime.importUserCloudSkillFromUri(uri)
    }

    fun deleteEpubCloudSkill(skillId: String) {
        if (_ui.value.busy || epubUi.value.busy) return
        epubRuntime.deleteUserCloudSkill(skillId)
    }

    fun toggleEpubChapter(chapterPath: String) = epubRuntime.toggleChapter(chapterPath)

    fun selectAllEpubChapters(selected: Boolean) = epubRuntime.selectAllChapters(selected)

    fun translateOrStopEpub() {
        if (_ui.value.running && !epubUi.value.isTranslatingActive) return
        epubRuntime.syncLanguagePair(_ui.value.pair, notifyIfChanged = false)
        epubRuntime.translateOrStop()
    }

    fun pauseEpub() = epubRuntime.pause()

    fun resumeEpub() = epubRuntime.resume()

    fun editEpubSegment(blockId: BlockId, editedText: String) =
        epubRuntime.editSegmentTranslation(blockId, editedText)

    fun acceptEpubFlaggedSegment(blockId: BlockId) =
        epubRuntime.acceptFlaggedSegment(blockId)

    fun acceptAllEpubFlaggedByReason(reason: QaFlagReason) =
        epubRuntime.acceptAllFlaggedByReason(reason)

    fun keepOriginalEpubSegment(blockId: BlockId) =
        epubRuntime.keepOriginalSegment(blockId)

    fun retranslateEpubSegment(blockId: BlockId) =
        epubRuntime.retranslateSegment(blockId)

    fun saveEpubGlossaryEntry(
        id: String?,
        sourceTerm: String,
        targetTerm: String,
        caseSensitive: Boolean,
    ) = epubRuntime.saveGlossaryEntry(id, sourceTerm, targetTerm, caseSensitive)

    fun deleteEpubGlossaryEntry(id: String) =
        epubRuntime.deleteGlossaryEntry(id)

    fun importEpubGlossary(uri: Uri) =
        epubRuntime.importGlossaryFromUri(uri)

    fun exportEpubGlossary(uri: Uri) =
        epubRuntime.exportGlossaryToUri(uri)

    fun suggestedEpubGlossaryFileName(): String =
        epubRuntime.suggestedGlossaryFileName()

    fun cancelEpub() = epubRuntime.stopAll()

    fun clearEpub() = epubRuntime.clearBook()

    fun suggestedEpubExportFileName(): String = epubRuntime.suggestedExportFileName()

    fun suggestedEpubExportFormat(): BookFormat = epubUi.value.bookFormat

    /** Translate, or stop the running translation. */
    fun translateOrStop() {
        if (_ui.value.running) stop() else translate()
    }

    fun stop() {
        translator?.cancel()
        cloudProvider.cancel()
    }

    /** WP-07 explicit Cloud retry: paced, never automatic. */
    fun retryCloudPause() {
        val pause = _ui.value.cloudPause ?: return
        cloudProvider.retry(pause)
        _ui.update { it.copy(cloudPause = null) }
        translate()
    }

    fun discardCloudPause() {
        val pause = _ui.value.cloudPause ?: return
        cloudProvider.discard(pause)
        _ui.update { it.copy(cloudPause = null) }
    }

    private fun translate() {
        val s = _ui.value
        if (s.input.isBlank() || epubUi.value.busy) return
        if (modeStore.load() == AppMode.CLOUD) {
            job = viewModelScope.launch { runCloud(s.input, s.pair) }
            return
        }
        if (translator == null) return
        job = viewModelScope.launch { run(s.input, s.pair, cancelAfterMs = null) }
    }

    /** WP-07 Home Cloud dispatch; Local path untouched. */
    private suspend fun runCloud(text: String, pair: LanguagePair) {
        _ui.update { it.copy(running = true, output = "",
            outputLanguage = pair.target, result = null, error = null) }
        try {
            // Room + network must not run on main thread.
            val result = withContext(Dispatchers.IO) {
                cloudProvider.translate(
                    TranslationRequest(text, DocPair(pair.source, pair.target)))
            }
            when (result) {
                is ProviderResult.Completed -> _ui.update {
                    it.copy(output = result.text, running = false,
                        cloudPause = null) }
                is ProviderResult.Failed -> _ui.update {
                    val errorText = if (
                        result.failure.detail ==
                        SingleTextCloudProvider.DETAIL_PLACEHOLDER_MISMATCH
                    ) {
                        UiText(R.string.cloud_error_placeholder_mismatch)
                    } else {
                        it.error
                    }
                    it.copy(running = false, error = errorText)
                }
                is ProviderResult.Cancelled -> _ui.update {
                    it.copy(running = false) }
            }
        } catch (e: CancellationException) {
            _ui.update { it.copy(running = false) }; throw e
        }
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
        if (_ui.value.running) {
            translator?.cancel()
        }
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

/** WP-07 routing decision: Cloud only in explicit Cloud mode. */
internal fun homeUsesCloud(mode: AppMode): Boolean = mode == AppMode.CLOUD
