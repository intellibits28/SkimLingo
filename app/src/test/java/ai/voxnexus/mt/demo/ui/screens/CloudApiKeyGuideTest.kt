package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.cloud.CloudProviderType
import ai.voxnexus.mt.demo.ui.Links
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudApiKeyGuideTest {
    @Test
    fun sanitizerStripsWhitespaceQuotesLineBreaksAndBearerPrefix() {
        assertEquals("", CloudApiKeyInputSanitizer.sanitize("   \r\n\t  "))
        assertEquals(
            "sk-proj-1234567890",
            CloudApiKeyInputSanitizer.sanitize("  \"sk-proj-1234567890\"\n "),
        )
        assertEquals(
            "AIzaSyDummyKeyValue1234",
            CloudApiKeyInputSanitizer.sanitize("\n'AIzaSyDummyKeyValue1234'\r"),
        )
        assertEquals(
            "sk-or-v1-abc123",
            CloudApiKeyInputSanitizer.sanitize("bearer \"sk-or-v1-abc123\""),
        )
        assertEquals(
            "my-raw_key.with:chars/ok",
            CloudApiKeyInputSanitizer.sanitize("my-raw_key.with:chars/ok"),
        )
    }

    @Test
    fun guideSpecMapsProviderConsolesAndLeavesCustomHostUnset() {
        val gemini = cloudApiKeyGuideSpec(CloudProviderType.GEMINI)
        assertEquals(Links.GEMINI_API_KEY, gemini.consoleHost)
        assertEquals(Links.GEMINI_API_KEY_URL, gemini.consoleUrl)

        val openai = cloudApiKeyGuideSpec(CloudProviderType.OPENAI)
        assertEquals(Links.OPENAI_API_KEY, openai.consoleHost)
        assertEquals(Links.OPENAI_API_KEY_URL, openai.consoleUrl)

        val openrouter = cloudApiKeyGuideSpec(CloudProviderType.OPENROUTER)
        assertEquals(Links.OPENROUTER_API_KEY, openrouter.consoleHost)
        assertEquals(Links.OPENROUTER_API_KEY_URL, openrouter.consoleUrl)

        val custom = cloudApiKeyGuideSpec(CloudProviderType.CUSTOM)
        assertNull(custom.consoleHost)
        assertNull(custom.consoleUrl)
    }
}
