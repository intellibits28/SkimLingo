package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.book.BookExtractionResult
import ai.voxnexus.mt.demo.cloud.CloudBookSession
import ai.voxnexus.mt.demo.cloud.CloudJobStart
import ai.voxnexus.mt.demo.cloud.CloudPause
import ai.voxnexus.mt.demo.cloud.CloudSkillCatalog
import ai.voxnexus.mt.demo.cloud.CloudSkillSpec
import ai.voxnexus.mt.demo.cloud.UserCloudSkillStore
import ai.voxnexus.mt.demo.cloud.UserCloudSkillValidator
import ai.voxnexus.mt.demo.cloud.UserSkillImportResult
import ai.voxnexus.mt.demo.cloud.UserSkillValidationErrorCode
import ai.voxnexus.mt.demo.cloud.UserSkillValidationResult
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.book.BookIntakeResult
import ai.voxnexus.mt.demo.book.BookTranslationPipeline
import ai.voxnexus.mt.demo.book.BookWorkspace
import ai.voxnexus.mt.demo.book.LoadedBook
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubIntakeResult
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.epub.ValidatedEpubWorkspace
import ai.voxnexus.mt.demo.glossary.GlossaryCandidate
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.glossary.GlossaryJsonCodec
import ai.voxnexus.mt.demo.glossary.GlossaryJsonDecodeResult
import ai.voxnexus.mt.demo.glossary.GlossaryKeys
import ai.voxnexus.mt.demo.glossary.GlossaryTranslationProvider
import ai.voxnexus.mt.demo.glossary.ProperNounScanner
import ai.voxnexus.mt.demo.persistence.BookJobStatus
import ai.voxnexus.mt.demo.persistence.EpubPersistenceCoordinator
import ai.voxnexus.mt.demo.persistence.EpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.NoOpEpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.RehydratedBookState
import ai.voxnexus.mt.demo.persistence.SegmentStateRecord
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.persistence.TranslationCacheKeys
import ai.voxnexus.mt.demo.qa.FormattingTracker
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.qa.QaFlagsCodec
import ai.voxnexus.mt.demo.qa.TranslationQaEvaluator
import ai.voxnexus.mt.demo.service.BookTranslationNotificationState
import ai.voxnexus.mt.demo.service.BookTranslationRunStatus
import ai.voxnexus.mt.demo.service.BookTranslationServiceHost
import ai.voxnexus.mt.demo.service.NoOpBookTranslationServiceHost
import ai.voxnexus.mt.demo.translation.BlockRecordSink
import ai.voxnexus.mt.demo.translation.DocumentTranslator
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import ai.voxnexus.mt.demo.translation.TranslationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-JVM foreground controller coordinating Stage 1-4 EPUB workflows for [EpubUiState].
 * Runs strictly in user-visible foreground scope without Room, WorkManager, or Foreground Service.
 */
class EpubSessionController(
    private val scope: CoroutineScope,
    private val pipeline: EpubTranslationPipeline = EpubTranslationPipeline(),
    private val pairProvider: () -> LanguagePair,
    private val translatorFactory: () -> DocumentTranslator?,
    private val workspaceCleaner: (ValidatedEpubWorkspace) -> Unit = { it.workspaceDir.deleteRecursively() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val deviceMonitor: DeviceHealthMonitor = NoOpDeviceHealthMonitor,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val thermalCooldownMs: Long = EpubThermalPolicy.DEFAULT_COOLDOWN_MS,
    private val thermalTickMs: Long = EpubThermalPolicy.DEFAULT_COOLDOWN_TICK_MS,
    persistenceStore: EpubPersistenceStore = NoOpEpubPersistenceStore,
    private val serviceHost: BookTranslationServiceHost = NoOpBookTranslationServiceHost,
    private val providerFactory: (() -> TranslationProvider?)? = null,
    private val bookPipeline: BookTranslationPipeline = BookTranslationPipeline(pipeline),
    private val bookWorkspaceCleaner: (BookWorkspace) -> Unit = { ws ->
        if (ws.epubWorkspace != null) workspaceCleaner(ws.epubWorkspace) else ws.workspaceDir.deleteRecursively()
    },
    private val cloudSession: CloudBookSession? = null,
    private val userSkillStore: UserCloudSkillStore? = null,
) {
    private val _state = MutableStateFlow(applyDeviceAndEta(EpubUiState()))
    val state: StateFlow<EpubUiState> = _state.asStateFlow()

    private val recordsLock = Any()
    private val records = LinkedHashMap<BlockId, TranslationRecord>()
    private val segmentStates = LinkedHashMap<BlockId, SegmentStateRecord>()
    private var recordsPair: DocumentLanguagePair? = null
    private var currentJobId: String? = null
    private var activeGlossary: List<GlossaryEntry> = emptyList()
    private val segmentAttempts = HashMap<BlockId, Int>()
    private val persistence = EpubPersistenceCoordinator(persistenceStore)
    // WP-06B (I8): Cloud jobs never read/write translation_cache.
    private val cloudPersistence = EpubPersistenceCoordinator(
        persistenceStore,
        cacheEnabled = false,
    )

    private fun persistenceForCurrentJob(): EpubPersistenceCoordinator =
        if (currentJobId?.startsWith("cloud-book-job-v1:") == true) {
            cloudPersistence
        } else {
            persistence
        }
    private val etaEstimator = EpubEtaEstimator()

    private var currentBook: LoadedBook? = null
    private var activeJob: Job? = null
    private var activeCancelFlag: AtomicBoolean? = null
    private var activeStopSignal: MutableStateFlow<Boolean>? = null
    private var activeUserPausedSignal: MutableStateFlow<Boolean>? = null
    private var activeTranslator: DocumentTranslator? = null
    @Volatile
    private var pausedRetranslateBlockId: BlockId? = null

    fun observeDeviceHealth(): Job = scope.launch(defaultDispatcher) {
        deviceMonitor.state.collect { snapshot ->
            _state.update { current -> applyDeviceAndEta(current, snapshot) }
        }
    }

    fun refreshDeviceHealth() {
        val snapshot = deviceMonitor.state.value
        _state.update { current -> applyDeviceAndEta(current, snapshot) }
    }

    fun importBook(
        runIntake: suspend (onProgress: (Float) -> Unit, isCancelled: () -> Boolean) -> EpubIntakeResult,
    ) {
        importAnyBook { onProgress, isCancelled ->
            when (val res = runIntake(onProgress, isCancelled)) {
                is EpubIntakeResult.Valid -> BookIntakeResult.Valid(BookWorkspace.fromEpub(res.workspace))
                is EpubIntakeResult.Rejected -> BookIntakeResult.Rejected(res.issue)
            }
        }
    }

    fun importAnyBook(
        runIntake: suspend (onProgress: (Float) -> Unit, isCancelled: () -> Boolean) -> BookIntakeResult,
    ) {
        if (_state.value.busy) return
        pausedRetranslateBlockId = null
        val previousWorkspace = currentBook?.workspace
        currentBook = null
        synchronized(recordsLock) {
            records.clear()
            segmentStates.clear()
            recordsPair = null
            currentJobId = null
            segmentAttempts.clear()
        }
        previousWorkspace?.let { runCatching { bookWorkspaceCleaner(it) } }

        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        val mode = _state.value.outputMode
        val preservedGlossary = _state.value.glossaryEntries
        _state.value = EpubUiState(
            phase = EpubPhase.IMPORTING,
            importProgress = 0f,
            outputMode = mode,
            glossaryEntries = preservedGlossary,
        )

        activeJob = scope.launch(defaultDispatcher) {
            try {
                val intake = withContext(ioDispatcher) {
                    runIntake(
                        { progress ->
                            _state.update { it.copy(importProgress = progress.coerceIn(0f, 1f)) }
                        },
                        { cancelFlag.get() },
                    )
                }

                when (intake) {
                    is BookIntakeResult.Rejected -> {
                        _state.value = EpubUiState(
                            phase = EpubPhase.EMPTY,
                            outputMode = mode,
                            glossaryEntries = preservedGlossary,
                            error = Messages.epub(intake.issue),
                        )
                    }
                    is BookIntakeResult.Valid -> {
                        val extraction = withContext(ioDispatcher) {
                            bookPipeline.extractLoadedBook(
                                workspace = intake.workspace,
                                decodedText = intake.decodedText,
                            ) { cancelFlag.get() }
                        }
                        when (extraction) {
                            is BookExtractionResult.Failure -> {
                                runCatching { bookWorkspaceCleaner(intake.workspace) }
                                _state.value = EpubUiState(
                                    phase = EpubPhase.EMPTY,
                                    outputMode = mode,
                                    glossaryEntries = preservedGlossary,
                                    error = Messages.epub(extraction.issue),
                                )
                            }
                            is BookExtractionResult.Success -> {
                                val loaded = extraction.book
                                currentBook = loaded
                                val uiPair = pairProvider()
                                val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
                                val (glossary, rehydrated) = withContext(ioDispatcher) {
                                    val entries = persistence.loadGlossaryEntries(docPair)
                                    val state = persistence.rehydrateLoadedBook(
                                        book = loaded,
                                        pair = docPair,
                                        mode = mode,
                                        selectedChapterPaths = null,
                                        nowMs = clockMs(),
                                        glossaryEntries = entries,
                                    )
                                    entries to state
                                }
                                applyRehydratedState(docPair, glossary, rehydrated)
                                val candidates = computeGlossaryCandidates(loaded, docPair, glossary)
                                val savedSelection = rehydrated.job?.selectedChapters?.toSet().orEmpty()
                                val countsByChapter = HashMap<String, Int>()
                                for (block in loaded.document.blocks) {
                                    val chapterPath = loaded.chapterPathFor(block)
                                    if (chapterPath.isNotEmpty()) {
                                        countsByChapter[chapterPath] = (countsByChapter[chapterPath] ?: 0) + 1
                                    }
                                }
                                val hasValidSavedSelection = savedSelection.isNotEmpty() &&
                                    loaded.chapters.any { ch ->
                                        (countsByChapter[ch.key] ?: 0) > 0 && ch.key in savedSelection
                                    }
                                val chapterItems = loaded.chapters.map { ch ->
                                    val count = countsByChapter[ch.key] ?: 0
                                    EpubChapterUiItem(
                                        path = ch.key,
                                        index = ch.index,
                                        title = ch.label?.takeIf { it.isNotBlank() } ?: "",
                                        blockCount = count,
                                        completedBlocks = 0,
                                        selected = if (hasValidSavedSelection) {
                                            count > 0 && ch.key in savedSelection
                                        } else {
                                            count > 0
                                        },
                                        preservedBlocks = loaded.importReport.countForChapter(ch.key),
                                    )
                                }
                                val resolvedTitle = loaded.document.metadata?.title
                                    ?.takeIf { it.isNotBlank() }
                                    ?: loaded.workspace.displayName
                                val initialPhase = if (
                                    rehydrated.reusableRecords.isNotEmpty() ||
                                    rehydrated.flaggedRecords.isNotEmpty()
                                ) {
                                    EpubPhase.TRANSLATED
                                } else {
                                    EpubPhase.READY
                                }
                                _state.value = recomputeProgress(
                                    EpubUiState(
                                        phase = initialPhase,
                                        displayName = loaded.workspace.displayName,
                                        bookFormat = loaded.workspace.format,
                                        detectedEncoding = loaded.workspace.detectedEncoding,
                                        encodingFallbackUsed = loaded.workspace.encodingFallbackUsed,
                                        bookTitle = resolvedTitle,
                                        author = loaded.document.metadata?.author,
                                        declaredLanguage = loaded.document.metadata?.declaredLanguage,
                                        outputMode = mode,
                                        chapters = chapterItems,
                                        totalBlocks = loaded.document.blocks.size,
                                        failedBlocks = rehydrated.failedCount,
                                        restoredBlocksCount = rehydrated.reusableRecords.size +
                                            rehydrated.flaggedRecords.size,
                                        cacheHitsCount = rehydrated.cacheHitCount,
                                        glossaryEntries = glossary,
                                        glossaryCandidates = candidates,
                                        importReport = loaded.importReport,
                                    ),
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                _state.value = EpubUiState(phase = EpubPhase.EMPTY, outputMode = mode, glossaryEntries = preservedGlossary)
                throw e
            } catch (_: Throwable) {
                _state.value = EpubUiState(
                    phase = EpubPhase.EMPTY,
                    outputMode = mode,
                    glossaryEntries = preservedGlossary,
                    error = Messages.epub(EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Book intake failed")),
                )
            } finally {
                if (activeCancelFlag === cancelFlag) activeCancelFlag = null
            }
        }
    }

    fun onLanguagePairChanged() {
        if (_state.value.busy) return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val selectedSkillId = _state.value.selectedCloudSkillId
        if (selectedSkillId != null) {
            val activeSpec = findActiveSkillSpec(selectedSkillId)
            val mismatched = activeSpec == null ||
                (activeSpec.targetOnly != null && activeSpec.targetOnly != docPair.target)
            if (mismatched) {
                _state.update {
                    it.copy(
                        selectedCloudSkillId = null,
                        highTokenCloudSkillConfirmed = false,
                    )
                }
            }
        }
        val book = currentBook
        if (book == null) {
            refreshGlossary()
            return
        }
        val mode = _state.value.outputMode
        val selected = _state.value.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }.toSet()
        scope.launch(defaultDispatcher) {
            val (glossary, rehydrated) = withContext(ioDispatcher) {
                val entries = persistence.loadGlossaryEntries(docPair)
                val state = persistence.rehydrateLoadedBook(
                    book = book,
                    pair = docPair,
                    mode = mode,
                    selectedChapterPaths = selected,
                    nowMs = clockMs(),
                    glossaryEntries = entries,
                )
                entries to state
            }
            if (currentBook !== book || _state.value.busy) return@launch
            applyRehydratedState(docPair, glossary, rehydrated)
            val candidates = computeGlossaryCandidates(book, docPair, glossary)
            _state.update { current ->
                recomputeProgress(
                    current.copy(
                        phase = if (
                            rehydrated.reusableRecords.isNotEmpty() ||
                            rehydrated.flaggedRecords.isNotEmpty()
                        ) {
                            EpubPhase.TRANSLATED
                        } else {
                            EpubPhase.READY
                        },
                        failedBlocks = rehydrated.failedCount,
                        restoredBlocksCount = rehydrated.reusableRecords.size + rehydrated.flaggedRecords.size,
                        cacheHitsCount = rehydrated.cacheHitCount,
                        glossaryEntries = glossary,
                        glossaryCandidates = candidates,
                        glossaryStatus = null,
                        stopped = false,
                        truncated = false,
                        error = null,
                    ),
                )
            }
        }
    }

    fun refreshGlossary() {
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val book = currentBook
        scope.launch(defaultDispatcher) {
            val glossary = withContext(ioDispatcher) {
                persistence.loadGlossaryEntries(docPair)
            }
            synchronized(recordsLock) {
                if (recordsPair == null || recordsPair == docPair) {
                    activeGlossary = glossary
                }
            }
            val candidates = book?.let { computeGlossaryCandidates(it, docPair, glossary) }.orEmpty()
            _state.update { current ->
                current.copy(
                    glossaryEntries = glossary,
                    glossaryCandidates = candidates,
                )
            }
        }
    }

    fun saveGlossaryEntry(
        id: String?,
        sourceTerm: String,
        targetTerm: String,
        caseSensitive: Boolean,
    ) {
        val cleanSource = sourceTerm.trim()
        val cleanTarget = targetTerm.trim()
        if (cleanSource.isEmpty() || cleanTarget.isEmpty() || _state.value.busy) return

        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val entry = GlossaryEntry(
            id = id?.takeIf { it.isNotBlank() }
                ?: GlossaryKeys.entryId(docPair.source, docPair.target, cleanSource),
            sourceTerm = cleanSource,
            targetTerm = cleanTarget,
            sourceLang = docPair.source.trim(),
            targetLang = docPair.target.trim(),
            caseSensitive = caseSensitive,
            updatedAtMs = clockMs(),
        )
        scope.launch(defaultDispatcher) {
            reloadGlossaryAndRehydrate(docPair, nextStatus = null) {
                persistence.upsertGlossaryEntry(entry)
            }
        }
    }

    fun deleteGlossaryEntry(id: String) {
        if (id.isBlank() || _state.value.busy) return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        scope.launch(defaultDispatcher) {
            reloadGlossaryAndRehydrate(docPair, nextStatus = null) {
                persistence.deleteGlossaryEntry(id)
            }
        }
    }

    fun exportGlossaryJson(): String {
        val uiPair = pairProvider()
        val entries = synchronized(recordsLock) {
            if (activeGlossary.isNotEmpty()) activeGlossary else _state.value.glossaryEntries
        }
        return GlossaryJsonCodec.encode(uiPair.source, uiPair.target, entries)
    }

    fun suggestedGlossaryFileName(): String {
        val uiPair = pairProvider()
        val src = uiPair.source.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "src" }
        val tgt = uiPair.target.trim().replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "tgt" }
        return "skimlingo_glossary_${src}_${tgt}.json"
    }

    fun importGlossaryJson(rawJson: String) {
        if (_state.value.busy) return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        when (
            val decoded = GlossaryJsonCodec.decode(
                rawJson = rawJson,
                defaultSourceLang = docPair.source,
                defaultTargetLang = docPair.target,
                nowMs = clockMs(),
            )
        ) {
            is GlossaryJsonDecodeResult.Failure -> {
                _state.update {
                    it.copy(
                        glossaryStatus = null,
                        error = UiText(R.string.epub_glossary_import_failed),
                    )
                }
            }
            is GlossaryJsonDecodeResult.Success -> {
                val activeEntries = decoded.entries.filter {
                    it.sourceLang.equals(docPair.source.trim(), ignoreCase = true) &&
                        it.targetLang.equals(docPair.target.trim(), ignoreCase = true)
                }
                scope.launch(defaultDispatcher) {
                    reloadGlossaryAndRehydrate(
                        docPair = docPair,
                        nextStatus = UiText(R.string.epub_glossary_imported, listOf(decoded.entries.size)),
                    ) {
                        for (entry in decoded.entries) {
                            persistence.upsertGlossaryEntry(entry)
                        }
                    }
                    if (activeEntries.isEmpty()) {
                        _state.update {
                            it.copy(
                                glossaryStatus = UiText(
                                    R.string.epub_glossary_imported,
                                    listOf(decoded.entries.size),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    fun notifyGlossaryExported(count: Int) {
        _state.update {
            it.copy(
                glossaryStatus = UiText(R.string.epub_glossary_exported, listOf(count)),
                error = null,
            )
        }
    }

    fun notifyGlossaryIoError() {
        _state.update {
            it.copy(
                glossaryStatus = null,
                error = UiText(R.string.epub_glossary_io_error),
            )
        }
    }

    private suspend fun reloadGlossaryAndRehydrate(
        docPair: DocumentLanguagePair,
        nextStatus: UiText?,
        mutate: suspend () -> Unit,
    ) {
        val book = currentBook
        val mode = _state.value.outputMode
        val selected = _state.value.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }.toSet()
        val (glossary, rehydrated) = withContext(ioDispatcher) {
            mutate()
            val entries = persistence.loadGlossaryEntries(docPair)
            val state = if (book != null) {
                persistence.rehydrateLoadedBook(
                    book = book,
                    pair = docPair,
                    mode = mode,
                    selectedChapterPaths = selected,
                    nowMs = clockMs(),
                    glossaryEntries = entries,
                )
            } else {
                null
            }
            entries to state
        }
        if (rehydrated != null && currentBook === book) {
            applyRehydratedState(docPair, glossary, rehydrated)
        } else {
            synchronized(recordsLock) {
                activeGlossary = glossary
            }
        }
        val candidates = if (book != null && currentBook === book) {
            computeGlossaryCandidates(book, docPair, glossary)
        } else {
            emptyList()
        }
        _state.update { current ->
            if (rehydrated != null && currentBook === book) {
                recomputeProgress(
                    current.copy(
                        phase = if (
                            rehydrated.reusableRecords.isNotEmpty() ||
                            rehydrated.flaggedRecords.isNotEmpty()
                        ) {
                            EpubPhase.TRANSLATED
                        } else {
                            EpubPhase.READY
                        },
                        failedBlocks = rehydrated.failedCount,
                        restoredBlocksCount = rehydrated.reusableRecords.size + rehydrated.flaggedRecords.size,
                        cacheHitsCount = rehydrated.cacheHitCount,
                        glossaryEntries = glossary,
                        glossaryCandidates = candidates,
                        glossaryStatus = nextStatus,
                        error = null,
                    ),
                )
            } else {
                current.copy(
                    glossaryEntries = glossary,
                    glossaryCandidates = candidates,
                    glossaryStatus = nextStatus,
                    error = null,
                )
            }
        }
    }

    fun setOutputMode(mode: EpubOutputMode) {
        if (_state.value.busy) return
        _state.update { current ->
            val updated = current.copy(outputMode = mode, error = null)
            updated.copy(suggestedExportFileName = computeSuggestedExportFileName(updated))
        }
    }

    fun setCloudSkill(skillId: String?, highTokenConfirmed: Boolean = false) {
        if (_state.value.busy) return
        _state.update { current ->
            current.copy(
                selectedCloudSkillId = skillId,
                highTokenCloudSkillConfirmed = highTokenConfirmed,
                cloudSkillStatus = null,
                cloudPause = null,
                error = null,
            )
        }
    }

    fun refreshUserCloudSkills() {
        val store = userSkillStore ?: return
        scope.launch(defaultDispatcher) {
            val specs = withContext(ioDispatcher) { store.listSpecs() }
            val currentTarget = pairProvider().target
            _state.update { current ->
                val activeId = current.selectedCloudSkillId
                val activeCustomMissingOrInvalid = activeId != null &&
                    activeId.startsWith(UserCloudSkillValidator.CUSTOM_ID_PREFIX) &&
                    specs.none {
                        it.id == activeId && (it.targetOnly == null || it.targetOnly == currentTarget)
                    }
                current.copy(
                    userCloudSkills = specs,
                    selectedCloudSkillId = if (activeCustomMissingOrInvalid) null else activeId,
                    highTokenCloudSkillConfirmed = if (activeCustomMissingOrInvalid) {
                        false
                    } else {
                        current.highTokenCloudSkillConfirmed
                    },
                )
            }
        }
    }

    fun importUserCloudSkill(rawBytes: ByteArray, fileName: String?) {
        if (_state.value.busy) return
        val store = userSkillStore ?: return
        scope.launch(defaultDispatcher) {
            val outcome = withContext(ioDispatcher) {
                when (val validated = UserCloudSkillValidator.validate(rawBytes, fileName)) {
                    is UserSkillValidationResult.Invalid ->
                        UserSkillImportResult.ValidationFailed(validated.code, validated.detail)
                    is UserSkillValidationResult.Valid ->
                        store.importSkill(validated.skill)
                }
            }
            val updatedSpecs = withContext(ioDispatcher) { store.listSpecs() }
            _state.update { current ->
                if (current.busy) return@update current
                val status = when (outcome) {
                    is UserSkillImportResult.Imported ->
                        UiText(R.string.cloud_skill_imported, listOf(outcome.spec.label))
                    is UserSkillImportResult.LimitReached ->
                        UiText(R.string.cloud_skill_error_limit, listOf(outcome.maxSkills))
                    is UserSkillImportResult.IoFailed ->
                        UiText(R.string.cloud_skill_error_io)
                    is UserSkillImportResult.ValidationFailed -> when (outcome.code) {
                        UserSkillValidationErrorCode.UNSUPPORTED_EXTENSION ->
                            UiText(R.string.cloud_skill_error_extension)
                        UserSkillValidationErrorCode.TOO_LARGE_BYTES ->
                            UiText(R.string.cloud_skill_error_too_large)
                        else ->
                            UiText(R.string.cloud_skill_error_invalid, listOf(outcome.detail))
                    }
                }
                current.copy(
                    userCloudSkills = updatedSpecs,
                    cloudSkillStatus = status,
                )
            }
        }
    }

    fun deleteUserCloudSkill(skillId: String) {
        if (_state.value.busy) return
        val store = userSkillStore ?: return
        scope.launch(defaultDispatcher) {
            val deleted = withContext(ioDispatcher) { store.deleteSkill(skillId) }
            val updatedSpecs = withContext(ioDispatcher) { store.listSpecs() }
            _state.update { current ->
                if (current.busy) return@update current
                val clearedSelection = current.selectedCloudSkillId == skillId
                current.copy(
                    userCloudSkills = updatedSpecs,
                    selectedCloudSkillId = if (clearedSelection) null else current.selectedCloudSkillId,
                    highTokenCloudSkillConfirmed = if (clearedSelection) {
                        false
                    } else {
                        current.highTokenCloudSkillConfirmed
                    },
                    cloudSkillStatus = if (deleted) {
                        UiText(R.string.cloud_skill_deleted)
                    } else {
                        current.cloudSkillStatus
                    },
                )
            }
        }
    }

    fun notifyUserCloudSkillTooLarge() {
        _state.update { current ->
            current.copy(cloudSkillStatus = UiText(R.string.cloud_skill_error_too_large))
        }
    }

    fun notifyUserCloudSkillIoError() {
        _state.update { current ->
            current.copy(cloudSkillStatus = UiText(R.string.cloud_skill_error_io))
        }
    }

    private fun findActiveSkillSpec(skillId: String?): CloudSkillSpec? {
        if (skillId.isNullOrEmpty()) return null
        return CloudSkillCatalog.findById(skillId)
            ?: _state.value.userCloudSkills.firstOrNull { it.id == skillId }
            ?: userSkillStore?.findSpec(skillId)
    }

    fun toggleChapter(chapterPath: String) {
        if (_state.value.busy) return
        _state.update { current ->
            val updatedChapters = current.chapters.map { ch ->
                if (ch.path == chapterPath && ch.blockCount > 0) ch.copy(selected = !ch.selected) else ch
            }
            recomputeProgress(current.copy(chapters = updatedChapters, error = null))
        }
    }

    fun selectAllChapters(selected: Boolean) {
        if (_state.value.busy) return
        _state.update { current ->
            val updatedChapters = current.chapters.map { ch ->
                if (ch.blockCount > 0) ch.copy(selected = selected) else ch
            }
            recomputeProgress(current.copy(chapters = updatedChapters, error = null))
        }
    }

    fun translateOrStop() {
        if (_state.value.isTranslatingActive) {
            stopTranslation()
            return
        }
        if (_state.value.busy) return
        val book = currentBook ?: return
        val selectedChapters = _state.value.chapters
            .filter { it.selected && it.blockCount > 0 }
            .map { it.path }
            .toSet()
        if (selectedChapters.isEmpty()) return
        pausedRetranslateBlockId = null

        val cloudRun = cloudSession?.isCloudMode() == true
        val hasTranslatorBackend = cloudRun ||
            providerFactory?.invoke() != null || translatorFactory() != null
        if (!hasTranslatorBackend) return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val outputMode = _state.value.outputMode
        val selectedSkillId = _state.value.selectedCloudSkillId
        val highTokenSkillConfirmed = _state.value.highTokenCloudSkillConfirmed

        val existingSnapshot: LinkedHashMap<BlockId, TranslationRecord> = synchronized(recordsLock) {
            if (recordsPair != docPair) {
                records.clear()
                segmentStates.clear()
                recordsPair = docPair
                currentJobId = null
                segmentAttempts.clear()
            }
            LinkedHashMap(
                records.filterValues {
                    it.documentId == book.document.id &&
                        it.sourceRevision == book.document.sourceRevision &&
                        it.pair == docPair &&
                        it.status == BlockStatus.COMPLETED
                },
            )
        }

        val cancelFlag = AtomicBoolean(false)
        val stopSignal = MutableStateFlow(false)
        val userPausedSignal = MutableStateFlow(false)
        activeCancelFlag = cancelFlag
        activeStopSignal = stopSignal
        activeUserPausedSignal = userPausedSignal
        activeTranslator = null
        etaEstimator.reset()

        val initialChapterTitle = findActiveChapterTitle(book, selectedChapters, existingSnapshot)

        _state.update { current ->
            recomputeProgress(
                current.copy(
                    phase = EpubPhase.TRANSLATING,
                    stopped = false,
                    truncated = false,
                    failedBlocks = 0,
                    activePreview = "",
                    activeChapterTitle = initialChapterTitle,
                    exportStats = null,
                    exportedFileName = null,
                    exportWarningCount = 0,
                    thermalCooldownRemainingMs = null,
                    thermalPauseCount = 0,
                    estimatedRemainingMs = null,
                    averageBlockMs = null,
                    error = null,
                    cloudPause = null,
                ),
            )
        }

        activeJob = scope.launch(defaultDispatcher) {
            var resolvedJobId: String? = null
            var runTranslator: DocumentTranslator? = null
            try {
                // WP-06B: Cloud run uses book-scoped glossary,
                // cloudJobId identity, cache-disabled persistence,
                // and the job-start consent gate (I2/I6/I8). Local
                // run is byte-identical to before.
                var cloudPauseReason: String? = null
                val cloudDigest = if (cloudRun) {
                    val bookEntries = withContext(ioDispatcher) {
                        cloudPersistence.loadBookGlossaryEntries(
                            book.workspace.sourceSha256,
                            docPair,
                        )
                    }.map { it.toGlossaryEntry() }
                    when (
                        val start = cloudSession?.jobStart(
                            pair = docPair,
                            glossary = bookEntries,
                            skillId = selectedSkillId,
                            highTokenSkillConfirmed = highTokenSkillConfirmed,
                        )
                    ) {
                        is CloudJobStart.Ready -> start.digest to bookEntries
                        is CloudJobStart.Paused -> {
                            cloudPauseReason = start.reason.name
                            null
                        }
                        null -> {
                            cloudPauseReason = "CONSENT_INVALID"
                            null
                        }
                    }
                } else {
                    null
                }
                if (cloudRun && cloudDigest == null) {
                    _state.update { current ->
                        recomputeProgress(
                            current.copy(
                                phase = EpubPhase.READY,
                                cloudPause = CloudPauseUi(
                                    reason = cloudPauseReason ?: "CONSENT_INVALID",
                                    requestId = null,
                                ),
                            ),
                        )
                    }
                    return@launch
                }
                val (glossarySnapshot, rehydrated) = withContext(ioDispatcher) {
                    if (cloudRun && cloudDigest != null) {
                        val entries = cloudDigest.second
                        val state = cloudPersistence.rehydrateLoadedBook(
                            book = book,
                            pair = docPair,
                            mode = outputMode,
                            selectedChapterPaths = selectedChapters,
                            nowMs = clockMs(),
                            glossaryEntries = entries,
                            jobIdOverride = TranslationCacheKeys.cloudJobId(
                                bookSha256 = book.workspace.sourceSha256,
                                sourceLang = docPair.source,
                                targetLang = docPair.target,
                                engineIdentityDigest = cloudDigest.first,
                            ),
                        )
                        entries to state
                    } else {
                        val entries = persistence.loadGlossaryEntries(docPair)
                        val state = persistence.rehydrateLoadedBook(
                            book = book,
                            pair = docPair,
                            mode = outputMode,
                            selectedChapterPaths = selectedChapters,
                            nowMs = clockMs(),
                            glossaryEntries = entries,
                        )
                        entries to state
                    }
                }
                resolvedJobId = rehydrated.jobId
                synchronized(recordsLock) {
                    activeGlossary = glossarySnapshot
                    currentJobId = rehydrated.jobId
                    for ((blockId, rec) in rehydrated.reusableRecords) {
                        if (blockId !in existingSnapshot) {
                            existingSnapshot[blockId] = rec
                        }
                        if (blockId !in records) {
                            records[blockId] = rec
                        }
                    }
                    for ((blockId, rec) in rehydrated.flaggedRecords) {
                        if (blockId !in existingSnapshot) {
                            existingSnapshot[blockId] = rec
                        }
                        if (blockId !in records) {
                            records[blockId] = rec
                        }
                    }
                    for ((blockId, seg) in rehydrated.segmentsByBlock) {
                        if (blockId !in segmentStates) {
                            segmentStates[blockId] = seg
                        }
                    }
                    for ((blockId, count) in rehydrated.segmentAttempts) {
                        if (blockId !in segmentAttempts) {
                            segmentAttempts[blockId] = count
                        }
                    }
                }
                val droppedLock = Any()
                val droppedTerms = mutableListOf<String>()
                val docTranslator = if (cloudRun) {
                    // Cloud glossary goes into the prompt (WP-05);
                    // no placeholder wrap, no Local fallback (I1).
                    cloudSession?.provider(
                        bookSha256 = book.workspace.sourceSha256,
                        jobId = rehydrated.jobId,
                        glossary = glossarySnapshot,
                        onPause = { pause ->
                            stopSignal.value = true
                            _state.update { current ->
                                current.copy(
                                    cloudPause = CloudPauseUi(
                                        reason = pause.reason.name,
                                        requestId = pause.requestId,
                                    ),
                                )
                            }
                        },
                        skillId = selectedSkillId,
                        highTokenSkillConfirmed = highTokenSkillConfirmed,
                    )?.let { SequentialDocumentTranslator(it) }
                } else {
                    resolveTranslator(glossarySnapshot) { dropped ->
                        synchronized(droppedLock) { droppedTerms.addAll(dropped) }
                    }
                }
                if (docTranslator == null) {
                    _state.update { current ->
                        recomputeProgress(
                            current.copy(
                                phase = if (existingSnapshot.isNotEmpty()) EpubPhase.TRANSLATED else EpubPhase.READY,
                            ),
                        )
                    }
                    return@launch
                }
                runTranslator = docTranslator
                activeTranslator = docTranslator
                if (cancelFlag.get() || stopSignal.value) {
                    docTranslator.cancel()
                }
                val glossaryKeepTerms = glossarySnapshot.mapNotNull {
                    it.targetTerm.trim().takeIf(String::isNotEmpty)
                }.toSet()
                val resumedChapterTitle = findActiveChapterTitle(book, selectedChapters, existingSnapshot)
                val startedUiState = _state.updateAndGetCompat { current ->
                    recomputeProgress(
                        current.copy(
                            restoredBlocksCount = rehydrated.reusableRecords.size + rehydrated.flaggedRecords.size,
                            cacheHitsCount = rehydrated.cacheHitCount,
                            activeChapterTitle = resumedChapterTitle,
                        ),
                    )
                }
                serviceHost.onTranslationStarted(notificationSnapshot(startedUiState))

                val blocksToTranslateCount = book.document.blocks.count { block ->
                    val chapterPath = book.chapterPathFor(block)
                    chapterPath.isNotEmpty() &&
                        chapterPath in selectedChapters &&
                        block.id !in existingSnapshot
                }

                suspend fun persistJobSnapshot(jobStatus: BookJobStatus) {
                    val completedNow = synchronized(recordsLock) {
                        records.values.count { it.status == BlockStatus.COMPLETED }
                    }
                    val failedNow = synchronized(recordsLock) {
                        segmentStates.values.count { it.status == SegmentStatus.FAILED }
                    }
                    val flaggedNow = synchronized(recordsLock) {
                        segmentStates.values.count { it.status == SegmentStatus.FLAGGED }
                    }
                    withContext(NonCancellable + ioDispatcher) {
                        persistence.saveLoadedJobProgress(
                            jobId = rehydrated.jobId,
                            book = book,
                            pair = docPair,
                            mode = outputMode,
                            selectedChapters = selectedChapters,
                            completedBlocks = completedNow,
                            failedBlocks = failedNow,
                            flaggedBlocks = flaggedNow,
                            status = jobStatus,
                            nowMs = clockMs(),
                        )
                    }
                }

                persistJobSnapshot(BookJobStatus.RUNNING)

                if (blocksToTranslateCount > 0 &&
                    (
                        awaitUserPauseIfNeeded(cancelFlag, stopSignal, userPausedSignal) { userPaused ->
                            persistJobSnapshot(
                                if (userPaused) BookJobStatus.PAUSED_USER else BookJobStatus.RUNNING,
                            )
                        } ||
                            awaitThermalCooldownIfNeeded(cancelFlag, stopSignal) { thermalPaused ->
                                persistJobSnapshot(
                                    if (thermalPaused) BookJobStatus.PAUSED_THERMAL else BookJobStatus.RUNNING,
                                )
                            }
                        )
                ) {
                    persistJobSnapshot(BookJobStatus.STOPPED)
                    _state.update { current ->
                        val completedCount = synchronized(recordsLock) {
                            records.values.count { it.status == BlockStatus.COMPLETED }
                        }
                        recomputeProgress(
                            current.copy(
                                phase = if (completedCount > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                                stopped = true,
                                thermalCooldownRemainingMs = null,
                                activePreview = "",
                                activeChapterTitle = null,
                            ),
                        )
                    }
                    return@launch
                }

                var processedInRun = 0
                var blockStartMs = clockMs()
                val result = bookPipeline.translateBook(
                    book = book,
                    translator = docTranslator,
                    pair = docPair,
                    selectedChapterPaths = selectedChapters,
                    existingRecords = existingSnapshot,
                    onPartialText = { _, partial ->
                        _state.update { it.copy(activePreview = partial) }
                    },
                    onRecord = BlockRecordSink { record ->
                        val blockElapsedMs = (clockMs() - blockStartMs).coerceAtLeast(0L)
                        val blockDroppedTerms = synchronized(droppedLock) {
                            droppedTerms.toList().also { droppedTerms.clear() }
                        }
                        val prevAttempts = synchronized(recordsLock) {
                            records[record.blockId] = record
                            segmentAttempts[record.blockId] ?: 0
                        }
                        val qaFlags = if (record.status == BlockStatus.COMPLETED) {
                            book.document.blocks.firstOrNull { it.id == record.blockId }?.let { block ->
                                val report = TranslationQaEvaluator.evaluate(
                                    block = block,
                                    record = record,
                                    pair = docPair,
                                    keepTerms = glossaryKeepTerms,
                                )
                                val reasons = if (blockDroppedTerms.isNotEmpty()) {
                                    (report.reasons + QaFlagReason.GLOSSARY_TOKEN_DROPPED).distinct()
                                } else {
                                    report.reasons
                                }
                                QaFlagsCodec.encode(reasons)
                            }
                        } else {
                            null
                        }
                        val savedSegment = withContext(NonCancellable + ioDispatcher) {
                            (if (cloudRun) cloudPersistence else persistence)
                                .persistLoadedBlockOutcome(
                                jobId = rehydrated.jobId,
                                book = book,
                                record = record,
                                previousAttempts = prevAttempts,
                                qaFlags = qaFlags,
                                nowMs = clockMs(),
                                glossaryEntries = glossarySnapshot,
                            )
                        }
                        if (savedSegment != null) {
                            synchronized(recordsLock) {
                                segmentAttempts[record.blockId] = savedSegment.attempts
                                segmentStates[record.blockId] = savedSegment
                            }
                        }
                        if (cloudRun &&
                            record.status == BlockStatus.COMPLETED
                        ) {
                            // Persist-then-complete (I5).
                            withContext(NonCancellable + ioDispatcher) {
                                cloudSession?.confirmPersisted()
                            }
                        }
                        processedInRun++
                        if (record.status == BlockStatus.COMPLETED || record.status == BlockStatus.FAILED) {
                            etaEstimator.recordBlockDurationMs(blockElapsedMs)
                        }
                        val currentChapterLabel = chapterLabelForBlock(book, record.blockId)
                        val updatedState = _state.updateAndGetCompat { current ->
                            recomputeProgress(current.copy(activeChapterTitle = currentChapterLabel))
                        }
                        serviceHost.onTranslationUpdated(notificationSnapshot(updatedState))
                        if (!cancelFlag.get() && !stopSignal.value && processedInRun < blocksToTranslateCount) {
                            val stoppedWhilePaused = awaitUserPauseIfNeeded(
                                cancelFlag,
                                stopSignal,
                                userPausedSignal,
                            ) { userPaused ->
                                persistJobSnapshot(
                                    if (userPaused) BookJobStatus.PAUSED_USER else BookJobStatus.RUNNING,
                                )
                            }
                            if (!stoppedWhilePaused) {
                                awaitThermalCooldownIfNeeded(cancelFlag, stopSignal) { thermalPaused ->
                                    persistJobSnapshot(
                                        if (thermalPaused) BookJobStatus.PAUSED_THERMAL else BookJobStatus.RUNNING,
                                    )
                                }
                            }
                        }
                        blockStartMs = clockMs()
                    },
                )

                synchronized(recordsLock) {
                    for (record in result.records) {
                        records[record.blockId] = record
                    }
                }

                val failedCount = synchronized(recordsLock) {
                    segmentStates.values.count { it.status == SegmentStatus.FAILED }
                }
                val completedCount = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.COMPLETED }
                }
                val errorText = if (!result.cancelled && failedCount > 0) {
                    result.firstFailure?.let { Messages.translationFailure(it) }
                } else {
                    null
                }
                val wasStopped = result.cancelled || stopSignal.value
                val finalJobStatus = when {
                    wasStopped -> BookJobStatus.STOPPED
                    failedCount > 0 -> BookJobStatus.FAILED
                    else -> BookJobStatus.COMPLETED
                }
                persistJobSnapshot(finalJobStatus)

                _state.update { current ->
                    recomputeProgress(
                        current.copy(
                            phase = if (completedCount > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                            failedBlocks = failedCount,
                            truncated = result.truncated,
                            stopped = wasStopped,
                            thermalCooldownRemainingMs = null,
                            activePreview = "",
                            activeChapterTitle = null,
                            error = errorText,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                resolvedJobId?.let { jobId ->
                    val completedNow = synchronized(recordsLock) {
                        records.values.count { it.status == BlockStatus.COMPLETED }
                    }
                    val failedNow = synchronized(recordsLock) {
                        segmentStates.values.count { it.status == SegmentStatus.FAILED }
                    }
                    val flaggedNow = synchronized(recordsLock) {
                        segmentStates.values.count { it.status == SegmentStatus.FLAGGED }
                    }
                    withContext(NonCancellable + ioDispatcher) {
                        persistence.saveLoadedJobProgress(
                            jobId = jobId,
                            book = book,
                            pair = docPair,
                            mode = outputMode,
                            selectedChapters = selectedChapters,
                            completedBlocks = completedNow,
                            failedBlocks = failedNow,
                            flaggedBlocks = flaggedNow,
                            status = BookJobStatus.STOPPED,
                            nowMs = clockMs(),
                        )
                    }
                }
                _state.update { current ->
                    val completed = synchronized(recordsLock) {
                        records.values.count { it.status == BlockStatus.COMPLETED }
                    }
                    recomputeProgress(
                        current.copy(
                            phase = if (completed > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                            stopped = true,
                            thermalCooldownRemainingMs = null,
                            activePreview = "",
                            activeChapterTitle = null,
                        ),
                    )
                }
                throw e
            } catch (_: Throwable) {
                resolvedJobId?.let { jobId ->
                    val completedNow = synchronized(recordsLock) {
                        records.values.count { it.status == BlockStatus.COMPLETED }
                    }
                    val failedNow = synchronized(recordsLock) {
                        segmentStates.values.count { it.status == SegmentStatus.FAILED }
                    }
                    val flaggedNow = synchronized(recordsLock) {
                        segmentStates.values.count { it.status == SegmentStatus.FLAGGED }
                    }
                    withContext(NonCancellable + ioDispatcher) {
                        persistence.saveLoadedJobProgress(
                            jobId = jobId,
                            book = book,
                            pair = docPair,
                            mode = outputMode,
                            selectedChapters = selectedChapters,
                            completedBlocks = completedNow,
                            failedBlocks = failedNow,
                            flaggedBlocks = flaggedNow,
                            status = BookJobStatus.FAILED,
                            nowMs = clockMs(),
                        )
                    }
                }
                _state.update { current ->
                    val completed = synchronized(recordsLock) {
                        records.values.count { it.status == BlockStatus.COMPLETED }
                    }
                    recomputeProgress(
                        current.copy(
                            phase = if (completed > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                            thermalCooldownRemainingMs = null,
                            activePreview = "",
                            activeChapterTitle = null,
                            error = Messages.epub(
                                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "EPUB translation failed"),
                            ),
                        ),
                    )
                }
            } finally {
                serviceHost.onTranslationFinished()
                if (runTranslator != null && activeTranslator === runTranslator) activeTranslator = null
                if (activeUserPausedSignal === userPausedSignal) activeUserPausedSignal = null
                if (activeStopSignal === stopSignal) activeStopSignal = null
                if (activeCancelFlag === cancelFlag) activeCancelFlag = null
            }
        }
    }

    fun exportBook(
        exportedDisplayName: String = suggestedExportFileName(),
        runExport: suspend (
            book: LoadedEpubBook,
            records: Collection<TranslationRecord>,
            options: EpubExportOptions,
            isCancelled: () -> Boolean,
        ) -> EpubExportResult,
    ) {
        exportAnyBook(exportedDisplayName) { book, records, options, isCancelled ->
            val epubBook = book.asEpubOrNull()
                ?: return@exportAnyBook EpubExportResult.Failure(
                    EpubValidationIssue(EpubValidationErrorCode.UNSUPPORTED_FORMAT, "Expected EPUB book"),
                )
            runExport(epubBook, records, options, isCancelled)
        }
    }

    fun exportAnyBook(
        exportedDisplayName: String = suggestedExportFileName(),
        runExport: suspend (
            book: LoadedBook,
            records: Collection<TranslationRecord>,
            options: EpubExportOptions,
            isCancelled: () -> Boolean,
        ) -> EpubExportResult,
    ) {
        if (!_state.value.canExport) return
        val book = currentBook ?: return
        val (recordsSnapshot, flaggedIds) = synchronized(recordsLock) {
            val flagged = segmentStates.values
                .filter { it.status == SegmentStatus.FLAGGED && !it.translation.isNullOrBlank() }
                .map { it.blockId }
                .toSet()
            records.values.toList() to flagged
        }
        val mode = _state.value.outputMode
        val options = EpubExportOptions(
            mode = mode,
            targetLanguageTag = pairProvider().target,
            flaggedBlockIds = flaggedIds,
        )

        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        _state.update {
            it.copy(
                phase = EpubPhase.EXPORTING,
                error = null,
            )
        }

        activeJob = scope.launch(defaultDispatcher) {
            try {
                val outcome = withContext(ioDispatcher) {
                    runExport(book, recordsSnapshot, options) { cancelFlag.get() }
                }
                when (outcome) {
                    is EpubExportResult.Success -> {
                        _state.update {
                            it.copy(
                                phase = EpubPhase.EXPORTED,
                                exportedFileName = exportedDisplayName,
                                exportStats = outcome.stats,
                                exportWarningCount = outcome.warnings.size,
                                error = null,
                            )
                        }
                    }
                    is EpubExportResult.Failure -> {
                        val completedCount = synchronized(recordsLock) {
                            records.values.count { r -> r.status == BlockStatus.COMPLETED }
                        }
                        _state.update {
                            it.copy(
                                phase = if (completedCount > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                                error = Messages.epub(outcome.issue),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                val completedCount = synchronized(recordsLock) {
                    records.values.count { r -> r.status == BlockStatus.COMPLETED }
                }
                _state.update {
                    it.copy(
                        phase = if (completedCount > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                    )
                }
                throw e
            } catch (_: Throwable) {
                val completedCount = synchronized(recordsLock) {
                    records.values.count { r -> r.status == BlockStatus.COMPLETED }
                }
                _state.update {
                    it.copy(
                        phase = if (completedCount > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                        error = Messages.epub(EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "EPUB export failed")),
                    )
                }
            } finally {
                if (activeCancelFlag === cancelFlag) activeCancelFlag = null
            }
        }
    }

    fun pauseTranslation() {
        if (!_state.value.isTranslatingActive) return
        activeUserPausedSignal?.value = true
    }

    /** WP-06B explicit Cloud retry (I5); user action only. */
    fun retryCloudPause() {
        val pause = _state.value.cloudPause ?: return
        val retryBlockId = pausedRetranslateBlockId
        pausedRetranslateBlockId = null
        cloudSession?.retry(
            CloudPause(
                reason = runCatching {
                    ai.voxnexus.mt.demo.cloud.CloudPauseReason
                        .valueOf(pause.reason)
                }.getOrDefault(
                    ai.voxnexus.mt.demo.cloud.CloudPauseReason
                        .OUTCOME_UNKNOWN,
                ),
                requestId = pause.requestId,
            ),
        )
        _state.update { it.copy(cloudPause = null) }
        if (retryBlockId != null) {
            retranslateSegment(retryBlockId)
        } else {
            translateOrStop()
        }
    }

    /** WP-06B explicit Cloud discard (I5); user action only. */
    fun discardCloudPause() {
        val pause = _state.value.cloudPause ?: return
        pausedRetranslateBlockId = null
        scope.launch(ioDispatcher) {
            cloudSession?.discard(
                CloudPause(
                    reason = runCatching {
                        ai.voxnexus.mt.demo.cloud.CloudPauseReason
                            .valueOf(pause.reason)
                    }.getOrDefault(
                        ai.voxnexus.mt.demo.cloud.CloudPauseReason
                            .OUTCOME_UNKNOWN,
                    ),
                    requestId = pause.requestId,
                ),
            )
        }
        _state.update { it.copy(cloudPause = null) }
    }

    fun resumeTranslation() {
        activeUserPausedSignal?.value = false
    }

    fun stopTranslation() {
        activeCancelFlag?.set(true)
        activeStopSignal?.value = true
        activeUserPausedSignal?.value = false
        activeTranslator?.cancel()
    }

    fun cancelCurrentOperation() {
        activeCancelFlag?.set(true)
        activeStopSignal?.value = true
        activeUserPausedSignal?.value = false
        activeTranslator?.cancel()
        activeJob?.cancel()
    }

    fun clearBook() {
        cancelCurrentOperation()
        pausedRetranslateBlockId = null
        val workspace = currentBook?.workspace
        currentBook = null
        synchronized(recordsLock) {
            records.clear()
            segmentStates.clear()
            recordsPair = null
            currentJobId = null
            segmentAttempts.clear()
        }
        etaEstimator.reset()
        workspace?.let { runCatching { bookWorkspaceCleaner(it) } }
        val mode = _state.value.outputMode
        val preservedGlossary = _state.value.glossaryEntries
        _state.value = applyDeviceAndEta(
            EpubUiState(phase = EpubPhase.EMPTY, outputMode = mode, glossaryEntries = preservedGlossary),
        )
    }

    fun suggestedExportFileName(): String {
        val current = _state.value
        val format = currentBook?.workspace?.format ?: current.bookFormat
        val name = current.displayName ?: currentBook?.workspace?.displayName ?: "book.${format.extension}"
        return bookPipeline.suggestedExportFileName(
            displayName = name,
            mode = current.outputMode,
            targetLanguageTag = pairProvider().target,
            format = format,
        )
    }

    fun editSegmentTranslation(blockId: BlockId, editedText: String) {
        val cleanText = editedText.trim()
        if (cleanText.isEmpty() || _state.value.busy) return
        val book = currentBook ?: return
        val block = book.document.blocks.firstOrNull { it.id == blockId } ?: return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val mode = _state.value.outputMode
        val selectedChapters = _state.value.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }

        scope.launch(defaultDispatcher) {
            val glossarySnapshot = withContext(ioDispatcher) { persistence.loadGlossaryEntries(docPair) }
            val jobId = ensureActiveJobId(book, docPair, mode, selectedChapters, glossarySnapshot)
            val savedSegment = withContext(NonCancellable + ioDispatcher) {
                persistenceForCurrentJob().markLoadedSegmentEdited(
                    jobId = jobId,
                    book = book,
                    blockId = blockId,
                    pair = docPair,
                    editedTranslation = cleanText,
                    nowMs = clockMs(),
                    glossaryEntries = glossarySnapshot,
                )
            } ?: return@launch
            val updatedRecord = TranslationRecord(
                documentId = book.document.id,
                blockId = block.id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = block.sourceHash,
                pair = docPair,
                status = BlockStatus.COMPLETED,
                translatedText = cleanText,
            )
            synchronized(recordsLock) {
                recordsPair = docPair
                records[blockId] = updatedRecord
                segmentStates[blockId] = savedSegment
            }
            saveReviewJobSnapshot(jobId, book, docPair, mode, selectedChapters)
            _state.update { current ->
                val completedNow = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.COMPLETED }
                }
                recomputeProgress(
                    current.copy(
                        phase = if (completedNow > 0) EpubPhase.TRANSLATED else current.phase,
                        error = null,
                    ),
                )
            }
        }
    }

    fun acceptFlaggedSegment(blockId: BlockId) {
        if (_state.value.busy) return
        val book = currentBook ?: return
        val block = book.document.blocks.firstOrNull { it.id == blockId } ?: return
        val existingTranslation = synchronized(recordsLock) {
            segmentStates[blockId]?.translation ?: records[blockId]?.translatedText
        }?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val mode = _state.value.outputMode
        val selectedChapters = _state.value.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }

        scope.launch(defaultDispatcher) {
            val glossarySnapshot = withContext(ioDispatcher) { persistence.loadGlossaryEntries(docPair) }
            val jobId = ensureActiveJobId(book, docPair, mode, selectedChapters, glossarySnapshot)
            val savedSegment = withContext(NonCancellable + ioDispatcher) {
                persistenceForCurrentJob().markLoadedSegmentAccepted(
                    jobId = jobId,
                    book = book,
                    blockId = blockId,
                    pair = docPair,
                    acceptedTranslation = existingTranslation,
                    nowMs = clockMs(),
                    glossaryEntries = glossarySnapshot,
                )
            } ?: return@launch
            val updatedRecord = TranslationRecord(
                documentId = book.document.id,
                blockId = block.id,
                sourceRevision = book.document.sourceRevision,
                sourceHash = block.sourceHash,
                pair = docPair,
                status = BlockStatus.COMPLETED,
                translatedText = existingTranslation,
            )
            synchronized(recordsLock) {
                recordsPair = docPair
                records[blockId] = updatedRecord
                segmentStates[blockId] = savedSegment
            }
            saveReviewJobSnapshot(jobId, book, docPair, mode, selectedChapters)
            _state.update { current ->
                val completedNow = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.COMPLETED }
                }
                recomputeProgress(
                    current.copy(
                        phase = if (completedNow > 0) EpubPhase.TRANSLATED else current.phase,
                        error = null,
                    ),
                )
            }
        }
    }

    fun acceptAllFlaggedByReason(reason: QaFlagReason) {
        if (_state.value.busy) return
        val book = currentBook ?: return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val mode = _state.value.outputMode
        val selectedChapters = _state.value.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }

        scope.launch(defaultDispatcher) {
            val jobId = ensureActiveJobId(book, docPair, mode, selectedChapters)
            val updatedSegments = withContext(NonCancellable + ioDispatcher) {
                persistenceForCurrentJob().acceptAllFlaggedByReason(
                    jobId = jobId,
                    pair = docPair,
                    reasonWireName = reason.name,
                    nowMs = clockMs(),
                )
            }
            if (updatedSegments.isEmpty()) return@launch
            val blocksById = book.document.blocks.associateBy { it.id }
            synchronized(recordsLock) {
                recordsPair = docPair
                for (seg in updatedSegments) {
                    segmentStates[seg.blockId] = seg
                    val block = blocksById[seg.blockId]
                    val tr = seg.translation
                    if (seg.status == SegmentStatus.DONE && block != null && !tr.isNullOrBlank()) {
                        records[seg.blockId] = TranslationRecord(
                            documentId = book.document.id,
                            blockId = block.id,
                            sourceRevision = book.document.sourceRevision,
                            sourceHash = block.sourceHash,
                            pair = docPair,
                            status = BlockStatus.COMPLETED,
                            translatedText = tr,
                        )
                    }
                }
            }
            saveReviewJobSnapshot(jobId, book, docPair, mode, selectedChapters)
            _state.update { current ->
                val completedNow = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.COMPLETED }
                }
                recomputeProgress(
                    current.copy(
                        phase = if (completedNow > 0) EpubPhase.TRANSLATED else current.phase,
                        error = null,
                    ),
                )
            }
        }
    }

    fun keepOriginalSegment(blockId: BlockId) {
        if (_state.value.busy) return
        val book = currentBook ?: return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val mode = _state.value.outputMode
        val selectedChapters = _state.value.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }

        scope.launch(defaultDispatcher) {
            val glossarySnapshot = withContext(ioDispatcher) { persistence.loadGlossaryEntries(docPair) }
            val jobId = ensureActiveJobId(book, docPair, mode, selectedChapters, glossarySnapshot)
            val savedSegment = withContext(NonCancellable + ioDispatcher) {
                persistenceForCurrentJob().markLoadedSegmentKeepOriginal(
                    jobId = jobId,
                    book = book,
                    blockId = blockId,
                    nowMs = clockMs(),
                    glossaryEntries = glossarySnapshot,
                )
            } ?: return@launch
            synchronized(recordsLock) {
                records.remove(blockId)
                segmentStates[blockId] = savedSegment
            }
            saveReviewJobSnapshot(jobId, book, docPair, mode, selectedChapters)
            _state.update { current ->
                val completedNow = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.COMPLETED }
                }
                recomputeProgress(
                    current.copy(
                        phase = if (completedNow > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                        error = null,
                    ),
                )
            }
        }
    }

    fun retranslateSegment(blockId: BlockId) {
        val cloudRun = cloudSession?.isCloudMode() == true
        if (_state.value.busy) return
        val book = currentBook ?: return
        val block = book.document.blocks.firstOrNull { it.id == blockId } ?: return
        val hasTranslatorBackend = cloudRun ||
            providerFactory?.invoke() != null || translatorFactory() != null
        if (!hasTranslatorBackend) return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)
        val mode = _state.value.outputMode
        val selectedChapters = _state.value.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }
        val selectedSkillId = _state.value.selectedCloudSkillId
        val highTokenSkillConfirmed = _state.value.highTokenCloudSkillConfirmed

        pausedRetranslateBlockId = null
        _state.update { it.copy(retryingBlockId = blockId, error = null, cloudPause = null) }

        activeJob = scope.launch(defaultDispatcher) {
            var nextError: UiText? = null
            var nextCloudPause: CloudPauseUi? = null
            try {
                val droppedLock = Any()
                val droppedTerms = mutableListOf<String>()
                val glossarySnapshot: List<GlossaryEntry>
                val jobId: String
                val docTranslator: DocumentTranslator
                if (cloudRun) {
                    val bookEntries = withContext(ioDispatcher) {
                        cloudPersistence.loadBookGlossaryEntries(
                            book.workspace.sourceSha256,
                            docPair,
                        )
                    }.map { it.toGlossaryEntry() }
                    val startDigest = when (
                        val start = requireNotNull(cloudSession).jobStart(
                            pair = docPair,
                            glossary = bookEntries,
                            skillId = selectedSkillId,
                            highTokenSkillConfirmed = highTokenSkillConfirmed,
                        )
                    ) {
                        is CloudJobStart.Ready -> start.digest
                        is CloudJobStart.Paused -> {
                            pausedRetranslateBlockId = blockId
                            nextCloudPause = CloudPauseUi(
                                reason = start.reason.name,
                                requestId = null,
                            )
                            return@launch
                        }
                    }
                    val targetCloudJobId = TranslationCacheKeys.cloudJobId(
                        bookSha256 = book.workspace.sourceSha256,
                        sourceLang = docPair.source,
                        targetLang = docPair.target,
                        engineIdentityDigest = startDigest,
                    )
                    val needsCloudRehydrate = synchronized(recordsLock) {
                        recordsPair != docPair || currentJobId != targetCloudJobId
                    }
                    if (needsCloudRehydrate) {
                        val rehydrated = withContext(ioDispatcher) {
                            cloudPersistence.rehydrateLoadedBook(
                                book = book,
                                pair = docPair,
                                mode = mode,
                                selectedChapterPaths = selectedChapters.toSet(),
                                nowMs = clockMs(),
                                glossaryEntries = bookEntries,
                                jobIdOverride = targetCloudJobId,
                            )
                        }
                        synchronized(recordsLock) {
                            currentJobId = rehydrated.jobId
                            recordsPair = docPair
                            activeGlossary = bookEntries
                            for ((segBlockId, seg) in rehydrated.segmentsByBlock) {
                                if (segBlockId !in segmentStates) {
                                    segmentStates[segBlockId] = seg
                                }
                            }
                            for ((segBlockId, count) in rehydrated.segmentAttempts) {
                                if (segBlockId !in segmentAttempts) {
                                    segmentAttempts[segBlockId] = count
                                }
                            }
                        }
                    }
                    glossarySnapshot = bookEntries
                    jobId = targetCloudJobId
                    withContext(ioDispatcher) {
                        requireNotNull(cloudSession).completeStaleReceivedForJob(jobId)
                    }
                    docTranslator = requireNotNull(cloudSession).provider(
                        bookSha256 = book.workspace.sourceSha256,
                        jobId = jobId,
                        glossary = glossarySnapshot,
                        onPause = { pause ->
                            pausedRetranslateBlockId = blockId
                            nextCloudPause = CloudPauseUi(
                                reason = pause.reason.name,
                                requestId = pause.requestId,
                            )
                        },
                        skillId = selectedSkillId,
                        highTokenSkillConfirmed = highTokenSkillConfirmed,
                    ).let { SequentialDocumentTranslator(it) }
                } else {
                    glossarySnapshot = withContext(ioDispatcher) { persistence.loadGlossaryEntries(docPair) }
                    jobId = ensureActiveJobId(book, docPair, mode, selectedChapters, glossarySnapshot)
                    docTranslator = resolveTranslator(glossarySnapshot) { dropped ->
                        synchronized(droppedLock) { droppedTerms.addAll(dropped) }
                    } ?: return@launch
                }
                val glossaryKeepTerms = glossarySnapshot.mapNotNull {
                    it.targetTerm.trim().takeIf(String::isNotEmpty)
                }.toSet()
                val result = bookPipeline.translateSingleBlock(
                    book = book,
                    blockId = blockId,
                    translator = docTranslator,
                    pair = docPair,
                )
                val record = result.records.firstOrNull { it.blockId == blockId }
                val cancelledOrPaused = nextCloudPause != null ||
                    record?.status == BlockStatus.CANCELLED ||
                    record?.failure?.kind == ai.voxnexus.mt.demo.document.TranslationFailureKind.CANCELLED
                if (record != null && !cancelledOrPaused) {
                    val blockDroppedTerms = synchronized(droppedLock) {
                        droppedTerms.toList().also { droppedTerms.clear() }
                    }
                    val prevAttempts = synchronized(recordsLock) {
                        recordsPair = docPair
                        records[blockId] = record
                        segmentAttempts[blockId] ?: 0
                    }
                    val qaFlags = if (record.status == BlockStatus.COMPLETED) {
                        val report = TranslationQaEvaluator.evaluate(
                            block = block,
                            record = record,
                            pair = docPair,
                            keepTerms = glossaryKeepTerms,
                        )
                        val reasons = if (blockDroppedTerms.isNotEmpty()) {
                            (report.reasons + QaFlagReason.GLOSSARY_TOKEN_DROPPED).distinct()
                        } else {
                            report.reasons
                        }
                        QaFlagsCodec.encode(reasons)
                    } else {
                        null
                    }
                    val activePersistence = if (cloudRun) cloudPersistence else persistence
                    val savedSegment = withContext(NonCancellable + ioDispatcher) {
                        activePersistence.persistLoadedBlockOutcome(
                            jobId = jobId,
                            book = book,
                            record = record,
                            previousAttempts = prevAttempts,
                            qaFlags = qaFlags,
                            nowMs = clockMs(),
                            glossaryEntries = glossarySnapshot,
                        )
                    }
                    if (savedSegment != null) {
                        synchronized(recordsLock) {
                            segmentAttempts[blockId] = savedSegment.attempts
                            segmentStates[blockId] = savedSegment
                        }
                    }
                    if (cloudRun && record.status == BlockStatus.COMPLETED) {
                        withContext(NonCancellable + ioDispatcher) {
                            cloudSession.confirmPersisted()
                        }
                    }
                    if (record.status == BlockStatus.FAILED) {
                        nextError = record.failure?.let { Messages.translationFailure(it) }
                    }
                    saveReviewJobSnapshot(jobId, book, docPair, mode, selectedChapters)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                nextError = Messages.epub(
                    EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "Segment retry failed"),
                )
            } finally {
                val completedNow = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.COMPLETED }
                }
                _state.update { current ->
                    recomputeProgress(
                        current.copy(
                            phase = if (completedNow > 0) EpubPhase.TRANSLATED else current.phase,
                            retryingBlockId = null,
                            error = nextError,
                            cloudPause = nextCloudPause ?: current.cloudPause,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun ensureActiveJobId(
        book: LoadedBook,
        docPair: DocumentLanguagePair,
        mode: EpubOutputMode,
        selectedChapters: Collection<String>,
        glossaryEntries: List<GlossaryEntry> = activeGlossary,
    ): String {
        synchronized(recordsLock) {
            if (recordsPair == docPair && currentJobId != null) {
                return currentJobId!!
            }
        }
        val rehydrated = withContext(ioDispatcher) {
            persistence.rehydrateLoadedBook(
                book = book,
                pair = docPair,
                mode = mode,
                selectedChapterPaths = selectedChapters.toSet(),
                nowMs = clockMs(),
                glossaryEntries = glossaryEntries,
            )
        }
        synchronized(recordsLock) {
            currentJobId = rehydrated.jobId
            if (recordsPair != docPair) {
                recordsPair = docPair
            }
            for ((blockId, seg) in rehydrated.segmentsByBlock) {
                if (blockId !in segmentStates) {
                    segmentStates[blockId] = seg
                }
            }
            for ((blockId, count) in rehydrated.segmentAttempts) {
                if (blockId !in segmentAttempts) {
                    segmentAttempts[blockId] = count
                }
            }
        }
        return rehydrated.jobId
    }

    private suspend fun saveReviewJobSnapshot(
        jobId: String,
        book: LoadedBook,
        docPair: DocumentLanguagePair,
        mode: EpubOutputMode,
        selectedChapters: Collection<String>,
    ) {
        val (completedNow, failedNow, flaggedNow) = synchronized(recordsLock) {
            Triple(
                records.values.count { it.status == BlockStatus.COMPLETED },
                segmentStates.values.count { it.status == SegmentStatus.FAILED },
                segmentStates.values.count { it.status == SegmentStatus.FLAGGED },
            )
        }
        val status = when {
            failedNow > 0 -> BookJobStatus.FAILED
            completedNow > 0 -> BookJobStatus.COMPLETED
            else -> BookJobStatus.READY
        }
        withContext(NonCancellable + ioDispatcher) {
            persistenceForCurrentJob().saveLoadedJobProgress(
                jobId = jobId,
                book = book,
                pair = docPair,
                mode = mode,
                selectedChapters = selectedChapters,
                completedBlocks = completedNow,
                failedBlocks = failedNow,
                flaggedBlocks = flaggedNow,
                status = status,
                nowMs = clockMs(),
            )
        }
    }

    private suspend fun awaitUserPauseIfNeeded(
        cancelFlag: AtomicBoolean,
        stopSignal: MutableStateFlow<Boolean>,
        userPausedSignal: MutableStateFlow<Boolean>,
        onUserPauseChanged: suspend (Boolean) -> Unit = {},
    ): Boolean {
        if (cancelFlag.get() || stopSignal.value) return true
        if (!userPausedSignal.value) return false

        onUserPauseChanged(true)
        val pausedUi = _state.updateAndGetCompat { current ->
            applyDeviceAndEta(
                current.copy(
                    phase = EpubPhase.PAUSED_USER,
                    thermalCooldownRemainingMs = null,
                    activePreview = "",
                ),
            )
        }
        serviceHost.onTranslationUpdated(notificationSnapshot(pausedUi))

        val (_, stopped) = combine(userPausedSignal, stopSignal) { paused, st -> paused to st }
            .first { (paused, st) -> st || !paused }
        if (stopped || cancelFlag.get()) return true

        onUserPauseChanged(false)
        val resumedUi = _state.updateAndGetCompat { current ->
            applyDeviceAndEta(
                current.copy(
                    phase = EpubPhase.TRANSLATING,
                    thermalCooldownRemainingMs = null,
                ),
            )
        }
        serviceHost.onTranslationUpdated(notificationSnapshot(resumedUi))
        return false
    }

    private suspend fun awaitThermalCooldownIfNeeded(
        cancelFlag: AtomicBoolean,
        stopSignal: MutableStateFlow<Boolean>,
        onThermalPauseChanged: suspend (Boolean) -> Unit = {},
    ): Boolean {
        if (cancelFlag.get() || stopSignal.value) return true
        val initial = deviceMonitor.state.value
        if (!initial.thermalLevel.requiresPause) return false

        onThermalPauseChanged(true)
        val pausedInitial = _state.updateAndGetCompat { current ->
            applyDeviceAndEta(
                current.copy(
                    phase = EpubPhase.PAUSED_THERMAL,
                    thermalCooldownRemainingMs = null,
                    thermalPauseCount = current.thermalPauseCount + 1,
                    activePreview = "",
                ),
                initial,
            )
        }
        serviceHost.onTranslationUpdated(notificationSnapshot(pausedInitial))

        while (true) {
            if (cancelFlag.get() || stopSignal.value) return true
            val currentSnap = deviceMonitor.state.value
            if (currentSnap.thermalLevel.requiresPause) {
                val hotUi = _state.updateAndGetCompat { state ->
                    applyDeviceAndEta(
                        state.copy(
                            phase = EpubPhase.PAUSED_THERMAL,
                            thermalCooldownRemainingMs = null,
                        ),
                        currentSnap,
                    )
                }
                serviceHost.onTranslationUpdated(notificationSnapshot(hotUi))
                val (nextSnap, stopped) = combine(deviceMonitor.state, stopSignal) { s, st -> s to st }
                    .first { (s, st) -> st || !s.thermalLevel.requiresPause }
                if (stopped || cancelFlag.get()) return true
                val cooledUi = _state.updateAndGetCompat { state -> applyDeviceAndEta(state, nextSnap) }
                serviceHost.onTranslationUpdated(notificationSnapshot(cooledUi))
            }

            if (thermalCooldownMs <= 0L) {
                break
            }

            val cooldownEndMs = clockMs() + thermalCooldownMs
            var reheated = false
            while (true) {
                if (cancelFlag.get() || stopSignal.value) return true
                val snap = deviceMonitor.state.value
                if (snap.thermalLevel.requiresPause) {
                    val spikeUi = _state.updateAndGetCompat { state ->
                        applyDeviceAndEta(state.copy(thermalCooldownRemainingMs = null), snap)
                    }
                    serviceHost.onTranslationUpdated(notificationSnapshot(spikeUi))
                    reheated = true
                    break
                }
                val remaining = cooldownEndMs - clockMs()
                if (remaining <= 0L) {
                    break
                }
                val countdownUi = _state.updateAndGetCompat { state ->
                    applyDeviceAndEta(state.copy(thermalCooldownRemainingMs = remaining), snap)
                }
                serviceHost.onTranslationUpdated(notificationSnapshot(countdownUi))
                val stepMs = minOf(remaining, thermalTickMs.coerceAtLeast(1L))
                val trigger = withTimeoutOrNull(stepMs) {
                    combine(deviceMonitor.state, stopSignal) { s, st -> s to st }
                        .first { (s, st) -> st || s.thermalLevel.requiresPause }
                }
                if (trigger != null) {
                    if (trigger.second || cancelFlag.get()) return true
                    reheated = true
                    break
                }
            }
            if (!reheated) break
        }

        if (cancelFlag.get() || stopSignal.value) return true
        onThermalPauseChanged(false)
        val resumedThermalUi = _state.updateAndGetCompat { current ->
            applyDeviceAndEta(
                current.copy(
                    phase = EpubPhase.TRANSLATING,
                    thermalCooldownRemainingMs = null,
                ),
            )
        }
        serviceHost.onTranslationUpdated(notificationSnapshot(resumedThermalUi))
        return false
    }

    private fun notificationSnapshot(ui: EpubUiState): BookTranslationNotificationState =
        BookTranslationNotificationState(
            bookTitle = ui.bookTitle?.takeIf { it.isNotBlank() } ?: ui.displayName ?: ui.bookFormat.badgeLabel,
            chapterTitle = ui.activeChapterTitle,
            completedBlocks = ui.completedBlocks,
            totalBlocks = ui.selectedTotalBlocks,
            status = when (ui.phase) {
                EpubPhase.PAUSED_USER -> BookTranslationRunStatus.PAUSED_USER
                EpubPhase.PAUSED_THERMAL -> BookTranslationRunStatus.PAUSED_THERMAL
                else -> BookTranslationRunStatus.TRANSLATING
            },
            estimatedRemainingMs = ui.estimatedRemainingMs,
            thermalCooldownRemainingMs = ui.thermalCooldownRemainingMs,
            thermalCooledDown = ui.thermalLevel.isCooledDown,
        )

    private fun findActiveChapterTitle(
        book: LoadedBook,
        selectedChapters: Set<String>,
        existingSnapshot: Map<BlockId, TranslationRecord>,
    ): String? {
        val nextPending = book.document.blocks.firstOrNull { block ->
            val chapterPath = book.chapterPathFor(block)
            chapterPath.isNotEmpty() && chapterPath in selectedChapters && block.id !in existingSnapshot
        } ?: return book.chapters.firstOrNull { it.key in selectedChapters }?.let { ch ->
            ch.label?.takeIf { it.isNotBlank() } ?: "Chapter ${ch.index + 1}"
        }
        return chapterLabelForBlock(book, nextPending.id)
    }

    private fun chapterLabelForBlock(book: LoadedBook, blockId: BlockId): String? {
        val block = book.document.blocks.firstOrNull { it.id == blockId } ?: return null
        val chapterPath = book.chapterPathFor(block)
        val chapter = book.chapters.firstOrNull { it.key == chapterPath }
            ?: return null
        return chapter.label?.takeIf { it.isNotBlank() } ?: "Chapter ${chapter.index + 1}"
    }

    private inline fun MutableStateFlow<EpubUiState>.updateAndGetCompat(
        transform: (EpubUiState) -> EpubUiState,
    ): EpubUiState {
        while (true) {
            val prev = value
            val next = transform(prev)
            if (compareAndSet(prev, next)) return next
        }
    }

    private fun applyDeviceAndEta(
        base: EpubUiState,
        snapshot: DeviceHealthSnapshot = deviceMonitor.state.value,
    ): EpubUiState {
        val activeRun = base.isTranslatingActive
        val avgMs = if (activeRun) etaEstimator.averageBlockMs else null
        val remainingBlocks = (base.selectedTotalBlocks - base.completedBlocks).coerceAtLeast(0)
        val etaMs = if (activeRun) etaEstimator.estimateRemainingMs(remainingBlocks) else null
        val advisory = if (base.hasBook) {
            EpubThermalPolicy.evaluateBatteryAdvisory(snapshot, remainingBlocks, etaMs)
        } else {
            null
        }
        return base.copy(
            thermalLevel = snapshot.thermalLevel,
            batteryPercent = snapshot.batteryPercent,
            isCharging = snapshot.isCharging,
            batteryAdvisory = advisory,
            estimatedRemainingMs = etaMs,
            averageBlockMs = avgMs,
        )
    }

    private fun recomputeProgress(base: EpubUiState): EpubUiState {
        val book = currentBook ?: return applyDeviceAndEta(base)
        val completedByChapter = HashMap<String, Int>()
        var totalCompletedSelected = 0
        val selectedPaths = base.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }.toSet()
        val chapterTitleByPath = base.chapters.associate { it.path to it.title }

        var passedCount = 0
        var flaggedCount = 0
        var editedCount = 0
        var failedCount = 0
        val rawFlagCounts = HashMap<QaFlagReason, Int>()
        val reviewItems = mutableListOf<EpubReviewItem>()

        val blocksById = book.document.blocks.associateBy { it.id }
        val segmentStatesSnapshot: Map<BlockId, SegmentStateRecord>
        val recordsSnapshot: Map<BlockId, TranslationRecord>
        val glossarySnapshot: List<GlossaryEntry>

        synchronized(recordsLock) {
            segmentStatesSnapshot = LinkedHashMap(segmentStates)
            recordsSnapshot = LinkedHashMap(records)
            glossarySnapshot = activeGlossary.toList()
            for (record in records.values) {
                if (record.status != BlockStatus.COMPLETED || record.translatedText.isNullOrBlank()) continue
                val block = blocksById[record.blockId] ?: continue
                val chapterPath = book.chapterPathFor(block)
                if (chapterPath.isEmpty()) continue
                completedByChapter[chapterPath] = (completedByChapter[chapterPath] ?: 0) + 1
                if (chapterPath in selectedPaths) {
                    totalCompletedSelected++
                }
            }

            if (segmentStates.isNotEmpty()) {
                for (seg in segmentStates.values.sortedBy { it.blockOrder }) {
                    when (seg.status) {
                        SegmentStatus.DONE -> passedCount++
                        SegmentStatus.EDITED -> {
                            passedCount++
                            editedCount++
                            reviewItems += EpubReviewItem(
                                blockId = seg.blockId,
                                chapterPath = seg.chapterPath,
                                chapterTitle = chapterTitleByPath[seg.chapterPath].orEmpty()
                                    .ifBlank { "Chapter ${seg.spineIndex + 1}" },
                                blockOrder = seg.blockOrder,
                                sourceText = seg.sourceText,
                                translatedText = seg.translation,
                                status = seg.status,
                                qaFlags = emptyList(),
                                failureDetail = null,
                            )
                        }
                        SegmentStatus.FLAGGED -> {
                            flaggedCount++
                            val flags = QaFlagsCodec.decode(seg.qaFlags)
                            for (flag in flags) {
                                rawFlagCounts[flag] = (rawFlagCounts[flag] ?: 0) + 1
                            }
                            reviewItems += EpubReviewItem(
                                blockId = seg.blockId,
                                chapterPath = seg.chapterPath,
                                chapterTitle = chapterTitleByPath[seg.chapterPath].orEmpty()
                                    .ifBlank { "Chapter ${seg.spineIndex + 1}" },
                                blockOrder = seg.blockOrder,
                                sourceText = seg.sourceText,
                                translatedText = seg.translation,
                                status = seg.status,
                                qaFlags = flags,
                                failureDetail = null,
                            )
                        }
                        SegmentStatus.FAILED -> {
                            failedCount++
                            val recordFailure = records[seg.blockId]?.failure
                            reviewItems += EpubReviewItem(
                                blockId = seg.blockId,
                                chapterPath = seg.chapterPath,
                                chapterTitle = chapterTitleByPath[seg.chapterPath].orEmpty()
                                    .ifBlank { "Chapter ${seg.spineIndex + 1}" },
                                blockOrder = seg.blockOrder,
                                sourceText = seg.sourceText,
                                translatedText = seg.translation,
                                status = seg.status,
                                qaFlags = QaFlagsCodec.decode(seg.qaFlags),
                                failureDetail = recordFailure?.detail ?: recordFailure?.kind?.name ?: seg.qaFlags,
                            )
                        }
                        SegmentStatus.PENDING -> Unit
                    }
                }
            } else {
                passedCount = records.values.count { it.status == BlockStatus.COMPLETED }
                failedCount = records.values.count { it.status == BlockStatus.FAILED }
            }
        }

        val orderedFlagCounts = LinkedHashMap<QaFlagReason, Int>()
        rawFlagCounts.entries
            .sortedWith(compareByDescending<Map.Entry<QaFlagReason, Int>> { it.value }.thenBy { it.key.ordinal })
            .forEach { (flag, count) -> orderedFlagCounts[flag] = count }

        val updatedChapters = base.chapters.map { ch ->
            ch.copy(
                completedBlocks = completedByChapter[ch.path] ?: 0,
                preservedBlocks = book.importReport.countForChapter(ch.path),
            )
        }
        val selectedTotal = updatedChapters.filter { it.selected && it.blockCount > 0 }.sumOf { it.blockCount }
        val expectedTrackedHashes = HashMap<BlockId, String>(book.document.blocks.size)
        for (block in book.document.blocks) {
            expectedTrackedHashes[block.id] = persistence.expectedCacheSourceHash(block, glossarySnapshot)
        }
        val preExportSummary = FormattingTracker.summarize(
            blocks = book.document.blocks,
            chapterKeyForBlock = { block -> book.chapterPathFor(block) },
            chapterTitlesByKey = chapterTitleByPath,
            totalSections = base.chapters.size.coerceAtLeast(book.chapters.size),
            segmentStates = segmentStatesSnapshot,
            records = recordsSnapshot,
            expectedTrackedSourceHashes = expectedTrackedHashes,
            importReport = book.importReport,
        )
        val updatedWithBook = base.copy(
            chapters = updatedChapters,
            completedBlocks = totalCompletedSelected,
            selectedTotalBlocks = selectedTotal,
            passedBlocks = passedCount,
            flaggedBlocks = flaggedCount,
            editedBlocks = editedCount,
            failedBlocks = failedCount,
            flaggedCountsByReason = orderedFlagCounts,
            reviewItems = reviewItems,
            importReport = book.importReport,
            preExportSummary = preExportSummary,
        )
        return applyDeviceAndEta(
            updatedWithBook.copy(suggestedExportFileName = computeSuggestedExportFileName(updatedWithBook)),
        )
    }

    private fun applyRehydratedState(
        docPair: DocumentLanguagePair,
        glossary: List<GlossaryEntry>,
        rehydrated: RehydratedBookState,
    ) {
        synchronized(recordsLock) {
            records.clear()
            segmentStates.clear()
            recordsPair = docPair
            activeGlossary = glossary
            records.putAll(rehydrated.reusableRecords)
            records.putAll(rehydrated.flaggedRecords)
            segmentStates.putAll(rehydrated.segmentsByBlock)
            currentJobId = rehydrated.jobId
            segmentAttempts.clear()
            segmentAttempts.putAll(rehydrated.segmentAttempts)
        }
    }

    private fun resolveTranslator(
        glossary: List<GlossaryEntry>,
        onGlossaryDropped: (List<String>) -> Unit,
    ): DocumentTranslator? {
        val rawProvider = providerFactory?.invoke()
        if (rawProvider != null) {
            val effectiveProvider = wrapProviderWithGlossary(
                provider = rawProvider,
                glossary = glossary,
                onGlossaryDropped = onGlossaryDropped,
            )
            return SequentialDocumentTranslator(effectiveProvider)
        }
        return translatorFactory()
    }

    private fun computeGlossaryCandidates(
        book: LoadedBook,
        pair: DocumentLanguagePair,
        glossary: List<GlossaryEntry>,
    ): List<GlossaryCandidate> {
        if (!pair.source.trim().lowercase(java.util.Locale.ROOT).startsWith("en")) {
            return emptyList()
        }
        return ProperNounScanner.scan(
            texts = book.document.blocks.asSequence().map { it.sourceText },
            existingSourceTerms = glossary.map { it.sourceTerm }.toSet(),
        )
    }

    private fun computeSuggestedExportFileName(current: EpubUiState): String? {
        if (!current.hasBook) return null
        val format = currentBook?.workspace?.format ?: current.bookFormat
        val name = current.displayName ?: currentBook?.workspace?.displayName ?: "book.${format.extension}"
        return bookPipeline.suggestedExportFileName(
            displayName = name,
            mode = current.outputMode,
            targetLanguageTag = pairProvider().target,
            format = format,
        )
    }
}

/**
 * WP-06A minimal seam (GV-11): glossary wrap/no-wrap routing,
 * extracted unchanged from resolveTranslator so the routing branch
 * is directly testable. Behavior is identical to the inline code.
 */
internal fun wrapProviderWithGlossary(
    provider: TranslationProvider,
    glossary: List<GlossaryEntry>,
    onGlossaryDropped: (List<String>) -> Unit,
): TranslationProvider =
    if (glossary.isNotEmpty()) {
        GlossaryTranslationProvider(
            delegate = provider,
            entries = glossary,
            onGlossaryDropped = onGlossaryDropped,
        )
    } else {
        provider
    }
