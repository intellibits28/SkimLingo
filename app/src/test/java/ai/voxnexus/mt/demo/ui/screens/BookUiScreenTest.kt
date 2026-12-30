package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.cloud.CloudSkillCatalog
import ai.voxnexus.mt.demo.cloud.CloudSkillKind
import ai.voxnexus.mt.demo.cloud.CloudSkillSpec
import ai.voxnexus.mt.demo.document.BlockId
import ai.voxnexus.mt.demo.document.BookImportReport
import ai.voxnexus.mt.demo.document.PreservedBlockKind
import ai.voxnexus.mt.demo.document.PreservedBlockNote
import ai.voxnexus.mt.demo.engine.EngineInfo
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.engine.NativeResult
import ai.voxnexus.mt.demo.engine.PartialListener
import ai.voxnexus.mt.demo.engine.TranslationBackend
import ai.voxnexus.mt.demo.engine.Translator
import ai.voxnexus.mt.demo.epub.EpubExportStats
import ai.voxnexus.mt.demo.glossary.GlossaryCandidate
import ai.voxnexus.mt.demo.glossary.GlossaryEntry
import ai.voxnexus.mt.demo.model.PreparedModel
import ai.voxnexus.mt.demo.persistence.SegmentStatus
import ai.voxnexus.mt.demo.qa.AffectedChapterSummary
import ai.voxnexus.mt.demo.qa.FormattingStatus
import ai.voxnexus.mt.demo.qa.PreExportSummary
import ai.voxnexus.mt.demo.qa.ProtectedMarkerKind
import ai.voxnexus.mt.demo.qa.QaFlagReason
import ai.voxnexus.mt.demo.qa.SegmentFormattingReport
import ai.voxnexus.mt.demo.ui.BatteryAdvisoryKind
import ai.voxnexus.mt.demo.ui.CloudPauseUi
import ai.voxnexus.mt.demo.ui.EpubBatteryAdvisory
import ai.voxnexus.mt.demo.ui.EpubChapterUiItem
import ai.voxnexus.mt.demo.ui.EpubPhase
import ai.voxnexus.mt.demo.ui.EpubReviewItem
import ai.voxnexus.mt.demo.ui.EpubUiState
import ai.voxnexus.mt.demo.ui.LanguagePair
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.ThermalLevel
import ai.voxnexus.mt.demo.ui.UiText
import ai.voxnexus.mt.demo.ui.theme.VoxTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private object BookUiFakeBackend : TranslationBackend {
    override val languages = listOf("en", "my")
    override fun translate(text: String, source: String, target: String, listener: PartialListener?): NativeResult =
        throw UnsupportedOperationException()
    override fun cancel() {}
    override fun close() {}
}

private val BOOK_UI_READY = ModelState.Ready(
    Translator(BookUiFakeBackend),
    EngineInfo(
        modelName = "VoxNexus-MT-0.6B-Q4_0.gguf",
        modelBytes = 362_850_848,
        modelSource = PreparedModel.Source.IMPORTED,
        engineVersion = "0.1.0",
        cpuVariant = "android_armv8.6_1",
        languages = BookUiFakeBackend.languages,
        copyMs = 0,
        initMs = 100,
    ),
)

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class BookUiScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun render(
        epub: EpubUiState,
        model: ModelState = BOOK_UI_READY,
        textBusy: Boolean = false,
        mode: AppMode = AppMode.LOCAL,
        pair: LanguagePair = LanguagePair("en", "my"),
    ) {
        calls.clear()
        compose.setContent {
            VoxTheme(dark = false) {
                EpubScreen(
                    epub = epub,
                    pair = pair,
                    model = model,
                    textBusy = textBusy,
                    onBack = { calls += "back" },
                    onPickSource = { calls += "pickSource" },
                    onPickTarget = { calls += "pickTarget" },
                    onSwap = { calls += "swap" },
                    onOpenEpub = { calls += "openEpub" },
                    onClearBook = { calls += "clearBook" },
                    onCancelOperation = { calls += "cancel" },
                    onSelectMode = { calls += "mode:${it.name}" },
                    onToggleChapter = { calls += "toggle:$it" },
                    onSelectAllChapters = { calls += "selectAll:$it" },
                    onTranslateOrStop = { calls += "translateOrStop" },
                    onOpenGlossary = { calls += "glossary" },
                    onExport = { calls += "export" },
                    onImportModel = { calls += "importModel" },
                    onRetryModel = { calls += "retryModel" },
                    mode = mode,
                    onSelectCloudSkill = { id, confirmed ->
                        calls += "skill:${id ?: "none"}:$confirmed"
                    },
                    onImportCloudSkill = { calls += "importSkill" },
                    onDeleteCloudSkill = { id -> calls += "deleteSkill:$id" },
                )
            }
        }
    }

    @Test
    fun emptyStateOffersOpenEpubAndShowsModelLinkWhenNoModel() {
        render(EpubUiState(), model = ModelState.NoModel)
        compose.onNodeWithTag("vnmt.epub.modelUrl").assertTextContains(Links.MODEL_URL, substring = true)
        compose.onNodeWithTag("vnmt.epub.importModel").performClick()
        compose.onNodeWithTag("vnmt.epub.open").performClick()
        assertEquals(listOf("importModel", "openEpub"), calls)
    }

    @Test
    fun loadedBookAllowsModeAndChapterTogglesAndTranslate() {
        val loaded = EpubUiState(
            phase = EpubPhase.READY,
            displayName = "sample.epub",
            bookTitle = "Sample EPUB",
            chapters = listOf(
                EpubChapterUiItem("OEBPS/ch1.xhtml", 0, "Chapter One", blockCount = 4, completedBlocks = 0, selected = true),
                EpubChapterUiItem("OEBPS/ch2.xhtml", 1, "Chapter Two", blockCount = 2, completedBlocks = 0, selected = true),
            ),
            totalBlocks = 6,
            selectedTotalBlocks = 6,
        )
        render(loaded)
        compose.onNodeWithTag("vnmt.epub.bookTitle").assertTextContains("Sample EPUB")
        val clearBounds = compose.onNodeWithTag("vnmt.epub.clear").getUnclippedBoundsInRoot()
        assertTrue("Close book button should stay single-line", clearBounds.bottom - clearBounds.top <= 64.dp)
        compose.onNodeWithTag("vnmt.epub.mode.translationOnly").performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.epub.chapter.1").performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.epub.translate").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("vnmt.epub.export").performScrollTo().assertIsNotEnabled()
        assertEquals(
            listOf("mode:TRANSLATION_ONLY", "toggle:OEBPS/ch2.xhtml", "translateOrStop"),
            calls,
        )
    }

    @Test
    fun exportingAndRejectedStatesShowProgressSummaryAndError() {
        val exported = EpubUiState(
            phase = EpubPhase.EXPORTED,
            displayName = "sample.epub",
            bookTitle = "Sample EPUB",
            chapters = listOf(
                EpubChapterUiItem("OEBPS/ch1.xhtml", 0, "Chapter One", blockCount = 2, completedBlocks = 2, selected = true),
            ),
            totalBlocks = 2,
            completedBlocks = 2,
            selectedTotalBlocks = 2,
            exportedFileName = "sample_my_bilingual.epub",
            exportStats = EpubExportStats(2, 2, 0, 0, 1, 5, 1024, 2048),
            error = UiText(R.string.epub_error_fixed_layout),
        )
        render(exported)
        compose.onNodeWithTag("vnmt.epub.exportSummary").performScrollTo()
            .assertTextContains("sample_my_bilingual.epub", substring = true)
        compose.onNodeWithTag("vnmt.epub.export").performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithTag("vnmt.epub.error").performScrollTo()
            .assertTextContains("Fixed-layout (pre-paginated) EPUBs are not supported yet.")
        assertEquals(listOf("export"), calls)
    }

    @Test
    fun translatingStateShowsEtaBatteryAdvisoryAndEnabledStop() {
        val translating = EpubUiState(
            phase = EpubPhase.TRANSLATING,
            displayName = "sample.epub",
            bookTitle = "Sample EPUB",
            chapters = listOf(
                EpubChapterUiItem("OEBPS/ch1.xhtml", 0, "Chapter One", blockCount = 120, completedBlocks = 20, selected = true),
            ),
            totalBlocks = 120,
            completedBlocks = 20,
            selectedTotalBlocks = 120,
            estimatedRemainingMs = 5 * 60_000L,
            batteryPercent = 18,
            isCharging = false,
            batteryAdvisory = EpubBatteryAdvisory(
                kind = BatteryAdvisoryKind.LOW_BATTERY,
                batteryPercent = 18,
                remainingBlocks = 100,
                estimatedDurationMs = 5 * 60_000L,
            ),
        )
        render(translating)
        compose.onNodeWithTag("vnmt.epub.eta").performScrollTo().assertTextContains("~5 min", substring = true)
        compose.onNodeWithTag("vnmt.epub.batteryAdvisory").performScrollTo().assertTextContains("18%", substring = true)
        compose.onNodeWithTag("vnmt.epub.translate").performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf("translateOrStop"), calls)
    }

    @Test
    fun thermalPauseStateShowsCountdownAndEnabledStop() {
        val pausedThermal = EpubUiState(
            phase = EpubPhase.PAUSED_THERMAL,
            displayName = "sample.epub",
            bookTitle = "Sample EPUB",
            chapters = listOf(
                EpubChapterUiItem("OEBPS/ch1.xhtml", 0, "Chapter One", blockCount = 120, completedBlocks = 20, selected = true),
            ),
            totalBlocks = 120,
            completedBlocks = 20,
            selectedTotalBlocks = 120,
            thermalLevel = ThermalLevel.MODERATE,
            thermalCooldownRemainingMs = 15_000L,
        )
        render(pausedThermal)
        compose.onNodeWithTag("vnmt.epub.thermalStatus").performScrollTo().assertTextContains("15s", substring = true)
        compose.onNodeWithTag("vnmt.epub.translate").performScrollTo().assertIsEnabled().performClick()
        assertEquals(listOf("translateOrStop"), calls)
    }

    @Test
    fun epubScreenShowsPolishElementsAndCollapsibleChapters() {
        val loaded = EpubUiState(
            phase = EpubPhase.TRANSLATING,
            displayName = "sample.epub",
            bookTitle = "Sample EPUB",
            chapters = List(8) { idx ->
                EpubChapterUiItem("OEBPS/ch${idx + 1}.xhtml", idx, "Chapter ${idx + 1}", blockCount = 10, completedBlocks = 2, selected = true)
            },
            totalBlocks = 80,
            completedBlocks = 16,
            selectedTotalBlocks = 80,
            activeChapterTitle = "Chapter 2",
            suggestedExportFileName = "sample_my_bilingual.epub",
            glossaryEntries = listOf(GlossaryEntry("g1", "Geneva", "\u1002\u103B\u1014\u102E\u1017\u102C", "en", "my")),
            glossaryCandidates = listOf(GlossaryCandidate("Victor", 5)),
        )
        render(loaded)
        compose.onNodeWithTag("vnmt.epub.glossary").assertTextContains("1", substring = true)
        compose.onNodeWithTag("vnmt.epub.glossaryManage").assertIsNotEnabled()
        compose.onNodeWithTag("vnmt.epub.suggestedFile").performScrollTo()
            .assertTextContains("sample_my_bilingual.epub", substring = true)
        compose.onNodeWithTag("vnmt.epub.burmeseFontNote").performScrollTo()
            .assertTextContains("Noto Sans Myanmar", substring = true)
        compose.onNodeWithTag("vnmt.epub.progressBar").performScrollTo().assertExists()
        compose.onNodeWithTag("vnmt.epub.activeChapter").performScrollTo()
            .assertTextContains("Chapter 2", substring = true)
        compose.onNodeWithTag("vnmt.epub.chaptersToggle").performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.epub.chapter.0").performScrollTo().assertExists()
    }

    @Test
    fun glossaryScreenSupportsSuggestionSaveAndDelete() {
        val readyState = EpubUiState(
            phase = EpubPhase.READY,
            displayName = "sample.epub",
            bookTitle = "Sample EPUB",
            glossaryEntries = listOf(GlossaryEntry("g1", "Geneva", "\u1002\u103B\u1014\u102E\u1017\u102C", "en", "my")),
            glossaryCandidates = listOf(GlossaryCandidate("Victor", 5)),
        )
        val glossaryCalls = mutableListOf<String>()
        compose.setContent {
            VoxTheme(dark = false) {
                EpubGlossaryScreen(
                    epub = readyState,
                    pair = LanguagePair("en", "my"),
                    textBusy = false,
                    onBack = { glossaryCalls += "back" },
                    onSaveEntry = { id, src, tr, cs -> glossaryCalls += "save:$id:$src:$tr:$cs" },
                    onDeleteEntry = { id -> glossaryCalls += "delete:$id" },
                    onImportGlossary = { glossaryCalls += "import" },
                    onExportGlossary = { glossaryCalls += "export" },
                )
            }
        }
        compose.onNodeWithTag("vnmt.glossary.import").performClick()
        compose.onNodeWithTag("vnmt.glossary.export").performClick()
        compose.onNodeWithTag("vnmt.glossary.list").performScrollToNode(hasTestTag("vnmt.glossary.candidate.0"))
        compose.onNodeWithTag("vnmt.glossary.candidate.0").performClick()
        compose.onNodeWithTag("vnmt.glossary.list").performScrollToNode(hasTestTag("vnmt.glossary.targetInput"))
        compose.onNodeWithTag("vnmt.glossary.targetInput").performTextInput("Victor-tr")
        compose.onNodeWithTag("vnmt.glossary.list").performScrollToNode(hasTestTag("vnmt.glossary.save"))
        compose.onNodeWithTag("vnmt.glossary.save").performClick()
        compose.onNodeWithTag("vnmt.glossary.list").performScrollToNode(hasTestTag("vnmt.glossary.delete.g1"))
        compose.onNodeWithTag("vnmt.glossary.delete.g1").performClick()
        assertEquals(
            listOf("import", "export", "save:null:Victor:Victor-tr:false", "delete:g1"),
            glossaryCalls,
        )
    }

    @Test
    fun txtShowsFormatBadgeFallbackEncodingAndFormatExportLabel() {
        val txtFallback = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            displayName = "article.txt",
            bookFormat = BookFormat.TEXT,
            detectedEncoding = "windows-1252",
            encodingFallbackUsed = true,
            bookTitle = "article",
            chapters = listOf(
                EpubChapterUiItem("txt:ch:0", 0, "article", blockCount = 3, completedBlocks = 3, selected = true),
            ),
            totalBlocks = 3,
            completedBlocks = 3,
            selectedTotalBlocks = 3,
            suggestedExportFileName = "article_my_bilingual.txt",
        )
        render(txtFallback)
        compose.onNodeWithTag("vnmt.epub.formatBadge").assertTextContains("TXT")
        compose.onNodeWithTag("vnmt.epub.bookSummary").assertTextContains("1 chapters", substring = true)
        compose.onNodeWithTag("vnmt.epub.encodingNote").assertTextContains("windows-1252", substring = true)
        compose.onNodeWithTag("vnmt.epub.burmeseFontNote").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.epub.export").performScrollTo().assertTextContains("Export TXT")
    }

    @Test
    fun unreadableEncodingErrorDisplaysClearMessage() {
        val mdRejected = EpubUiState(
            phase = EpubPhase.EMPTY,
            error = UiText(R.string.book_error_unreadable_encoding),
        )
        render(mdRejected)
        compose.onNodeWithTag("vnmt.epub.error").performScrollTo()
            .assertTextContains("text encoding", substring = true)
    }

    @Test
    fun exportShowsPreExportSummaryDialogWithFormattingLossAndAllowsExport() {
        val summary = PreExportSummary(
            totalSegments = 4,
            translatedCount = 3,
            passedCount = 2,
            editedCount = 0,
            flaggedCount = 1,
            failedCount = 1,
            keptOriginalCount = 1,
            totalSections = 2,
            formattingLostSectionsCount = 1,
            formattingLostSegmentsCount = 1,
            repairedSegmentsCount = 1,
            untrackedSegmentsCount = 0,
            untrackedSectionsCount = 0,
            preservedUnsupportedCount = 2,
            preservedChaptersCount = 1,
            copyThroughAfterRetryCount = 1,
            failedCountsByError = linkedMapOf(
                "cloud-outcome-unknown" to 2,
                "output-truncated" to 1,
            ),
            isDraft = true,
            affectedChapters = listOf(
                AffectedChapterSummary(
                    chapterPath = "ch1",
                    chapterTitle = "Action Plan",
                    lostCount = 1,
                    repairedCount = 1,
                    failedCount = 0,
                    affectedSegments = listOf(
                        SegmentFormattingReport(
                            blockId = ai.voxnexus.mt.demo.document.BlockId("b0"),
                            chapterPath = "ch1",
                            chapterTitle = "Action Plan",
                            blockOrder = 0,
                            sourcePreview = "Task 1.1: Update State Machine",
                            presentMarkers = setOf(ProtectedMarkerKind.EMPHASIS),
                            repairedMarkers = emptySet(),
                            lostMarkers = setOf(ProtectedMarkerKind.EMPHASIS),
                            status = FormattingStatus.LOST,
                        ),
                    ),
                ),
            ),
            segmentReports = emptyList(),
        )
        val readyToExport = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            displayName = "plan.md",
            bookFormat = BookFormat.MARKDOWN,
            bookTitle = "plan",
            chapters = listOf(
                EpubChapterUiItem("ch1", 0, "Action Plan", blockCount = 2, completedBlocks = 2, selected = true),
                EpubChapterUiItem("ch2", 1, "Next Phase", blockCount = 2, completedBlocks = 1, selected = true),
            ),
            totalBlocks = 4,
            completedBlocks = 3,
            selectedTotalBlocks = 4,
            flaggedBlocks = 1,
            failedBlocks = 1,
            importReport = BookImportReport.fromNotes(
                notes = listOf(
                    PreservedBlockNote("ch1", PreservedBlockKind.TABLE, "ch1#body/table[0]", "<table>"),
                    PreservedBlockNote("ch1", PreservedBlockKind.MATH, "ch1#body/math[0]", "<math>"),
                ),
                chapterTitlesByKey = mapOf("ch1" to "Action Plan", "ch2" to "Next Phase"),
            ),
            preExportSummary = summary,
            reviewItems = listOf(
                ai.voxnexus.mt.demo.ui.EpubReviewItem(
                    blockId = ai.voxnexus.mt.demo.document.BlockId("b0"),
                    chapterPath = "ch1",
                    chapterTitle = "Action Plan",
                    blockOrder = 0,
                    sourceText = "Task 1.1: Update State Machine",
                    translatedText = "tr",
                    status = ai.voxnexus.mt.demo.persistence.SegmentStatus.FLAGGED,
                ),
            ),
        )
        render(readyToExport)
        compose.onNodeWithTag("vnmt.epub.importNotesSummary").performScrollTo()
            .assertTextContains("Preserved unchanged by design: 2 unsupported block(s) in 1 section(s)", substring = true)
        compose.onNodeWithTag("vnmt.epub.importNotesChapter.0")
            .assertTextContains("1 table, 1 MathML/math", substring = true)
        compose.onNodeWithTag("vnmt.epub.importNotesLocation.0.0")
            .assertTextContains("#body/table[0]", substring = true)
        compose.onNodeWithTag("vnmt.epub.export").performScrollTo().performClick()
        assertTrue("export must wait for pre-export acknowledgement", "export" !in calls)
        compose.onNodeWithTag("vnmt.epub.preExportDialog").assertExists()
        compose.onNodeWithTag("vnmt.epub.preExportFailedByError")
            .assertTextContains("cloud-outcome-unknown: 2, output-truncated: 1", substring = true)
        compose.onNodeWithTag("vnmt.epub.preExportFormattingLoss")
            .assertTextContains("Formatting was lost in 1 of 2 sections")
        compose.onNodeWithTag("vnmt.epub.preExportCounts")
            .assertTextContains("Translated: 3 | Flagged: 1 | Failed: 1 | Kept original: 1 | Preserved: 2")
        compose.onNodeWithTag("vnmt.epub.preExportPreserved")
            .assertTextContains("Preserved unchanged by design: 2 unsupported block(s) across 1 section(s).")
        compose.onNodeWithTag("vnmt.epub.preExportCopyThrough")
            .assertTextContains("Untranslated after retry: 1 segment(s) kept source text", substring = true)
        compose.onNodeWithTag("vnmt.epub.preExportAffectedList").assertExists()
        compose.onNodeWithTag("vnmt.epub.preExportAffectedChapter.0")
            .assertTextContains("Action Plan", substring = true)
        compose.onNodeWithTag("vnmt.epub.preExportConfirm").performClick()
        assertEquals(listOf("export"), calls)
    }

    @Test
    fun cloudSkillSelectorHiddenInLocalMode() {
        render(EpubUiState(), mode = AppMode.LOCAL)
        compose.onNodeWithTag("vnmt.epub.cloudSkill").assertDoesNotExist()
    }

    @Test
    fun cloudSkillSelectorShownInCloudModeWithDefaultNone() {
        render(EpubUiState(), mode = AppMode.CLOUD)
        compose.onNodeWithTag("vnmt.epub.cloudSkill")
            .assertTextContains("None (default)", substring = true)
    }

    @Test
    fun cloudSkillPickerSelectsGenreDirectlyAndResetsToNone() {
        render(EpubUiState(), mode = AppMode.CLOUD)
        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDialog").assertExists()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.sagar-wuxia")
            .performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmDialog").assertDoesNotExist()
        assertEquals(listOf("skill:sagar-wuxia:false"), calls)

        calls.clear()
        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.none")
            .performScrollTo().performClick()
        assertEquals(listOf("skill:none:false"), calls)
    }

    @Test
    fun myaThanTintRequiresConfirmationDialogAndCancelLeavesNone() {
        val mttId = CloudSkillCatalog.MYA_THAN_TINT_ID
        render(EpubUiState(), mode = AppMode.CLOUD, pair = LanguagePair("en", "my"))
        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.$mttId")
            .performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmDialog").assertExists()
        assertEquals(emptyList<String>(), calls)

        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmCancel").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmDialog").assertDoesNotExist()
        assertEquals(emptyList<String>(), calls)

        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.$mttId")
            .performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmEnable").performClick()
        assertEquals(listOf("skill:$mttId:true"), calls)
    }

    @Test
    fun myaThanTintHiddenWhenTargetIsNotMyanmar() {
        val mttId = CloudSkillCatalog.MYA_THAN_TINT_ID
        render(
            EpubUiState(selectedCloudSkillId = mttId, highTokenCloudSkillConfirmed = true),
            mode = AppMode.CLOUD,
            pair = LanguagePair("my", "en"),
        )
        compose.onNodeWithTag("vnmt.epub.cloudSkill")
            .assertTextContains("None (default)", substring = true)
        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDialog").assertExists()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.$mttId").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.sagar-wuxia").assertExists()
    }

    @Test
    fun reviewRetranslateEnabledInCloudModeWithoutLocalModel() {
        val blockId = BlockId("b-cloud-1")
        val retried = mutableListOf<BlockId>()
        val reviewState = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            flaggedBlocks = 1,
            reviewItems = listOf(
                EpubReviewItem(
                    blockId = blockId,
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Chapter One",
                    blockOrder = 0,
                    sourceText = "Original paragraph",
                    translatedText = "Flagged translation",
                    status = SegmentStatus.FLAGGED,
                    qaFlags = listOf(QaFlagReason.SOURCE_SCRIPT_BLEED),
                ),
            ),
        )
        compose.setContent {
            VoxTheme(dark = false) {
                EpubReviewScreen(
                    epub = reviewState,
                    model = ModelState.NoModel,
                    textBusy = false,
                    onBack = {},
                    onEditSegment = { _, _ -> },
                    onAcceptFlagged = {},
                    onKeepOriginal = {},
                    onRetranslateSegment = { retried += it },
                    mode = AppMode.CLOUD,
                )
            }
        }
        compose.onNodeWithTag("vnmt.review.retry.${blockId.value}")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf(blockId), retried)
    }

    @Test
    fun reviewRetranslateDisabledInLocalModeWithoutLocalModel() {
        val blockId = BlockId("b-local-1")
        val reviewState = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            flaggedBlocks = 1,
            reviewItems = listOf(
                EpubReviewItem(
                    blockId = blockId,
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Chapter One",
                    blockOrder = 0,
                    sourceText = "Original paragraph",
                    translatedText = "Flagged translation",
                    status = SegmentStatus.FLAGGED,
                    qaFlags = listOf(QaFlagReason.SOURCE_SCRIPT_BLEED),
                ),
            ),
        )
        compose.setContent {
            VoxTheme(dark = false) {
                EpubReviewScreen(
                    epub = reviewState,
                    model = ModelState.NoModel,
                    textBusy = false,
                    onBack = {},
                    onEditSegment = { _, _ -> },
                    onAcceptFlagged = {},
                    onKeepOriginal = {},
                    onRetranslateSegment = {},
                    mode = AppMode.LOCAL,
                )
            }
        }
        compose.onNodeWithTag("vnmt.review.retry.${blockId.value}")
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun reviewDisplaysCloudPauseRetryAndDiscardActions() {
        val events = mutableListOf<String>()
        val reviewState = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            cloudPause = CloudPauseUi(reason = "OUTCOME_UNKNOWN", requestId = "req-review-1"),
        )
        compose.setContent {
            VoxTheme(dark = false) {
                EpubReviewScreen(
                    epub = reviewState,
                    model = ModelState.NoModel,
                    textBusy = false,
                    onBack = {},
                    onEditSegment = { _, _ -> },
                    onAcceptFlagged = {},
                    onKeepOriginal = {},
                    onRetranslateSegment = {},
                    mode = AppMode.CLOUD,
                    onCloudRetry = { events += "retry" },
                    onCloudDiscard = { events += "discard" },
                )
            }
        }
        compose.onNodeWithTag("vnmt.review.cloudPause").assertExists()
        compose.onNodeWithTag("vnmt.review.cloudRetry").performClick()
        compose.onNodeWithTag("vnmt.review.cloudDiscard").performClick()
        assertEquals(listOf("retry", "discard"), events)
    }

    @Test
    fun reviewDisplaysReadableBadgesForXcodeAndPairedSentinels() {
        val blockId = BlockId("b-sentinel-1")
        val reviewState = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            flaggedBlocks = 1,
            reviewItems = listOf(
                EpubReviewItem(
                    blockId = blockId,
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Chapter One",
                    blockOrder = 0,
                    sourceText = "Run XCODE1X and XBOLD2XnowXBOLDEND2X.",
                    translatedText = "XCODE1X \u1000\u102D\u102F XBOLD2X\u1021\u1001\u102F XBOLDEND2X\u1016\u103D\u1004\u1037\u103A\u1015\u102B\u104B",
                    status = SegmentStatus.FLAGGED,
                    qaFlags = listOf(QaFlagReason.PLACEHOLDER_INTEGRITY),
                ),
            ),
        )
        compose.setContent {
            VoxTheme(dark = false) {
                EpubReviewScreen(
                    epub = reviewState,
                    model = ModelState.NoModel,
                    textBusy = false,
                    onBack = {},
                    onEditSegment = { _, _ -> },
                    onAcceptFlagged = {},
                    onKeepOriginal = {},
                    onRetranslateSegment = {},
                )
            }
        }
        compose.onNodeWithTag("vnmt.review.source.${blockId.value}")
            .performScrollTo()
            .assertTextContains("Run [code 1] and [bold 2]now[/bold 2].")
        compose.onNodeWithTag("vnmt.review.translation.${blockId.value}")
            .performScrollTo()
            .assertTextContains("[code 1] \u1000\u102D\u102F [bold 2]\u1021\u1001\u102F [/bold 2]\u1016\u103D\u1004\u1037\u103A\u1015\u102B\u104B")
    }

    @Test
    fun reviewEditPreservesRawSentinelTokensAndShowsHint() {
        val blockId = BlockId("b-sentinel-edit")
        val saved = mutableListOf<Pair<BlockId, String>>()
        val reviewState = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            flaggedBlocks = 1,
            reviewItems = listOf(
                EpubReviewItem(
                    blockId = blockId,
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Chapter One",
                    blockOrder = 0,
                    sourceText = "Run XCODE1X first.",
                    translatedText = "XCODE1X first.",
                    status = SegmentStatus.FLAGGED,
                    qaFlags = listOf(QaFlagReason.COPY_THROUGH_AFTER_RETRY),
                ),
            ),
        )
        compose.setContent {
            VoxTheme(dark = false) {
                EpubReviewScreen(
                    epub = reviewState,
                    model = ModelState.NoModel,
                    textBusy = false,
                    onBack = {},
                    onEditSegment = { id, text -> saved += id to text },
                    onAcceptFlagged = {},
                    onKeepOriginal = {},
                    onRetranslateSegment = {},
                )
            }
        }
        compose.onNodeWithTag("vnmt.review.edit.${blockId.value}")
            .performScrollTo()
            .performClick()
        compose.onNodeWithTag("vnmt.review.editField.${blockId.value}")
            .assertTextContains("XCODE1X first.")
        compose.onNodeWithTag("vnmt.review.editPlaceholderHint")
            .assertTextContains("XCODE1X", substring = true)
        compose.onNodeWithTag("vnmt.review.save.${blockId.value}")
            .performScrollTo()
            .performClick()
        assertEquals(listOf(blockId to "XCODE1X first."), saved)
    }

    @Test
    fun reviewAcceptAndRetranslateUnaffectedBySentinelDisplay() {
        val blockId = BlockId("b-sentinel-actions")
        val accepted = mutableListOf<BlockId>()
        val retried = mutableListOf<BlockId>()
        val reviewState = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            flaggedBlocks = 1,
            reviewItems = listOf(
                EpubReviewItem(
                    blockId = blockId,
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Chapter One",
                    blockOrder = 0,
                    sourceText = "Check XLINK1XguideXLINKEND1X and XCODE2X.",
                    translatedText = "XLINK1X\u101C\u1019\u103A\u1038\u100A\u103D\u103E\u1014\u103AXLINKEND1X \u1014\u103E\u1004\u1037\u103A XCODE2X\u104B",
                    status = SegmentStatus.FLAGGED,
                    qaFlags = listOf(QaFlagReason.PLACEHOLDER_INTEGRITY),
                ),
            ),
        )
        compose.setContent {
            VoxTheme(dark = false) {
                EpubReviewScreen(
                    epub = reviewState,
                    model = ModelState.NoModel,
                    textBusy = false,
                    onBack = {},
                    onEditSegment = { _, _ -> },
                    onAcceptFlagged = { accepted += it },
                    onKeepOriginal = {},
                    onRetranslateSegment = { retried += it },
                    mode = AppMode.CLOUD,
                )
            }
        }
        compose.onNodeWithTag("vnmt.review.translation.${blockId.value}")
            .performScrollTo()
            .assertTextContains("[link 1]\u101C\u1019\u103A\u1038\u100A\u103D\u103E\u1014\u103A[/link 1] \u1014\u103E\u1004\u1037\u103A [code 2]\u104B")
        compose.onNodeWithTag("vnmt.review.accept.${blockId.value}")
            .performScrollTo()
            .performClick()
        compose.onNodeWithTag("vnmt.review.retry.${blockId.value}")
            .performScrollTo()
            .performClick()
        assertEquals(listOf(blockId), accepted)
        assertEquals(listOf(blockId), retried)
    }

    @Test
    fun customSkillPickerShowsImportedSkillConfirmDialogAndCancelLeavesNone() {
        val customSpec = CloudSkillSpec(
            id = "custom-story-tone",
            version = 1,
            label = "Story Tone",
            assetPath = "user://custom-story-tone",
            kind = CloudSkillKind.GENRE,
            bookOnly = true,
            requiresExplicitConfirmation = true,
            approxPromptTokens = 420,
            isUserImported = true,
        )
        render(
            EpubUiState(userCloudSkills = listOf(customSpec)),
            mode = AppMode.CLOUD,
            pair = LanguagePair("en", "my"),
        )
        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDialog").assertExists()
        compose.onNodeWithTag("vnmt.epub.cloudSkillImport").performScrollTo().performClick()
        assertEquals(listOf("importSkill"), calls)

        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.custom-story-tone")
            .performScrollTo()
            .assertTextContains("420", substring = true)
            .performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmDialog").assertExists()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmCancel").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmDialog").assertDoesNotExist()
        assertEquals(listOf("importSkill"), calls)

        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.custom-story-tone")
            .performScrollTo()
            .performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillConfirmEnable").performClick()
        assertEquals(listOf("importSkill", "skill:custom-story-tone:true"), calls)
    }

    @Test
    fun customSkillDeleteConfirmationInvokesDeleteCallback() {
        val customSpec = CloudSkillSpec(
            id = "custom-history",
            version = 1,
            label = "History Notes",
            assetPath = "user://custom-history",
            kind = CloudSkillKind.GENRE,
            bookOnly = true,
            requiresExplicitConfirmation = true,
            approxPromptTokens = 300,
            isUserImported = true,
        )
        render(
            EpubUiState(
                selectedCloudSkillId = "custom-history",
                highTokenCloudSkillConfirmed = true,
                userCloudSkills = listOf(customSpec),
            ),
            mode = AppMode.CLOUD,
            pair = LanguagePair("en", "my"),
        )
        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDelete.custom-history")
            .performScrollTo()
            .performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDeleteDialog").assertExists()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDeleteCancel").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDeleteDialog").assertDoesNotExist()
        assertEquals(emptyList<String>(), calls)

        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDelete.custom-history")
            .performScrollTo()
            .performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillDeleteConfirm").performClick()
        assertEquals(listOf("deleteSkill:custom-history"), calls)
    }

    @Test
    fun customSkillWithTargetOnlyHiddenWhenTargetMismatches() {
        val myOnlySkill = CloudSkillSpec(
            id = "custom-burmese-only",
            version = 1,
            label = "Burmese Only Style",
            assetPath = "user://custom-burmese-only",
            kind = CloudSkillKind.GENRE,
            targetOnly = "my",
            bookOnly = true,
            requiresExplicitConfirmation = true,
            approxPromptTokens = 250,
            isUserImported = true,
        )
        render(
            EpubUiState(
                selectedCloudSkillId = "custom-burmese-only",
                highTokenCloudSkillConfirmed = true,
                userCloudSkills = listOf(myOnlySkill),
            ),
            mode = AppMode.CLOUD,
            pair = LanguagePair("my", "en"),
        )
        compose.onNodeWithTag("vnmt.epub.cloudSkill")
            .assertTextContains("None (default)", substring = true)
        compose.onNodeWithTag("vnmt.epub.cloudSkillChoose").performClick()
        compose.onNodeWithTag("vnmt.epub.cloudSkillOption.custom-burmese-only").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.epub.cloudSkillCustomEmpty").assertExists()
    }

    @Test
    fun reviewScreenShowsGroupedFailedSummaryWhenFailedSegmentsPresent() {
        val reviewState = EpubUiState(
            phase = EpubPhase.TRANSLATED,
            failedBlocks = 3,
            flaggedBlocks = 1,
            reviewItems = listOf(
                EpubReviewItem(
                    blockId = BlockId("b1"),
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Letter 4",
                    blockOrder = 0,
                    sourceText = "First sentence",
                    translatedText = null,
                    status = SegmentStatus.FAILED,
                    failureDetail = "cloud-outcome-unknown",
                ),
                EpubReviewItem(
                    blockId = BlockId("b2"),
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Letter 4",
                    blockOrder = 1,
                    sourceText = "Second sentence",
                    translatedText = null,
                    status = SegmentStatus.FAILED,
                    failureDetail = "cloud-outcome-unknown",
                ),
                EpubReviewItem(
                    blockId = BlockId("b3"),
                    chapterPath = "OEBPS/ch1.xhtml",
                    chapterTitle = "Letter 4",
                    blockOrder = 2,
                    sourceText = "Third sentence",
                    translatedText = null,
                    status = SegmentStatus.FAILED,
                    failureDetail = "   ",
                ),
            ),
        )
        compose.setContent {
            VoxTheme(dark = false) {
                EpubReviewScreen(
                    epub = reviewState,
                    model = ModelState.NoModel,
                    textBusy = false,
                    onBack = {},
                    onEditSegment = { _, _ -> },
                    onAcceptFlagged = {},
                    onKeepOriginal = {},
                    onRetranslateSegment = {},
                    mode = AppMode.CLOUD,
                )
            }
        }
        compose.onNodeWithTag("vnmt.review.failedSummary").assertExists()
        compose.onNodeWithText("FAILED SUMMARY").assertExists()
        compose.onNodeWithText("cloud-outcome-unknown: 2").assertExists()
        compose.onNodeWithText("unknown: 1").assertExists()
    }
}
