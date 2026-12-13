package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BlockStatus
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.document.LanguagePair as DocumentLanguagePair
import ai.voxnexus.mt.demo.document.TranslationRecord
import ai.voxnexus.mt.demo.epub.EpubExportOptions
import ai.voxnexus.mt.demo.epub.EpubExportResult
import ai.voxnexus.mt.demo.epub.EpubExtractionResult
import ai.voxnexus.mt.demo.epub.EpubIntakeResult
import ai.voxnexus.mt.demo.epub.EpubTranslationPipeline
import ai.voxnexus.mt.demo.epub.EpubValidationErrorCode
import ai.voxnexus.mt.demo.epub.EpubValidationIssue
import ai.voxnexus.mt.demo.epub.LoadedEpubBook
import ai.voxnexus.mt.demo.epub.ValidatedEpubWorkspace
import ai.voxnexus.mt.demo.translation.BlockRecordSink
import ai.voxnexus.mt.demo.translation.DocumentTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
) {
    private val _state = MutableStateFlow(EpubUiState())
    val state: StateFlow<EpubUiState> = _state.asStateFlow()

    private val recordsLock = Any()
    private val records = LinkedHashMap<BlockId, TranslationRecord>()
    private var recordsPair: DocumentLanguagePair? = null

    private var currentBook: LoadedEpubBook? = null
    private var activeJob: Job? = null
    private var activeCancelFlag: AtomicBoolean? = null
    private var activeTranslator: DocumentTranslator? = null

    fun importBook(
        runIntake: suspend (onProgress: (Float) -> Unit, isCancelled: () -> Boolean) -> EpubIntakeResult,
    ) {
        if (_state.value.busy) return
        val previousWorkspace = currentBook?.workspace
        currentBook = null
        synchronized(recordsLock) {
            records.clear()
            recordsPair = null
        }
        previousWorkspace?.let { runCatching { workspaceCleaner(it) } }

        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        val mode = _state.value.outputMode
        _state.value = EpubUiState(
            phase = EpubPhase.IMPORTING,
            importProgress = 0f,
            outputMode = mode,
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
                    is EpubIntakeResult.Rejected -> {
                        _state.value = EpubUiState(
                            phase = EpubPhase.EMPTY,
                            outputMode = mode,
                            error = Messages.epub(intake.issue),
                        )
                    }
                    is EpubIntakeResult.Valid -> {
                        val extraction = withContext(ioDispatcher) {
                            pipeline.extractLoadedBook(intake.workspace) { cancelFlag.get() }
                        }
                        when (extraction) {
                            is EpubExtractionResult.Failure -> {
                                runCatching { workspaceCleaner(intake.workspace) }
                                _state.value = EpubUiState(
                                    phase = EpubPhase.EMPTY,
                                    outputMode = mode,
                                    error = Messages.epub(extraction.issue),
                                )
                            }
                            is EpubExtractionResult.Success -> {
                                val loaded = LoadedEpubBook(
                                    workspace = intake.workspace,
                                    document = extraction.document,
                                    reconstruction = extraction.reconstruction,
                                )
                                currentBook = loaded
                                val countsByChapter = HashMap<String, Int>()
                                for (block in extraction.document.blocks) {
                                    val chapterPath = extraction.reconstruction.blocksById[block.id]?.chapterPath
                                        ?: block.structure.parentKey
                                    if (chapterPath != null) {
                                        countsByChapter[chapterPath] = (countsByChapter[chapterPath] ?: 0) + 1
                                    }
                                }
                                val chapterItems = extraction.reconstruction.spineChapters.map { ch ->
                                    val count = countsByChapter[ch.resolvedPath] ?: 0
                                    EpubChapterUiItem(
                                        path = ch.resolvedPath,
                                        index = ch.index,
                                        title = ch.label?.takeIf { it.isNotBlank() } ?: "",
                                        blockCount = count,
                                        completedBlocks = 0,
                                        selected = count > 0,
                                    )
                                }
                                val selectedBlocks = chapterItems.filter { it.selected }.sumOf { it.blockCount }
                                val resolvedTitle = extraction.document.metadata?.title
                                    ?.takeIf { it.isNotBlank() }
                                    ?: intake.workspace.displayName
                                _state.value = EpubUiState(
                                    phase = EpubPhase.READY,
                                    displayName = intake.workspace.displayName,
                                    bookTitle = resolvedTitle,
                                    author = extraction.document.metadata?.author,
                                    declaredLanguage = extraction.document.metadata?.declaredLanguage,
                                    outputMode = mode,
                                    chapters = chapterItems,
                                    totalBlocks = extraction.document.blocks.size,
                                    selectedTotalBlocks = selectedBlocks,
                                )
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                _state.value = EpubUiState(phase = EpubPhase.EMPTY, outputMode = mode)
                throw e
            } catch (_: Throwable) {
                _state.value = EpubUiState(
                    phase = EpubPhase.EMPTY,
                    outputMode = mode,
                    error = Messages.epub(EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "EPUB intake failed")),
                )
            } finally {
                if (activeCancelFlag === cancelFlag) activeCancelFlag = null
            }
        }
    }

    fun setOutputMode(mode: EpubOutputMode) {
        if (_state.value.busy) return
        _state.update { it.copy(outputMode = mode, error = null) }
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
        if (_state.value.phase == EpubPhase.TRANSLATING) {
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

        val docTranslator = translatorFactory() ?: return
        val uiPair = pairProvider()
        val docPair = DocumentLanguagePair(uiPair.source, uiPair.target)

        val existingSnapshot: Map<BlockId, TranslationRecord> = synchronized(recordsLock) {
            if (recordsPair != docPair) {
                records.clear()
                recordsPair = docPair
            }
            records.filterValues {
                it.documentId == book.document.id &&
                    it.sourceRevision == book.document.sourceRevision &&
                    it.pair == docPair &&
                    it.status == BlockStatus.COMPLETED
            }
        }

        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        activeTranslator = docTranslator

        _state.update { current ->
            recomputeProgress(
                current.copy(
                    phase = EpubPhase.TRANSLATING,
                    stopped = false,
                    truncated = false,
                    failedBlocks = 0,
                    activePreview = "",
                    exportStats = null,
                    exportedFileName = null,
                    exportWarningCount = 0,
                    error = null,
                ),
            )
        }

        activeJob = scope.launch(defaultDispatcher) {
            try {
                val result = pipeline.translateBook(
                    book = book,
                    translator = docTranslator,
                    pair = docPair,
                    selectedChapterPaths = selectedChapters,
                    existingRecords = existingSnapshot,
                    onPartialText = { _, partial ->
                        _state.update { it.copy(activePreview = partial) }
                    },
                    onRecord = BlockRecordSink { record ->
                        synchronized(recordsLock) {
                            records[record.blockId] = record
                        }
                        _state.update { current -> recomputeProgress(current) }
                    },
                )

                synchronized(recordsLock) {
                    for (record in result.records) {
                        records[record.blockId] = record
                    }
                }

                val failedCount = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.FAILED }
                }
                val completedCount = synchronized(recordsLock) {
                    records.values.count { it.status == BlockStatus.COMPLETED }
                }
                val errorText = if (!result.cancelled && failedCount > 0) {
                    result.firstFailure?.let { Messages.translationFailure(it) }
                } else {
                    null
                }

                _state.update { current ->
                    recomputeProgress(
                        current.copy(
                            phase = if (completedCount > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                            failedBlocks = failedCount,
                            truncated = result.truncated,
                            stopped = result.cancelled,
                            activePreview = "",
                            error = errorText,
                        ),
                    )
                }
            } catch (e: CancellationException) {
                _state.update { current ->
                    val completed = synchronized(recordsLock) {
                        records.values.count { it.status == BlockStatus.COMPLETED }
                    }
                    recomputeProgress(
                        current.copy(
                            phase = if (completed > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                            stopped = true,
                            activePreview = "",
                        ),
                    )
                }
                throw e
            } catch (_: Throwable) {
                _state.update { current ->
                    val completed = synchronized(recordsLock) {
                        records.values.count { it.status == BlockStatus.COMPLETED }
                    }
                    recomputeProgress(
                        current.copy(
                            phase = if (completed > 0) EpubPhase.TRANSLATED else EpubPhase.READY,
                            activePreview = "",
                            error = Messages.epub(
                                EpubValidationIssue(EpubValidationErrorCode.IO_ERROR, "EPUB translation failed"),
                            ),
                        ),
                    )
                }
            } finally {
                if (activeTranslator === docTranslator) activeTranslator = null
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
        if (!_state.value.canExport) return
        val book = currentBook ?: return
        val recordsSnapshot = synchronized(recordsLock) { records.values.toList() }
        val mode = _state.value.outputMode
        val options = EpubExportOptions(
            mode = mode,
            targetLanguageTag = pairProvider().target,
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

    fun stopTranslation() {
        activeCancelFlag?.set(true)
        activeTranslator?.cancel()
    }

    fun cancelCurrentOperation() {
        activeCancelFlag?.set(true)
        activeTranslator?.cancel()
        activeJob?.cancel()
    }

    fun clearBook() {
        cancelCurrentOperation()
        val workspace = currentBook?.workspace
        currentBook = null
        synchronized(recordsLock) {
            records.clear()
            recordsPair = null
        }
        workspace?.let { runCatching { workspaceCleaner(it) } }
        val mode = _state.value.outputMode
        _state.value = EpubUiState(phase = EpubPhase.EMPTY, outputMode = mode)
    }

    fun suggestedExportFileName(): String {
        val current = _state.value
        val name = current.displayName ?: currentBook?.workspace?.displayName ?: "book.epub"
        return pipeline.suggestedExportFileName(
            displayName = name,
            mode = current.outputMode,
            targetLanguageTag = pairProvider().target,
        )
    }

    private fun recomputeProgress(base: EpubUiState): EpubUiState {
        val book = currentBook ?: return base
        val completedByChapter = HashMap<String, Int>()
        var totalCompletedSelected = 0
        val selectedPaths = base.chapters.filter { it.selected && it.blockCount > 0 }.map { it.path }.toSet()

        synchronized(recordsLock) {
            for (record in records.values) {
                if (record.status != BlockStatus.COMPLETED) continue
                val chapterPath = book.reconstruction.blocksById[record.blockId]?.chapterPath ?: continue
                completedByChapter[chapterPath] = (completedByChapter[chapterPath] ?: 0) + 1
                if (chapterPath in selectedPaths) {
                    totalCompletedSelected++
                }
            }
        }

        val updatedChapters = base.chapters.map { ch ->
            ch.copy(completedBlocks = completedByChapter[ch.path] ?: 0)
        }
        val selectedTotal = updatedChapters.filter { it.selected && it.blockCount > 0 }.sumOf { it.blockCount }
        return base.copy(
            chapters = updatedChapters,
            completedBlocks = totalCompletedSelected,
            selectedTotalBlocks = selectedTotal,
        )
    }
}
