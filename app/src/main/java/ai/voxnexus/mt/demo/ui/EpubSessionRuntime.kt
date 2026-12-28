package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.book.AndroidBookExporter
import ai.voxnexus.mt.demo.cloud.AndroidUserCloudSkillStore
import ai.voxnexus.mt.demo.cloud.CloudBookDispatchFactory
import ai.voxnexus.mt.demo.cloud.UserCloudSkillStore
import ai.voxnexus.mt.demo.cloud.UserCloudSkillValidator
import ai.voxnexus.mt.demo.book.AndroidBookIntake
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.EpubOutputMode
import ai.voxnexus.mt.demo.engine.EngineRepository
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.glossary.GlossaryJsonCodec
import ai.voxnexus.mt.demo.persistence.EpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.RoomEpubPersistenceStore
import ai.voxnexus.mt.demo.persistence.SkimLingoDatabase
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.service.AndroidBookTranslationServiceHost
import ai.voxnexus.mt.demo.service.BookTranslationBridge
import ai.voxnexus.mt.demo.service.BookTranslationControlCallbacks
import ai.voxnexus.mt.demo.translation.SequentialDocumentTranslator
import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-scoped holder owned by [ai.voxnexus.mt.demo.VnmtApp] so ongoing EPUB translations
 * driven by [ai.voxnexus.mt.demo.service.BookTranslationService] survive Activity/ViewModel lifecycle changes.
 */
class EpubSessionRuntime(
    private val app: Application,
    private val engine: EngineRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val bookIntake = AndroidBookIntake(app)
    private val bookExporter = AndroidBookExporter(app)
    private val deviceHealthMonitor = AndroidDeviceHealthMonitor(app)
    private val persistenceStore: EpubPersistenceStore = RoomEpubPersistenceStore(
        SkimLingoDatabase.getInstance(app),
    )
    private val serviceHost = AndroidBookTranslationServiceHost(app, BookTranslationBridge.shared)
    private val userSkillStore: UserCloudSkillStore = AndroidUserCloudSkillStore(app)
    private val activePair = MutableStateFlow(LanguagePair.DEFAULT)

    @Volatile
    private var epubIoCancel = AtomicBoolean(false)

    val controller: EpubSessionController = EpubSessionController(
        scope = scope,
        pairProvider = { activePair.value },
        translatorFactory = {
            val ready = engine.state.value as? ModelState.Ready ?: return@EpubSessionController null
            SequentialDocumentTranslator(ready.provider)
        },
        workspaceCleaner = { it.workspaceDir.deleteRecursively() },
        deviceMonitor = deviceHealthMonitor,
        persistenceStore = persistenceStore,
        serviceHost = serviceHost,
        providerFactory = { (engine.state.value as? ModelState.Ready)?.provider },
        cloudSession = CloudBookDispatchFactory(app),
        bookWorkspaceCleaner = { bookIntake.deleteWorkspace(it) },
        userSkillStore = userSkillStore,
    )

    val state: StateFlow<EpubUiState> = controller.state

    private val serviceCallbacks = object : BookTranslationControlCallbacks {
        override fun onPauseRequested() = controller.pauseTranslation()
        override fun onResumeRequested() = controller.resumeTranslation()
        override fun onStopRequested() = stopAll()
    }

    init {
        BookTranslationBridge.shared.attachCallbacks(serviceCallbacks)
        controller.observeDeviceHealth()
        controller.refreshGlossary()
        controller.refreshUserCloudSkills()
    }

    fun syncLanguagePair(pair: LanguagePair, notifyIfChanged: Boolean) {
        val changed = activePair.value != pair
        activePair.value = pair
        if (changed) {
            if (notifyIfChanged) {
                controller.onLanguagePairChanged()
            } else {
                controller.refreshGlossary()
            }
        }
    }

    fun importEpub(uri: Uri) {
        if (state.value.busy) return
        val cancelFlag = AtomicBoolean(false)
        epubIoCancel = cancelFlag
        controller.importAnyBook { onProgress, _ ->
            bookIntake.importUri(uri, onProgress, cancelFlag)
        }
    }

    fun exportEpub(destinationUri: Uri) {
        if (!state.value.canExport) return
        val cancelFlag = AtomicBoolean(false)
        epubIoCancel = cancelFlag
        controller.exportAnyBook { book, records, options, _ ->
            bookExporter.exportToUri(
                book = book,
                records = records,
                destinationUri = destinationUri,
                options = options,
                cancelled = cancelFlag,
            )
        }
    }

    fun setOutputMode(mode: EpubOutputMode) = controller.setOutputMode(mode)

    fun setCloudSkill(skillId: String?, highTokenConfirmed: Boolean = false) =
        controller.setCloudSkill(skillId, highTokenConfirmed)

    fun importUserCloudSkillFromUri(sourceUri: Uri) {
        if (state.value.busy) return
        scope.launch(Dispatchers.IO) {
            var displayName: String? = null
            runCatching {
                app.contentResolver.query(
                    sourceUri,
                    arrayOf(OpenableColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        displayName = cursor.getString(0)?.takeIf { it.isNotBlank() }
                    }
                }
            }
            var exceededCap = false
            val rawBytes = runCatching {
                app.contentResolver.openInputStream(sourceUri)?.use { input ->
                    val bounded = UserCloudSkillValidator.readBoundedBytes(
                        input,
                        UserCloudSkillValidator.MAX_RAW_BYTES,
                    )
                    if (bounded == null) {
                        exceededCap = true
                    }
                    bounded
                } ?: error("Cannot open skill input stream")
            }.getOrNull()
            when {
                exceededCap -> controller.notifyUserCloudSkillTooLarge()
                rawBytes != null -> controller.importUserCloudSkill(rawBytes, displayName)
                else -> controller.notifyUserCloudSkillIoError()
            }
        }
    }

    fun deleteUserCloudSkill(skillId: String) =
        controller.deleteUserCloudSkill(skillId)

    fun toggleChapter(chapterPath: String) = controller.toggleChapter(chapterPath)

    fun selectAllChapters(selected: Boolean) = controller.selectAllChapters(selected)

    fun translateOrStop() = controller.translateOrStop()

    fun retryCloudPause() = controller.retryCloudPause()

    fun discardCloudPause() = controller.discardCloudPause()

    fun pause() = controller.pauseTranslation()

    fun resume() = controller.resumeTranslation()

    fun editSegmentTranslation(blockId: BlockId, editedText: String) =
        controller.editSegmentTranslation(blockId, editedText)

    fun acceptFlaggedSegment(blockId: BlockId) = controller.acceptFlaggedSegment(blockId)

    fun acceptAllFlaggedByReason(reason: QaFlagReason) = controller.acceptAllFlaggedByReason(reason)

    fun keepOriginalSegment(blockId: BlockId) = controller.keepOriginalSegment(blockId)

    fun retranslateSegment(blockId: BlockId) = controller.retranslateSegment(blockId)

    fun saveGlossaryEntry(
        id: String?,
        sourceTerm: String,
        targetTerm: String,
        caseSensitive: Boolean,
    ) = controller.saveGlossaryEntry(id, sourceTerm, targetTerm, caseSensitive)

    fun deleteGlossaryEntry(id: String) = controller.deleteGlossaryEntry(id)

    fun refreshGlossary() = controller.refreshGlossary()

    fun suggestedGlossaryFileName(): String = controller.suggestedGlossaryFileName()

    fun exportGlossaryToUri(destinationUri: Uri) {
        if (state.value.busy) return
        val json = controller.exportGlossaryJson()
        val count = state.value.glossaryEntries.size
        scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                app.contentResolver.openOutputStream(destinationUri, "wt")?.use { out ->
                    out.write(json.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                } ?: error("Cannot open glossary output stream")
            }.isSuccess
            if (ok) controller.notifyGlossaryExported(count) else controller.notifyGlossaryIoError()
        }
    }

    fun importGlossaryFromUri(sourceUri: Uri) {
        if (state.value.busy) return
        scope.launch(Dispatchers.IO) {
            val rawJson = runCatching {
                app.contentResolver.openInputStream(sourceUri)?.use { input ->
                    val maxBytes = GlossaryJsonCodec.MAX_JSON_BYTES
                    val buffer = ByteArray(8192)
                    val out = ByteArrayOutputStream()
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > maxBytes + 1) {
                            error("Glossary JSON exceeds size limit")
                        }
                        out.write(buffer, 0, n)
                    }
                    out.toString(StandardCharsets.UTF_8.name())
                } ?: error("Cannot open glossary input stream")
            }.getOrNull()
            if (rawJson != null) {
                controller.importGlossaryJson(rawJson)
            } else {
                controller.notifyGlossaryIoError()
            }
        }
    }

    fun stopAll() {
        epubIoCancel.set(true)
        controller.cancelCurrentOperation()
    }

    fun clearBook() {
        epubIoCancel.set(true)
        controller.clearBook()
    }

    fun suggestedExportFileName(): String = controller.suggestedExportFileName()
}
