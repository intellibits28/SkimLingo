package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.cloud.CloudConfigPersistence
import ai.voxnexus.mt.demo.cloud.CloudConfigStore
import ai.voxnexus.mt.demo.cloud.CloudPingStatusStore
import ai.voxnexus.mt.demo.cloud.CloudProfileStore
import ai.voxnexus.mt.demo.cloud.CloudProviderType
import ai.voxnexus.mt.demo.cloud.CloudSettingsController
import ai.voxnexus.mt.demo.cloud.ConsentRecord
import ai.voxnexus.mt.demo.cloud.ConsentStore
import ai.voxnexus.mt.demo.cloud.PersistedCloudConfig
import ai.voxnexus.mt.demo.cloud.PingStorageBackend
import ai.voxnexus.mt.demo.cloud.ProfileStorageBackend
import ai.voxnexus.mt.demo.cloud.SecretKeyStore
import ai.voxnexus.mt.demo.cloud.StoredSecretMeta
import ai.voxnexus.mt.demo.cloud.maskApiKey
import ai.voxnexus.mt.demo.ui.Links
import ai.voxnexus.mt.demo.ui.theme.VoxTheme
import android.content.ActivityNotFoundException
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class CloudApiKeyGuideScreenTest {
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

    private fun emptyController(secretStore: FakeSecretKeyStore = FakeSecretKeyStore()): CloudSettingsController =
        CloudSettingsController(
            configStore = CloudConfigStore(FakeConfigPersistence()),
            profileStore = CloudProfileStore(FakeProfileBackend()),
            secretKeyStore = secretStore,
            consentStore = FakeConsentStore(),
            legacyCredentialStore = null,
            pingStatusStore = CloudPingStatusStore(FakePingBackend()) { 1_700_000_000_000L },
        )

    @Test
    fun emptyCardOpensGuideAndBrowserFallbackAppearsWhenNoBrowserInstalled() {
        val openedUrls = mutableListOf<String>()
        var failOpen = true
        val uriHandler = object : UriHandler {
            override fun openUri(uri: String) {
                openedUrls += uri
                if (failOpen) throw ActivityNotFoundException("No browser")
            }
        }
        val controller = emptyController()
        compose.setContent {
            CompositionLocalProvider(LocalUriHandler provides uriHandler) {
                VoxTheme(dark = false) {
                    CloudSettingsScreen(
                        controller = controller,
                        onBack = {},
                        loadUsageSection = false,
                    )
                }
            }
        }

        compose.onNodeWithTag("vnmt.cloudGetApiKeyEntry").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vnmt.cloudApiKeyGuideSheet").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.cloudGuideHost").assertTextContains(Links.GEMINI_API_KEY)

        compose.onNodeWithTag("vnmt.cloudGuideOpenConsole").performScrollTo().performClick()
        assertEquals(listOf(Links.GEMINI_API_KEY_URL), openedUrls)
        compose.onNodeWithTag("vnmt.cloudGuideOpenFallback")
            .performScrollTo()
            .assertTextContains(Links.GEMINI_API_KEY_URL, substring = true)

        compose.onNodeWithTag("vnmt.cloudGuideType.${CloudProviderType.CUSTOM.defaultProviderId}")
            .performScrollTo()
            .performClick()
        compose.onNodeWithTag("vnmt.cloudGuideOpenConsole").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.cloudGuideClose").performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.cloudApiKeyGuideSheet").assertDoesNotExist()
    }

    @Test
    fun dialogGetOneKeepsDraftFieldsSanitizesPasteAndOffersClearClipboardAfterSave() {
        val secretStore = FakeSecretKeyStore()
        val controller = emptyController(secretStore)
        compose.setContent {
            VoxTheme(dark = false) {
                CloudSettingsScreen(
                    controller = controller,
                    onBack = {},
                    loadUsageSection = false,
                )
            }
        }

        compose.onNodeWithTag("vnmt.cloudSetupProvider").performClick()
        compose.onNodeWithTag("vnmt.cloudDialogType.${CloudProviderType.OPENAI.defaultProviderId}").performClick()
        compose.onNodeWithTag("vnmt.cloudModelInput").performTextReplacement("gpt-4o-mini")

        compose.onNodeWithTag("vnmt.cloudDialogGetApiKey").performScrollTo().performClick()
        compose.onNodeWithTag("vnmt.cloudApiKeyGuideSheet").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.cloudGuideHost").assertTextContains(Links.OPENAI_API_KEY)
        compose.onNodeWithTag("vnmt.cloudGuideClose").performScrollTo().performClick()

        compose.onNodeWithTag("vnmt.cloudEditDialog").assertIsDisplayed()
        compose.onNodeWithTag("vnmt.cloudModelInput").assertTextContains("gpt-4o-mini")

        compose.onNodeWithTag("vnmt.cloudApiKeyInput").performTextInput("Bearer \"sk-proj-1234567890\"")
        compose.onNodeWithTag("vnmt.cloudSaveSettings").performClick()
        compose.waitForIdle()

        val savedProfileId = controller.activeCardState()!!.profile.id
        assertEquals("sk-proj-1234567890", String(secretStore.readForExecution(savedProfileId)!!))
        compose.onNodeWithTag("vnmt.cloudApiKeyStatus").assertTextContains("API Key saved (\u2022\u2022\u2022\u20227890)")
        compose.onNodeWithTag("vnmt.cloudClearClipboard").assertIsDisplayed().performClick()
        compose.onNodeWithTag("vnmt.cloudClearClipboard").assertDoesNotExist()
        compose.onNodeWithTag("vnmt.cloudConnectionStatus").assertTextContains("Clipboard cleared.")
    }
}
