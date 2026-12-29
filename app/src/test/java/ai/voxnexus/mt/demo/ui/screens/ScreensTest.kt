package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.cloud.ApiKeyEditAction
import ai.voxnexus.mt.demo.cloud.AppMode
import ai.voxnexus.mt.demo.cloud.CloudConfigPersistence
import ai.voxnexus.mt.demo.cloud.CloudConfigStore
import ai.voxnexus.mt.demo.cloud.CloudPingStatusStore
import ai.voxnexus.mt.demo.cloud.CloudProfileStore
import ai.voxnexus.mt.demo.cloud.CloudProviderProfile
import ai.voxnexus.mt.demo.cloud.CloudProviderType
import ai.voxnexus.mt.demo.cloud.CloudSettingsController
import ai.voxnexus.mt.demo.cloud.ConnectionCheckResult
import ai.voxnexus.mt.demo.cloud.ConsentRecord
import ai.voxnexus.mt.demo.cloud.ConsentStore
import ai.voxnexus.mt.demo.cloud.PersistedCloudConfig
import ai.voxnexus.mt.demo.cloud.PingStorageBackend
import ai.voxnexus.mt.demo.cloud.ProfileStorageBackend
import ai.voxnexus.mt.demo.cloud.SecretKeyStore
import ai.voxnexus.mt.demo.cloud.StoredSecretMeta
import ai.voxnexus.mt.demo.cloud.maskApiKey
import ai.voxnexus.mt.demo.engine.EngineInfo
import ai.voxnexus.mt.demo.engine.ModelState
import ai.voxnexus.mt.demo.engine.NativeResult
import ai.voxnexus.mt.demo.engine.PartialListener
import ai.voxnexus.mt.demo.engine.Translation
import ai.voxnexus.mt.demo.engine.TranslationBackend
import ai.voxnexus.mt.demo.engine.Translator
import ai.voxnexus.mt.demo.model.ModelException
import ai.voxnexus.mt.demo.model.PreparedModel
import ai.voxnexus.mt.demo.ui.LanguagePair
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.UiState
import ai.voxnexus.mt.demo.ui.UiText
import ai.voxnexus.mt.demo.ui.theme.VoxTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

private object NoBackend : TranslationBackend {
    override val languages = listOf("en", "zh-Hans", "ja")
    override fun translate(text: String, source: String, target: String, listener: PartialListener?): NativeResult =
        throw UnsupportedOperationException()
    override fun cancel() {}
    override fun close() {}
}

private val INFO = EngineInfo(
    modelName = "VoxNexus-MT-0.6B-Q4_0.gguf",
    modelBytes = 362_850_848,
    modelSource = PreparedModel.Source.BUNDLED,
    engineVersion = "0.1.0",
    cpuVariant = "android_armv8.6_1",
    languages = NoBackend.languages,
    copyMs = 0,
    initMs = 400,
)

private val READY = ModelState.Ready(Translator(NoBackend), INFO)

/** Screens rendered on the JVM (Robolectric) with fake state: what is shown and which callbacks fire. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class HomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()

    private fun home(
        ui: UiState,
        model: ModelState = READY,
        mode: AppMode = AppMode.LOCAL,
    ) = compose.setContent {
        VoxTheme(dark = false, cloud = mode == AppMode.CLOUD) {
            HomeScreen(
                ui = ui,
                model = model,
                dark = false,
                onInput = { calls += "input:$it" },
                onClear = { calls += "clear" },
                onPaste = { calls += "paste" },
                onCopy = { calls += "copy" },
                onSwap = { calls += "swap" },
                onPickSource = { calls += "pickSource" },
                onPickTarget = { calls += "pickTarget" },
                onTranslate = { calls += "translate" },
                onToggleTheme = { calls += "theme" },
                onAbout = { calls += "about" },
                onImport = { calls += "import" },
                onRetry = { calls += "retry" },
                mode = mode,
            )
        }
    }

    private val pair = LanguagePair("my", "en")

    @Test
    fun readyWithInputTranslates() {
        home(UiState(pair, input = "Good morning"))
        compose.onNodeWithTag("vnmt.from").assertTextContains(Languages.nativeName(pair.source))
        compose.onNodeWithTag("vnmt.translate").assertIsEnabled().performClick()
        compose.onNodeWithTag("vnmt.swap").performClick()
        assertEquals(listOf("translate", "swap"), calls)
    }

    @Test
    fun typingReportsTheText() {
        home(UiState(pair))
        compose.onNodeWithTag("vnmt.translate").assertIsNotEnabled()
        compose.onNodeWithTag("vnmt.input").performTextInput("Hello")
        assertEquals(listOf("input:Hello"), calls)
    }

    @Test
    fun runningOffersStopAndLocksThePair() {
        home(UiState(pair, input = "Good morning", output = "\u65e9", outputLanguage = "zh-Hans", running = true))
        compose.onNodeWithTag("vnmt.translate").assertIsEnabled().assertTextContains("Stop")
        compose.onNodeWithTag("vnmt.swap").assertIsNotEnabled()
        compose.onNodeWithTag("vnmt.clear").assertIsNotEnabled()
        compose.onNodeWithTag("vnmt.output").assertTextContains("\u65e9")
    }

    @Test
    fun reverseDirectionIsDisabledWhenItsTargetWouldBeUnsupported() {
        home(UiState(LanguagePair("ru", "en"), input = "Hello"))
        compose.onNodeWithTag("vnmt.swap").assertIsNotEnabled()
    }

    @Test
    fun showsResultAndStats() {
        val result = Translation("\u65e9\u4e0a\u597d\u3002", false, false, 4, 5, 39.0, 46.0, 37.0, 160.0)
        home(UiState(pair, input = "Good morning.", output = result.text, outputLanguage = "zh-Hans", result = result))
        compose.onNodeWithTag("vnmt.output").assertTextContains(result.text)
        compose.onNodeWithTag("vnmt.stats").assertTextContains("encode 39", substring = true)
        compose.onNodeWithTag("vnmt.copy").performClick()
        assertEquals(listOf("copy"), calls)
    }

    @Test
    fun errorKeepsThePartialTranslation() {
        home(
            UiState(
                pair, input = "a\nb", output = "A", outputLanguage = "zh-Hans",
                error = UiText(R.string.error_inference, listOf("boom")),
            ),
        )
        compose.onNodeWithTag("vnmt.output").assertTextContains("A")
        compose.onNodeWithTag("vnmt.error").assertTextContains("Translation failed (boom).")
    }

    @Test
    fun withoutModelOffersImport() {
        home(UiState(pair, input = "Hello"), ModelState.NoModel)
        compose.onNodeWithTag("vnmt.translate").assertIsNotEnabled()
        compose.onNodeWithTag("vnmt.swap").assertIsNotEnabled()
        // where to get the model: a link to its Hugging Face page, opened in the browser
        compose.onNodeWithTag("vnmt.modelLink").assertTextContains("Download it from Hugging Face", substring = true)
        compose.onNodeWithTag("vnmt.modelUrl").assertTextContains(Links.MODEL_URL, substring = true)
        compose.onNodeWithTag("vnmt.import").assertIsDisplayed().performClick()
        assertEquals(listOf("import"), calls)
    }

    @Test
    fun failedModelOffersRetryAndImport() {
        home(UiState(pair), ModelState.Failed(ModelException(ModelException.Kind.DAMAGED)))
        compose.onNodeWithTag("vnmt.error").assertTextContains("The model file is incomplete or damaged.")
        compose.onNodeWithTag("vnmt.modelUrl").assertTextContains(Links.MODEL_URL, substring = true)
        compose.onNodeWithTag("vnmt.retry").performClick()
        compose.onNodeWithTag("vnmt.import").performClick()
        assertEquals(listOf("retry", "import"), calls)
    }

    @Test
    @Config(qualifiers = "zh-rCN-w411dp-h891dp")
    fun simplifiedChineseUi() {
        home(UiState(LanguagePair("en", "zh-Hans"), input = "Hello"))
        compose.onNodeWithTag("vnmt.translate").assertTextContains("\u7ffb\u8bd1")
    }

    @Test
    @Config(qualifiers = "zh-rTW-w411dp-h891dp")
    fun traditionalChineseUi() {
        home(UiState(LanguagePair("en", "zh-Hans"), input = "Hello"))
        compose.onNodeWithTag("vnmt.translate").assertTextContains("\u7ffb\u8b6f")
        // the language card shows endonyms; the card labels name the language in the UI language
        compose.onNodeWithTag("vnmt.to").assertTextContains("\u7b80\u4f53\u4e2d\u6587")
        compose.onNodeWithText("\u8b6f\u6587 \u00b7 \u7c21\u9ad4\u4e2d\u6587").assertExists()
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun compactPortraitTopBarDisplaysWordmarkWithoutClipping() {
        home(UiState(pair))
        compose.onNodeWithTag("vnmt.wordmark").assertIsDisplayed().assertTextContains("SkimLingo")
        val logoBounds = compose.onNodeWithTag("vnmt.logo").getUnclippedBoundsInRoot()
        val wordmarkBounds = compose.onNodeWithTag("vnmt.wordmark").getUnclippedBoundsInRoot()
        val epubBounds = compose.onNodeWithTag("vnmt.epub").getUnclippedBoundsInRoot()
        val themeBounds = compose.onNodeWithTag("vnmt.theme").getUnclippedBoundsInRoot()
        val aboutBounds = compose.onNodeWithTag("vnmt.about").getUnclippedBoundsInRoot()
        val logoWidth = logoBounds.right - logoBounds.left
        assertTrue("Logo slot should have ample width in portrait (actual=$logoWidth)", logoWidth >= 120.dp)
        assertTrue("Wordmark should stay single-line", wordmarkBounds.bottom - wordmarkBounds.top <= 40.dp)
        assertTrue("EPUB button should not overlap logo", epubBounds.left >= logoBounds.right)
        assertTrue("Theme button should not overlap EPUB", themeBounds.left >= epubBounds.right)
        assertTrue("About button should not overlap theme", aboutBounds.left >= themeBounds.right)
        assertTrue("Top bar should fit within 360dp (right=${aboutBounds.right})", aboutBounds.right <= 360.dp)
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("vnmt.wordmark")
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action?.invoke(layouts)
        assertTrue("Expected text layout result for wordmark", layouts.isNotEmpty())
        val layout = layouts.first()
        assertEquals(1, layout.lineCount)
        assertFalse("Wordmark should not be ellipsized in portrait", layout.isLineEllipsized(0))
        compose.onNodeWithTag("vnmt.epub").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.theme").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.about").assertIsDisplayed()
    }

    @Test
    fun cloudModeShowsCloudHeaderAndEmptyStateWithoutOfflineWording() {
        home(UiState(pair), model = ModelState.NoModel, mode = AppMode.CLOUD)
        compose.onNodeWithTag("vnmt.homeTitle").assertTextContains("Translate with Cloud.")
        compose.onNodeWithTag("vnmt.homeSubtitle").assertTextContains("configured provider", substring = true)
        compose.onNodeWithText("On your phone. Nothing leaves it.").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.emptySubtitle").assertTextContains("configured Cloud provider", substring = true)
        compose.onNodeWithText("Your words, understood, without a connection.").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.status").assertTextContains("Cloud")
        compose.onNodeWithTag("vnmt.noModelCard").assertDoesNotExist()
    }

    @Test
    fun localModeKeepsOfflineHeaderAndEmptyStateCopy() {
        home(UiState(pair), model = READY, mode = AppMode.LOCAL)
        compose.onNodeWithTag("vnmt.homeTitle").assertTextContains("Translate offline.")
        compose.onNodeWithTag("vnmt.homeSubtitle").assertTextContains("On your phone. Nothing leaves it.")
        compose.onNodeWithTag("vnmt.emptySubtitle").assertTextContains("Your words, understood, without a connection.")
    }

    @Test
    fun localNoModelAfterDeleteShowsFullGuidanceCardWithoutStaleOutputOrStats() {
        val stale = Translation("old", false, false, 4, 5, 10.0, 12.0, 15.0, 40.0)
        home(
            UiState(pair, input = "Hi", output = "old", outputLanguage = "en", result = stale),
            model = ModelState.NoModel,
            mode = AppMode.LOCAL,
        )
        compose.onNodeWithTag("vnmt.noModelCard").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.import").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.copy").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.output").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.stats").assertDoesNotExist()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class LanguagePickerScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun searchFiltersAndPicks() {
        val picked = mutableListOf<String>()
        compose.setContent {
            VoxTheme(dark = false) {
                LanguagePickerScreen(
                    side = LanguagePair.Side.TARGET,
                    languages = listOf("en", "zh-Hans", "ja"),
                    selected = "zh-Hans",
                    other = "en",
                    onPick = { picked += it },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithTag("vnmt.search").performTextInput("japan")
        compose.onNodeWithTag("vnmt.lang.en").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.lang.ja").performClick()
        assertEquals(listOf("ja"), picked)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class AboutScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun showsPrivacyAndOpensLicenses() {
        var licenses = 0
        compose.setContent { VoxTheme(dark = false) { AboutScreen(READY, onImport = {}, onLicenses = { licenses++ }, onBack = {}) } }
        compose.onNodeWithTag("vnmt.aboutModelUrl").performScrollTo()
            .assertTextContains(Links.MODEL_URL, substring = true)
        compose.onNodeWithTag("vnmt.privacy").performScrollTo()
            .assertTextContains("Local Mode runs entirely on this phone", substring = true)
            .assertTextContains("Optional Cloud Mode (BYOK)", substring = true)
        compose.onNodeWithTag("vnmt.modelLicense").performScrollTo()
            .assertTextContains("VoxNexus MT Community License 1.0: ${Links.MODEL_LICENSE}", substring = true)
        compose.onNodeWithTag("vnmt.licenses").performScrollTo().performClick()
        assertEquals(1, licenses)
    }

    @Test
    fun deleteImportedModelRequiresConfirmationAndCancelHasNoSideEffect() {
        var deletes = 0
        compose.setContent {
            VoxTheme(dark = false) {
                AboutScreen(
                    model = READY,
                    onImport = {},
                    onLicenses = {},
                    onBack = {},
                    canDeleteModel = true,
                    onDeleteModel = { deletes++ },
                )
            }
        }
        compose.onNodeWithTag("vnmt.aboutDeleteModel").performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.aboutDeleteModelDialog").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.aboutDeleteModelCancel").performClick()
        assertEquals(0, deletes)

        compose.onNodeWithTag("vnmt.aboutDeleteModel").performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.aboutDeleteModelConfirm").performClick()
        assertEquals(1, deletes)
    }

    @Test
    fun hidesDeleteActionWhenNoImportedModelPresent() {
        compose.setContent {
            VoxTheme(dark = false) {
                AboutScreen(
                    model = READY,
                    onImport = {},
                    onLicenses = {},
                    onBack = {},
                    canDeleteModel = false,
                )
            }
        }
        compose.onNodeWithTag("vnmt.aboutDeleteModel").assertDoesNotExist()
    }

    @Test
    fun showsLiveImportingAndLoadingStatusInsteadOfNoModel() {
        compose.setContent {
            VoxTheme(dark = false) {
                AboutScreen(
                    model = ModelState.Importing(0.42f),
                    onImport = {},
                    onLicenses = {},
                    onBack = {},
                    modelActionBusy = true,
                )
            }
        }
        compose.onNodeWithText("Importing model 42%").assertIsDisplayed()
        compose.onNodeWithText("No model").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.aboutImport").assertIsNotEnabled()
    }

}

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class LicensesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun everyLicenseTextIsBundled() {
        val assets = RuntimeEnvironment.getApplication().assets
        for (c in OSS_COMPONENTS) {
            val text = assets.open("licenses/${c.file}").use { it.readBytes().decodeToString() }
            assertTrue("${c.file} is empty", text.isNotBlank())
        }
    }

    @Test
    fun aBundledModelCarriesItsTerms() {
        val assets = RuntimeEnvironment.getApplication().assets
        val models = assets.list("models").orEmpty().toSet()
        if ("model.json" !in models) return // built without voxnexusMt.model
        for (t in MODEL_TERMS) {
            val text = assets.open("models/${t.file}").use { it.readBytes().decodeToString() }
            assertTrue("models/${t.file} is empty", text.isNotBlank())
        }
    }

    @Test
    fun opensALicense() {
        compose.setContent { VoxTheme(dark = false) { LicensesScreen(onBack = {}) } }
        compose.onNodeWithText(OSS_COMPONENTS[1].name).performClick()
        compose.onNodeWithText("Permission is hereby granted", substring = true).assertExists()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class CloudSettingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakePingBackend : PingStorageBackend {
        val data = linkedMapOf<String, String>()
        override fun getString(key: String): String? = data[key]
        override fun commit(puts: Map<String, String?>): Boolean {
            for ((k, v) in puts) {
                if (v == null) data.remove(k) else data[k] = v
            }
            return true
        }
    }

    private class FakeProfileBackend : ProfileStorageBackend {
        val data = linkedMapOf<String, String>()
        override fun getString(key: String): String? = data[key]
        override fun commit(puts: Map<String, String?>): Boolean {
            for ((k, v) in puts) {
                if (v == null) data.remove(k) else data[k] = v
            }
            return true
        }
    }

    private class FakeSecretKeyStore : SecretKeyStore {
        private val keys = linkedMapOf<String, String>()
        private val markers = linkedMapOf<String, Long>()
        private var nextMarker = 1L

        override fun put(providerId: String, rawKey: String): StoredSecretMeta {
            val trimmed = rawKey.trim()
            keys[providerId] = trimmed
            markers[providerId] = nextMarker++
            return StoredSecretMeta(
                isConfigured = true,
                maskedPreview = maskApiKey(trimmed),
                updatedAtEpochMs = 10_000L,
            )
        }

        override fun delete(providerId: String) {
            keys.remove(providerId)
            markers[providerId] = nextMarker++
        }

        override fun getMeta(providerId: String): StoredSecretMeta {
            val raw = keys[providerId] ?: return StoredSecretMeta.unconfigured()
            return StoredSecretMeta(
                isConfigured = true,
                maskedPreview = maskApiKey(raw),
                updatedAtEpochMs = 10_000L,
            )
        }

        override fun readForExecution(providerId: String): CharArray? =
            keys[providerId]?.toCharArray()

        override fun marker(providerId: String): Long = markers[providerId] ?: 0L
    }

    private class FakeConfigPersistence : CloudConfigPersistence {
        var durable: PersistedCloudConfig? = null
        override fun read(): PersistedCloudConfig =
            durable ?: PersistedCloudConfig(null, null, null, null)

        override fun commit(next: PersistedCloudConfig?): Boolean {
            durable = next
            return true
        }
    }

    private class FakeConsentStore : ConsentStore {
        var current: ConsentRecord? = null
        override fun record(): ConsentRecord? = current
        override fun grant(record: ConsentRecord) {
            current = record
        }

        override fun revoke() {
            current = null
        }
    }

    private fun configuredController(
        initialLatencyMs: Long? = null,
    ): CloudSettingsController {
        val controller = CloudSettingsController(
            configStore = CloudConfigStore(FakeConfigPersistence()),
            profileStore = CloudProfileStore(FakeProfileBackend()),
            secretKeyStore = FakeSecretKeyStore(),
            consentStore = FakeConsentStore(),
            legacyCredentialStore = null,
            pingStatusStore = CloudPingStatusStore(FakePingBackend()) { 1_700_000_000_000L },
        )
        val profile = CloudProviderProfile(
            id = "gemini",
            displayName = "Gemini",
            type = CloudProviderType.GEMINI,
            endpoint = CloudProviderType.GEMINI.defaultEndpoint,
            modelId = "gemma-4-26b-a4b-it",
        )
        controller.saveProfile(
            profile = profile,
            apiKeyAction = ApiKeyEditAction.Replace("AIzaSyUiTestSecret12345"),
            makeActive = true,
            verifiedPingLatencyMs = initialLatencyMs,
        ).getOrThrow()
        return controller
    }

    @Test
    fun showsPersistedLastPingLatencyWithoutAutoPing() {
        val controller = configuredController(initialLatencyMs = 1107L)
        var pingCalls = 0
        compose.setContent {
            VoxTheme(dark = false) {
                CloudSettingsScreen(
                    controller = controller,
                    onBack = {},
                    onPing = { _, _, _ ->
                        pingCalls++
                        ConnectionCheckResult.Success(latencyMs = 999L)
                    },
                    loadUsageSection = false,
                )
            }
        }
        compose.onNodeWithTag("vnmt.cloudLastPing").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.cloudLastPing").assertTextContains("Last ping: 1107 ms")
        assertEquals(0, pingCalls)
    }

    @Test
    fun omitsLastPingLatencyWhenUntested() {
        val controller = configuredController(initialLatencyMs = null)
        compose.setContent {
            VoxTheme(dark = false) {
                CloudSettingsScreen(
                    controller = controller,
                    onBack = {},
                    onPing = { _, _, _ -> ConnectionCheckResult.Success(latencyMs = 450L) },
                    loadUsageSection = false,
                )
            }
        }
        compose.onNodeWithTag("vnmt.cloudProviderCard").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.cloudLastPing").assertDoesNotExist()
    }

    @Test
    fun clearsLastPingLatencyWhenTestConnectionFails() {
        val controller = configuredController(initialLatencyMs = 1107L)
        compose.setContent {
            VoxTheme(dark = false) {
                CloudSettingsScreen(
                    controller = controller,
                    onBack = {},
                    onPing = { _, _, _ ->
                        ConnectionCheckResult.Failure("Connection timed out.")
                    },
                    loadUsageSection = false,
                )
            }
        }
        compose.onNodeWithTag("vnmt.cloudLastPing").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.cloudTestConnection").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("vnmt.cloudLastPing").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.cloudConnectionStatus").assertTextContains("Connection timed out.")
    }
}
