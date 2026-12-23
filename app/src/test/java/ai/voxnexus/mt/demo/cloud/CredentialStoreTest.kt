package ai.voxnexus.mt.demo.cloud

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CredentialStoreTest {

    private enum class CommitMode { SUCCESS, FAIL_NOT_PERSISTED, FAIL_PERSISTED }

    private class FakePersistence : CredentialPersistence {
        var durable = PersistedCredential(1, null, null, null, 0L)
        var mode = CommitMode.SUCCESS
        override fun read(): PersistedCredential = durable
        override fun commit(next: PersistedCredential): Boolean = when (mode) {
            CommitMode.SUCCESS -> { durable = next; true }
            CommitMode.FAIL_NOT_PERSISTED -> false
            CommitMode.FAIL_PERSISTED -> { durable = next; false }
        }
    }

    private class FakeCipher : CredentialCipher {
        var aliasPresent = false
        var deleteSucceeds = true
        var decryptFailure: CredentialCipherException? = null
        var decryptAttempts = 0
        private val key = SecretKeySpec(ByteArray(32) { (it + 1).toByte() }, "AES")

        override fun aliasExists(): Boolean = aliasPresent
        override fun deleteAlias(): Boolean {
            if (!deleteSucceeds) return false
            aliasPresent = false
            return true
        }
        override fun encrypt(plaintext: ByteArray): EncryptedCredential {
            aliasPresent = true
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            return EncryptedCredential(cipher.doFinal(plaintext), iv)
        }
        override fun decrypt(ciphertext: ByteArray, iv: ByteArray): ByteArray {
            decryptAttempts++
            decryptFailure?.let { throw it }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(ciphertext)
        }
    }

    private fun newStore(
        persistence: FakePersistence = FakePersistence(),
        cipher: FakeCipher = FakeCipher(),
    ) = CredentialStore(persistence, cipher)

    @Test
    fun createRetrieveRoundTripMarkerPlusOne() {
        val store = newStore()
        assertEquals(CredentialRetrieval.NoCredential, store.retrieve())
        assertEquals(
            CredentialOperationResult.SUCCESS,
            store.store("sk-test-key".toCharArray()),
        )
        assertEquals(1L, store.marker())
        val retrieved = store.retrieve() as CredentialRetrieval.Available
        assertEquals("sk-test-key", String(retrieved.secret))
        assertEquals(CredentialState.ACTIVE, store.status().state)
    }

    @Test
    fun replaceIncrementsMarkerExactlyOnce() {
        val store = newStore()
        store.store("key-one".toCharArray())
        assertEquals(
            CredentialOperationResult.SUCCESS,
            store.store("key-two".toCharArray()),
        )
        assertEquals(2L, store.marker())
        val retrieved = store.retrieve() as CredentialRetrieval.Available
        assertEquals("key-two", String(retrieved.secret))
    }

    @Test
    fun blankSecretRejectedWithoutMarkerChange() {
        val store = newStore()
        assertEquals(
            CredentialOperationResult.INVALID_INPUT,
            store.store("   ".toCharArray()),
        )
        assertEquals(0L, store.marker())
    }

    @Test
    fun aliasFirstDeleteIncrementsOnceAndBlocksRetrieval() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        assertEquals(CredentialOperationResult.SUCCESS, store.delete())
        assertFalse(cipher.aliasPresent)
        assertEquals(2L, store.marker())
        assertEquals(CredentialRetrieval.NoCredential, store.retrieve())
        // Idempotent second delete: no duplicate increment.
        assertEquals(CredentialOperationResult.NO_CREDENTIAL, store.delete())
        assertEquals(2L, store.marker())
    }

    @Test
    fun aliasDeleteFailureReportsIncompleteAndRetrySucceeds() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        cipher.deleteSucceeds = false
        assertEquals(CredentialOperationResult.INCOMPLETE, store.delete())
        assertEquals(1L, store.marker())
        cipher.deleteSucceeds = true
        assertEquals(CredentialOperationResult.SUCCESS, store.delete())
        assertEquals(2L, store.marker())
    }

    @Test
    fun aliasAbsentActiveLaunchStateRecoversCauseNeutrally() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        cipher.aliasPresent = false // interrupted deletion or invalidation
        val fresh = newStore(persistence, cipher)
        assertEquals(CredentialRetrieval.Unavailable, fresh.retrieve())
        assertEquals(CredentialState.ABSENT, fresh.status().state)
        assertEquals(2L, fresh.marker())
        // Re-enter allowed after verified ABSENT, with its own increment.
        assertEquals(
            CredentialOperationResult.SUCCESS,
            fresh.store("new-key".toCharArray()),
        )
        assertEquals(3L, fresh.marker())
    }

    @Test
    fun uncertainFinalCommitBlocksUntilFreshProcessClassifies() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        persistence.mode = CommitMode.FAIL_NOT_PERSISTED
        assertEquals(CredentialOperationResult.INCOMPLETE, store.delete())
        assertEquals(CredentialRetrieval.Unavailable, store.retrieve())
        assertEquals(
            CredentialOperationResult.RECOVERY_REQUIRED,
            store.store("other".toCharArray()),
        )
        // Fresh process: ACTIVE + alias absent -> final commit, +1 once.
        persistence.mode = CommitMode.SUCCESS
        val fresh = newStore(persistence, cipher)
        assertEquals(CredentialOperationResult.SUCCESS, fresh.recover())
        assertEquals(2L, fresh.marker())
        assertEquals(CredentialState.ABSENT, fresh.status().state)
    }

    @Test
    fun uncertainCommitPersistedDespiteFalseIncrementsExactlyOnce() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        persistence.mode = CommitMode.FAIL_PERSISTED
        assertEquals(CredentialOperationResult.INCOMPLETE, store.delete())
        persistence.mode = CommitMode.SUCCESS
        val fresh = newStore(persistence, cipher)
        assertEquals(CredentialOperationResult.SUCCESS, fresh.recover())
        assertEquals(2L, fresh.marker())
        assertEquals(CredentialRetrieval.NoCredential, fresh.retrieve())
    }

    @Test
    fun permanentFailureAutoCleansUpW2H() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        cipher.decryptFailure = CredentialCipherException(permanent = true)
        assertEquals(CredentialRetrieval.Unavailable, store.retrieve())
        assertFalse(cipher.aliasPresent)
        assertEquals(CredentialState.ABSENT, store.status().state)
        assertEquals(2L, store.marker())
        cipher.decryptFailure = null
        assertEquals(
            CredentialOperationResult.SUCCESS,
            store.store("new-key".toCharArray()),
        )
        assertEquals(3L, store.marker())
    }

    @Test
    fun notProvenPermanentFailureDestroysNothingAndDoesNotLoop() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        cipher.decryptFailure = CredentialCipherException(permanent = false)
        assertEquals(CredentialRetrieval.Unavailable, store.retrieve())
        assertEquals(CredentialRetrieval.Unavailable, store.retrieve())
        assertEquals(1, cipher.decryptAttempts)
        assertTrue(cipher.aliasPresent)
        assertEquals(CredentialState.ACTIVE, store.status().state)
        assertEquals(1L, store.marker())
        assertEquals(
            CredentialOperationResult.RECOVERY_REQUIRED,
            store.store("other".toCharArray()),
        )
        // Explicit reclassification after the fault clears.
        cipher.decryptFailure = null
        assertEquals(CredentialOperationResult.SUCCESS, store.recover())
        val retrieved = store.retrieve() as CredentialRetrieval.Available
        assertEquals("key", String(retrieved.secret))
        assertEquals(1L, store.marker())
    }

    @Test
    fun malformedStoredPairIsPermanentCleanup() {
        val persistence = FakePersistence()
        val cipher = FakeCipher()
        val store = newStore(persistence, cipher)
        store.store("key".toCharArray())
        persistence.durable = persistence.durable.copy(ciphertext = "!!!not-base64!!!")
        assertEquals(CredentialRetrieval.Unavailable, store.retrieve())
        assertEquals(CredentialState.ABSENT, store.status().state)
        assertEquals(2L, store.marker())
    }

    @Test
    fun statusSurfaceContainsNoSecret() {
        val store = newStore()
        store.store("sk-secret-value".toCharArray())
        assertFalse(store.status().toString().contains("sk-secret-value"))
    }
}
