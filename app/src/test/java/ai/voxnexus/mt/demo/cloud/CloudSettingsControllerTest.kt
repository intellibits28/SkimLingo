package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSettingsControllerTest {

    private var savedConfig: CloudConfig? = null
    private var keyState = CredentialState.ABSENT
    private var storedSecret: String? = null

    private fun controller() = CloudSettingsController(
        loadConfig = {
            savedConfig?.let { CloudConfigLoad.Loaded(it) }
                ?: CloudConfigLoad.NotConfigured
        },
        saveConfig = { savedConfig = it; true },
        credentialStatus = {
            CredentialStatus(keyState, marker = 1L, recoveryRequired = false)
        },
        storeCredential = { secret ->
            storedSecret = String(secret)
            keyState = CredentialState.ACTIVE
            CredentialOperationResult.SUCCESS
        },
        deleteCredential = {
            storedSecret = null
            keyState = CredentialState.ABSENT
            CredentialOperationResult.SUCCESS
        },
    )

    @Test
    fun validSettingsSaveInvalidRejected() {
        val controller = controller()
        assertTrue(
            controller.saveSettings(
                "example-provider",
                "example-model",
                "https://api.example.com/v1",
            ).isSuccess,
        )
        assertEquals(
            CloudSetupState.MISSING_KEY,
            controller.setupState(),
        )
        assertTrue(
            controller.saveSettings(
                "example-provider",
                "example-model",
                "http://api.example.com/v1",
            ).isFailure,
        )
        assertTrue(
            controller.saveSettings("", "m", "https://x.example")
                .isFailure,
        )
    }

    @Test
    fun keyReplaceDeleteNoDisplayBack() {
        val controller = controller()
        assertFalse(controller.hasKey())
        val secret = "test-key".toCharArray()
        assertEquals(
            CredentialOperationResult.SUCCESS,
            controller.replaceKey(secret),
        )
        // Caller array wiped; controller exposes no key getter.
        assertTrue(secret.all { it == '\u0000' })
        assertTrue(controller.hasKey())
        assertEquals(
            CredentialOperationResult.SUCCESS,
            controller.deleteKey(),
        )
        assertFalse(controller.hasKey())
    }
}
