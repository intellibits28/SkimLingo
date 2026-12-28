package ai.voxnexus.mt.demo

import ai.voxnexus.mt.demo.book.BookFormat
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.cloud.CloudSettingsController
import ai.voxnexus.mt.demo.cloud.SharedPreferencesAppModeStore
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.service.BookTranslationService
import ai.voxnexus.mt.demo.ui.LanguagePair
import ai.voxnexus.mt.demo.ui.LanguagePair.Side
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.Messages
import ai.voxnexus.mt.demo.ui.TranslateViewModel
import ai.voxnexus.mt.demo.ui.UiText
import ai.voxnexus.mt.demo.ui.screens.AboutScreen
import ai.voxnexus.mt.demo.ui.screens.CloudSettingsScreen
import ai.voxnexus.mt.demo.ui.screens.EpubGlossaryScreen
import ai.voxnexus.mt.demo.ui.screens.EpubReviewScreen
import ai.voxnexus.mt.demo.ui.screens.EpubScreen
import ai.voxnexus.mt.demo.ui.screens.HomeScreen
import ai.voxnexus.mt.demo.ui.screens.LanguagePickerScreen
import ai.voxnexus.mt.demo.ui.screens.LicensesScreen
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxTheme
import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private val vm: TranslateViewModel by viewModels()
    private var openEpubRequested by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            handleAutomation(intent)
            handleNavigationIntent(intent)
        }
        setContent {
            val ui by vm.ui.collectAsStateWithLifecycle()
            val dark = ui.dark
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            val modeStore = remember { SharedPreferencesAppModeStore(this) }
            var mode by rememberSaveable { mutableStateOf(modeStore.load()) }
            VoxTheme(dark = dark, cloud = mode == AppMode.CLOUD) {
                App(dark, mode) { next ->
                    mode = next
                    modeStore.save(next)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutomation(intent)
        handleNavigationIntent(intent)
    }

    private fun handleNavigationIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(BookTranslationService.EXTRA_OPEN_EPUB, false) == true) {
            openEpubRequested = true
        }
    }

    /**
     * Debug builds: `am start ... --es vnmt.cases cases.tsv` runs a test file (see TranslateViewModel.runCases);
     */
    private fun handleAutomation(intent: Intent?) {
        if (!BuildConfig.DEBUG) return
        intent?.getStringExtra(EXTRA_CASES)?.let { vm.runCases(it) }
    }


    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    private fun App(dark: Boolean, mode: AppMode, onModeChange: (AppMode) -> Unit) {
        val ui by vm.ui.collectAsStateWithLifecycle()
        val epubUi by vm.epubUi.collectAsStateWithLifecycle()
        val model by vm.model.collectAsStateWithLifecycle()
        val hasImportedModel by vm.hasImportedModel.collectAsStateWithLifecycle()
        val modelTransitioning = model is ModelState.Preparing ||
            model is ModelState.Importing ||
            model is ModelState.Loading
        var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
        var languagePickerReturn by rememberSaveable { mutableStateOf(Screen.HOME) }
        var cloudSettingsReturn by rememberSaveable { mutableStateOf(Screen.HOME) }
        LaunchedEffect(openEpubRequested) {
            if (openEpubRequested) {
                screen = Screen.EPUB
                openEpubRequested = false
            }
        }
        BackHandler(enabled = screen != Screen.HOME) {
            screen = when (screen) {
                Screen.LICENSES -> Screen.ABOUT
                Screen.EPUB_REVIEW, Screen.EPUB_GLOSSARY -> Screen.EPUB
                Screen.PICK_SOURCE, Screen.PICK_TARGET -> languagePickerReturn
                Screen.CLOUD_SETTINGS -> cloudSettingsReturn
                else -> Screen.HOME
            }
        }

        val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                vm.importModel(uri)
            }
        }
        val pickModel = { importer.launch(arrayOf("application/octet-stream", "*/*")) }

        val epubOpener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                vm.importEpub(uri)
                screen = Screen.EPUB
            }
        }
        val openEpub = {
            epubOpener.launch(
                arrayOf(
                    "application/epub+zip",
                    "text/markdown",
                    "text/x-markdown",
                    "text/plain",
                    "application/octet-stream",
                    "*/*",
                ),
            )
        }

        val epubCreator = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/epub+zip"),
        ) { uri ->
            if (uri != null) {
                vm.exportEpub(uri)
            }
        }
        val markdownCreator = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/markdown"),
        ) { uri ->
            if (uri != null) {
                vm.exportEpub(uri)
            }
        }
        val textCreator = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain"),
        ) { uri ->
            if (uri != null) {
                vm.exportEpub(uri)
            }
        }
        val exportEpub = {
            val fileName = vm.suggestedEpubExportFileName()
            when (vm.suggestedEpubExportFormat()) {
                BookFormat.EPUB -> epubCreator.launch(fileName)
                BookFormat.MARKDOWN -> markdownCreator.launch(fileName)
                BookFormat.TEXT -> textCreator.launch(fileName)
            }
        }
        val glossaryOpener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                vm.importEpubGlossary(uri)
            }
        }
        val importGlossary = {
            glossaryOpener.launch(arrayOf("application/json", "text/plain", "*/*"))
        }
        val glossaryCreator = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri != null) {
                vm.exportEpubGlossary(uri)
            }
        }
        val exportGlossary = {
            glossaryCreator.launch(vm.suggestedEpubGlossaryFileName())
        }
        val cloudSkillOpener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                vm.importEpubCloudSkill(uri)
            }
        }
        val importCloudSkill = {
            cloudSkillOpener.launch(
                arrayOf("text/markdown", "text/x-markdown", "text/plain", "*/*"),
            )
        }
        val notificationPermissionLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission(),
        ) {
            vm.translateOrStopEpub()
        }
        val translateOrStopEpub = {
            if (epubUi.isTranslatingActive) {
                vm.translateOrStopEpub()
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                vm.translateOrStopEpub()
            }
        }

        val importFailed = getString(R.string.error_import)
        LaunchedEffect(Unit) {
            vm.importErrors.collect { e ->
                Toast.makeText(this@MainActivity, importFailed + " " + messageOf(e), Toast.LENGTH_LONG).show()
            }
        }


        Box(
            Modifier
                .fillMaxSize()
                .background(LocalVox.current.paper)
                .safeDrawingPadding()
                .semantics { testTagsAsResourceId = true },
        ) {
            when (screen) {
                Screen.HOME -> HomeScreen(
                    ui = ui,
                    model = model,
                    dark = dark,
                    onInput = vm::setInput,
                    onClear = vm::clearInput,
                    onPaste = { clipboardText()?.let { vm.setInput(ui.input + it) } },
                    onCopy = { copy(ui.output) },
                    onSwap = vm::swap,
                    onPickSource = {
                        if ((model is ModelState.Ready || mode == AppMode.CLOUD) && !ui.busy && !epubUi.busy) {
                            languagePickerReturn = Screen.HOME
                            screen = Screen.PICK_SOURCE
                        }
                    },
                    onPickTarget = {
                        if ((model is ModelState.Ready || mode == AppMode.CLOUD) && !ui.busy && !epubUi.busy) {
                            languagePickerReturn = Screen.HOME
                            screen = Screen.PICK_TARGET
                        }
                    },
                    // WP-07: ViewModel branches Local/Cloud by
                    // AppMode; explicit pause retry/discard only.
                    onTranslate = vm::translateOrStop,
                    onCloudRetry = vm::retryCloudPause,
                    onCloudDiscard = vm::discardCloudPause,
                    onToggleTheme = { vm.toggleTheme() },
                    onAbout = { screen = Screen.ABOUT },
                    onImport = pickModel,
                    onRetry = vm::retryModel,
                    onOpenEpub = { screen = Screen.EPUB },
                    mode = mode,
                    onModeChange = onModeChange,
                    onOpenCloudSettings = {
                        cloudSettingsReturn = Screen.HOME
                        screen = Screen.CLOUD_SETTINGS
                    },
                )
                Screen.EPUB -> EpubScreen(
                    epub = epubUi,
                    pair = ui.pair,
                    model = model,
                    textBusy = ui.busy,
                    onBack = { screen = Screen.HOME },
                    onPickSource = {
                        if ((model is ModelState.Ready || mode == AppMode.CLOUD) && !ui.busy && !epubUi.busy) {
                            languagePickerReturn = Screen.EPUB
                            screen = Screen.PICK_SOURCE
                        }
                    },
                    onPickTarget = {
                        if ((model is ModelState.Ready || mode == AppMode.CLOUD) && !ui.busy && !epubUi.busy) {
                            languagePickerReturn = Screen.EPUB
                            screen = Screen.PICK_TARGET
                        }
                    },
                    onSwap = vm::swap,
                    onOpenEpub = openEpub,
                    onClearBook = vm::clearEpub,
                    onCancelOperation = vm::cancelEpub,
                    onSelectMode = vm::setEpubOutputMode,
                    onToggleChapter = vm::toggleEpubChapter,
                    onSelectAllChapters = vm::selectAllEpubChapters,
                    // WP-06B EPUB Cloud dispatch; WP-07 Home
                    // Cloud dispatch wired above.
                    onTranslateOrStop = translateOrStopEpub,
                    onCloudRetry = { (application as VnmtApp).epubRuntime.retryCloudPause() },
                    onCloudDiscard = { (application as VnmtApp).epubRuntime.discardCloudPause() },
                    onSelectCloudSkill = vm::setEpubCloudSkill,
                    onImportCloudSkill = importCloudSkill,
                    onDeleteCloudSkill = vm::deleteEpubCloudSkill,
                    onPauseTranslation = vm::pauseEpub,
                    onResumeTranslation = vm::resumeEpub,
                    onOpenReview = { screen = Screen.EPUB_REVIEW },
                    onOpenGlossary = { screen = Screen.EPUB_GLOSSARY },
                    onExport = exportEpub,
                    onImportModel = pickModel,
                    onRetryModel = vm::retryModel,
                    mode = mode,
                    onModeChange = onModeChange,
                    onOpenCloudSettings = {
                        cloudSettingsReturn = Screen.EPUB
                        screen = Screen.CLOUD_SETTINGS
                    },
                )
                Screen.EPUB_REVIEW -> EpubReviewScreen(
                    epub = epubUi,
                    model = model,
                    textBusy = ui.busy,
                    onBack = { screen = Screen.EPUB },
                    onEditSegment = vm::editEpubSegment,
                    onAcceptFlagged = vm::acceptEpubFlaggedSegment,
                    onKeepOriginal = vm::keepOriginalEpubSegment,
                    onRetranslateSegment = vm::retranslateEpubSegment,
                    onAcceptAllByFlag = vm::acceptAllEpubFlaggedByReason,
                    mode = mode,
                    onCloudRetry = { (application as VnmtApp).epubRuntime.retryCloudPause() },
                    onCloudDiscard = { (application as VnmtApp).epubRuntime.discardCloudPause() },
                )
                Screen.EPUB_GLOSSARY -> EpubGlossaryScreen(
                    epub = epubUi,
                    pair = ui.pair,
                    textBusy = ui.busy,
                    onBack = { screen = Screen.EPUB },
                    onSaveEntry = vm::saveEpubGlossaryEntry,
                    onDeleteEntry = vm::deleteEpubGlossaryEntry,
                    onImportGlossary = importGlossary,
                    onExportGlossary = exportGlossary,
                )
                Screen.PICK_SOURCE, Screen.PICK_TARGET -> {
                    val side = if (screen == Screen.PICK_SOURCE) Side.SOURCE else Side.TARGET
                    LanguagePickerScreen(
                        side = side,
                        languages = LanguagePair.choices(side, (model as? ModelState.Ready)?.info?.languages?.takeIf { it.isNotEmpty() } ?: ai.voxnexus.mt.demo.ui.Languages.FALLBACK_CODES),
                        selected = if (side == Side.SOURCE) ui.pair.source else ui.pair.target,
                        other = if (side == Side.SOURCE) ui.pair.target else ui.pair.source,
                        onPick = { vm.pick(side, it); screen = languagePickerReturn },
                        onBack = { screen = languagePickerReturn },
                    )
                }
                Screen.CLOUD_SETTINGS -> CloudSettingsScreen(
                    controller = remember { CloudSettingsController(this@MainActivity) },
                    onBack = { screen = cloudSettingsReturn },
                )
                Screen.ABOUT -> AboutScreen(
                    model = model,
                    onImport = pickModel,
                    onLicenses = { screen = Screen.LICENSES },
                    onBack = { screen = Screen.HOME },
                    canDeleteModel = hasImportedModel,
                    modelActionBusy = modelTransitioning || ui.busy || epubUi.busy,
                    onDeleteModel = vm::deleteImportedModel,
                )
                Screen.LICENSES -> LicensesScreen(onBack = { screen = Screen.ABOUT })
            }
        }
    }

    private fun text(t: UiText): String = getString(t.id, *t.args.toTypedArray())

    private fun messageOf(e: Throwable): String {
        val t = Messages.model(e)
        return getString(t.id, *t.args.toTypedArray())
    }

    private fun clipboardText(): String? =
        getSystemService(ClipboardManager::class.java).primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()

    private fun copy(text: String) {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText(getString(R.string.translation), text))
        // Android 13 and later show their own confirmation
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
        }
    }

    private enum class Screen { HOME, EPUB, EPUB_REVIEW, EPUB_GLOSSARY, PICK_SOURCE, PICK_TARGET, ABOUT, LICENSES, CLOUD_SETTINGS }

    companion object {
        const val EXTRA_CASES = "vnmt.cases"
    }
}
