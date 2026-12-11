package ai.voxnexus.mt.demo

import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.ui.LanguagePair.Side
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.Messages
import ai.voxnexus.mt.demo.ui.TranslateViewModel
import ai.voxnexus.mt.demo.ui.UiText
import ai.voxnexus.mt.demo.ui.screens.AboutScreen
import ai.voxnexus.mt.demo.ui.screens.HomeScreen
import ai.voxnexus.mt.demo.ui.screens.LanguagePickerScreen
import ai.voxnexus.mt.demo.ui.screens.LicensesScreen
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxTheme
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.net.toUri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleAutomation(intent)
        setContent {
            val ui by vm.ui.collectAsStateWithLifecycle()
            val dark = ui.dark
            LaunchedEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            VoxTheme(dark = dark) { App(dark) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAutomation(intent)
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
    private fun App(dark: Boolean) {
        val ui by vm.ui.collectAsStateWithLifecycle()
        val model by vm.model.collectAsStateWithLifecycle()
        var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
        BackHandler(enabled = screen != Screen.HOME) {
            screen = if (screen == Screen.LICENSES) Screen.ABOUT else Screen.HOME
        }

        val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                vm.importModel(uri)
                screen = Screen.HOME
            }
        }
        val pickModel = { importer.launch(arrayOf("application/octet-stream", "*/*")) }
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
                    onPickSource = { if (model is ModelState.Ready && !ui.running) screen = Screen.PICK_SOURCE },
                    onPickTarget = { if (model is ModelState.Ready && !ui.running) screen = Screen.PICK_TARGET },
                    onTranslate = vm::translateOrStop,
                    onToggleTheme = { vm.toggleTheme() },
                    onAbout = { screen = Screen.ABOUT },
                    onImport = pickModel,
                    onRetry = vm::retryModel,
                )
                Screen.PICK_SOURCE, Screen.PICK_TARGET -> {
                    val side = if (screen == Screen.PICK_SOURCE) Side.SOURCE else Side.TARGET
                    LanguagePickerScreen(
                        side = side,
                        languages = (model as? ModelState.Ready)?.info?.languages.orEmpty(),
                        selected = if (side == Side.SOURCE) ui.pair.source else ui.pair.target,
                        other = if (side == Side.SOURCE) ui.pair.target else ui.pair.source,
                        onPick = { vm.pick(side, it); screen = Screen.HOME },
                        onBack = { screen = Screen.HOME },
                    )
                }
                Screen.ABOUT -> AboutScreen(
                    model = model,
                    onImport = pickModel,
                    onLicenses = { screen = Screen.LICENSES },
                    onBack = { screen = Screen.HOME },
                )
                Screen.LICENSES -> LicensesScreen(onBack = { screen = Screen.ABOUT })
            }
        }
    }

    /** Opens the VoxHub SDK application page in the browser; without a browser the address is copied instead. */
    private fun applyForVoxHub() {
        val url = "https://${Links.VOXHUB}"
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (e: ActivityNotFoundException) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", url))
            Toast.makeText(this, getString(R.string.voxhub_no_browser, Links.VOXHUB), Toast.LENGTH_LONG).show()
        }
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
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

    private enum class Screen { HOME, PICK_SOURCE, PICK_TARGET, ABOUT, LICENSES }

    companion object {
        const val EXTRA_CASES = "vnmt.cases"
        const val EXTRA_PAIR = "vnmt.pair"
    }
}
