package ai.voxnexus.mt.demo.cloud

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.security.KeyStore
import org.junit.Test
import org.junit.runner.RunWith

/**
 * WP-02 gate G-06 real-device verification (Owner device: Xiaomi Mi 11
 * Lite 5G NE, Android 14). Exercises the real Android Keystore:
 * create -> store -> retrieve -> replace -> alias-first delete, plus
 * alias-removal invalidation recovery. CI does not run this; device
 * evidence is recorded in the WP-02 closure report and CI success
 * cannot substitute for it.
 *
 * Runs under AndroidJUnitRunner as an instrumented test (Owner-
 * approved Option A scope expansion). Every check throws on
 * failure; no secret is logged.
 */
@RunWith(AndroidJUnit4::class)
class CredentialStoreDeviceTest {

    @Test
    fun g06RealDeviceVerification() {
        runAll(ApplicationProvider.getApplicationContext())
    }

    fun runAll(context: Context) {
        val store = CredentialStore(context)
        val configStore = CloudConfigStore(context)
        // Start from a clean slate.
        store.delete()
        configStore.clear()

        check(store.retrieve() is CredentialRetrieval.NoCredential) {
            "expected no credential at start"
        }
        val markerAtStart = store.marker()

        // Create + retrieve through the real Keystore.
        check(
            store.store("g06-device-test-key".toCharArray()) ==
                CredentialOperationResult.SUCCESS,
        ) { "store failed" }
        check(store.marker() == markerAtStart + 1) { "creation marker" }
        val retrieved = store.retrieve() as? CredentialRetrieval.Available
        check(retrieved != null && String(retrieved.secret) == "g06-device-test-key") {
            "retrieve mismatch"
        }
        check(keyStore().containsAlias(ALIAS)) { "alias missing after store" }

        // Replace: marker +1 exactly once.
        check(
            store.store("g06-device-test-key-2".toCharArray()) ==
                CredentialOperationResult.SUCCESS,
        ) { "replace failed" }
        check(store.marker() == markerAtStart + 2) { "replace marker" }

        // Alias-first delete: alias gone, ABSENT, marker +1 once.
        check(store.delete() == CredentialOperationResult.SUCCESS) { "delete failed" }
        check(!keyStore().containsAlias(ALIAS)) { "alias remains after delete" }
        check(store.status().state == CredentialState.ABSENT) { "state not ABSENT" }
        check(store.marker() == markerAtStart + 3) { "delete marker" }
        check(store.retrieve() is CredentialRetrieval.NoCredential) {
            "credential retrievable after delete"
        }

        // Invalidation path: remove alias externally, recovery cleans up
        // cause-neutrally, config preserved, re-enter allowed after.
        val config = CloudConfig(
            ProviderId("g06-provider"),
            ModelId("g06-model"),
            NormalizedEndpoint.normalize("https://api.example.com/v1").getOrThrow(),
        )
        check(configStore.save(config)) { "config save failed" }
        check(
            store.store("g06-device-test-key-3".toCharArray()) ==
                CredentialOperationResult.SUCCESS,
        ) { "re-store failed" }
        keyStore().deleteEntry(ALIAS)
        check(store.retrieve() is CredentialRetrieval.Unavailable) {
            "invalidated credential must be unavailable"
        }
        check(store.status().state == CredentialState.ABSENT) {
            "invalidation cleanup did not reach ABSENT"
        }
        val loaded = configStore.load() as? CloudConfigLoad.Loaded
        check(loaded?.config == config) { "config not preserved" }

        // Leave the device clean.
        store.delete()
        configStore.clear()
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private companion object {
        const val ALIAS = "skimlingo.cloud.credential.v1"
    }
}
