package ai.voxnexus.mt.demo.cloud

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import java.util.Base64
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.concurrent.withLock

/**
 * WP-02 credential storage: single active Cloud profile (W2-A), API key
 * encrypted with an Android Keystore-backed AES-GCM key (D-12), stored
 * separately from the non-secret Cloud config. No display hint (W2-C),
 * key not user-authentication-bound (W2-D), alias deleted on credential
 * deletion (W2-E). Unwired: no UI, network, or dispatch in WP-02.
 *
 * Deletion is alias-first (Scope Freeze 4.4.1): delete and verify the
 * Keystore alias first, then one final commit removes ciphertext+IV,
 * sets ABSENT, and increments the credential version marker exactly
 * once. Permanently unusable credentials are cleaned up automatically
 * the same way (W2-H Option A, 4.4.2). All operations run under one
 * in-process operation gate (single-process guarantee; see Scope
 * Freeze). Plaintext already retrieved cannot be recalled.
 */

enum class CredentialState { ABSENT, ACTIVE }

enum class CredentialOperationResult {
    SUCCESS,
    NO_CREDENTIAL,
    RECOVERY_REQUIRED,
    INCOMPLETE,
    INVALID_INPUT,
    UNAVAILABLE,
}

/** Non-secret status surface. Contains no key material or hint. */
data class CredentialStatus(
    val state: CredentialState,
    val marker: Long,
    val recoveryRequired: Boolean,
)

sealed interface CredentialRetrieval {
    /** Designated retrieval operation result for the future adapter. */
    class Available(val secret: CharArray) : CredentialRetrieval
    data object NoCredential : CredentialRetrieval
    data object Unavailable : CredentialRetrieval
}

internal data class PersistedCredential(
    val schema: Int,
    val state: String?,
    val ciphertext: String?,
    val iv: String?,
    val marker: Long,
)

internal interface CredentialPersistence {
    fun read(): PersistedCredential
    /** Returns the commit() result; false means outcome uncertain. */
    fun commit(next: PersistedCredential): Boolean
}

internal class EncryptedCredential(val ciphertext: ByteArray, val iv: ByteArray)

/** Classification failure from the cipher seam; sanitized, no input echo. */
internal class CredentialCipherException(val permanent: Boolean) :
    Exception("Credential cipher operation failed.")

internal interface CredentialCipher {
    fun aliasExists(): Boolean
    /** Deletes the alias and verifies absence. */
    fun deleteAlias(): Boolean
    fun encrypt(plaintext: ByteArray): EncryptedCredential
    fun decrypt(ciphertext: ByteArray, iv: ByteArray): ByteArray
}

class CredentialStore internal constructor(
    private val persistence: CredentialPersistence,
    private val cipher: CredentialCipher,
) {
    constructor(context: Context) : this(
        SharedPreferencesCredentialPersistence(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
        AndroidKeystoreCredentialCipher(),
    )

    private val gate = ReentrantLock()

    // Operational classifications for this process only; never persisted.
    private var recoveryRequired = false
    private var unavailableNotProvenPermanent = false

    fun status(): CredentialStatus = gate.withLock {
        val persisted = persistence.read()
        CredentialStatus(
            state = if (persisted.state == STATE_ACTIVE) {
                CredentialState.ACTIVE
            } else {
                CredentialState.ABSENT
            },
            marker = persisted.marker,
            recoveryRequired = recoveryRequired || unavailableNotProvenPermanent,
        )
    }

    /** Non-secret credential version marker for consent binding (P-09). */
    fun marker(): Long = gate.withLock { persistence.read().marker }

    /**
     * Creates (ABSENT -> ACTIVE) or replaces the credential. Marker
     * increments exactly once, atomically with the new state commit.
     * Blocked while recovery/unresolved cleanup is outstanding.
     */
    fun store(secret: CharArray): CredentialOperationResult = gate.withLock {
        if (secret.isEmpty() || secret.all { it.isWhitespace() }) {
            return CredentialOperationResult.INVALID_INPUT
        }
        if (recoveryRequired || unavailableNotProvenPermanent) {
            return CredentialOperationResult.RECOVERY_REQUIRED
        }
        val classified = classifyLocked()
        if (classified != null) return classified
        val current = persistence.read()
        val plaintext = String(secret).toByteArray(Charsets.UTF_8)
        try {
            val encrypted = try {
                cipher.encrypt(plaintext)
            } catch (e: CredentialCipherException) {
                return if (e.permanent && current.state == STATE_ACTIVE) {
                    cleanupPermanentlyUnusableLocked(current)
                    CredentialOperationResult.UNAVAILABLE
                } else {
                    unavailableNotProvenPermanent = true
                    CredentialOperationResult.UNAVAILABLE
                }
            }
            val next = PersistedCredential(
                schema = SCHEMA_VERSION,
                state = STATE_ACTIVE,
                ciphertext = Base64.getEncoder().encodeToString(encrypted.ciphertext),
                iv = Base64.getEncoder().encodeToString(encrypted.iv),
                marker = current.marker + 1,
            )
            if (!persistence.commit(next)) {
                // Uncertain outcome: same-process reads are not durable
                // verification; block until a fresh process classifies.
                recoveryRequired = true
                return CredentialOperationResult.INCOMPLETE
            }
            CredentialOperationResult.SUCCESS
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Designated retrieval operation. Permanent unusability triggers
     * W2-H automatic cleanup; not-proven-permanent failure stays
     * fail-closed with no destruction and no retry loop.
     */
    fun retrieve(): CredentialRetrieval = gate.withLock {
        if (recoveryRequired || unavailableNotProvenPermanent) {
            return CredentialRetrieval.Unavailable
        }
        val classified = classifyLocked()
        if (classified != null) return CredentialRetrieval.Unavailable
        val current = persistence.read()
        if (current.state != STATE_ACTIVE) return CredentialRetrieval.NoCredential
        val ciphertext = decodeOrNull(current.ciphertext)
        val iv = decodeOrNull(current.iv)
        if (ciphertext == null || iv == null || iv.size != GCM_IV_BYTES) {
            cleanupPermanentlyUnusableLocked(current)
            return CredentialRetrieval.Unavailable
        }
        val plaintext = try {
            cipher.decrypt(ciphertext, iv)
        } catch (e: CredentialCipherException) {
            if (e.permanent) {
                cleanupPermanentlyUnusableLocked(current)
            } else {
                unavailableNotProvenPermanent = true
            }
            return CredentialRetrieval.Unavailable
        }
        try {
            CredentialRetrieval.Available(String(plaintext, Charsets.UTF_8).toCharArray())
        } finally {
            plaintext.fill(0)
        }
    }

    /**
     * Alias-first deletion: alias delete+verify, then the single final
     * ABSENT commit with marker +1 exactly once. Success is reported
     * only after that commit; uncertain commit is RECOVERY_REQUIRED.
     */
    fun delete(): CredentialOperationResult = gate.withLock {
        if (recoveryRequired) return CredentialOperationResult.RECOVERY_REQUIRED
        val current = persistence.read()
        if (current.state != STATE_ACTIVE) {
            // Already ABSENT: clean any orphaned alias, no marker change.
            if (cipher.aliasExists() && !cipher.deleteAlias()) {
                return CredentialOperationResult.INCOMPLETE
            }
            unavailableNotProvenPermanent = false
            return CredentialOperationResult.NO_CREDENTIAL
        }
        if (cipher.aliasExists() && !cipher.deleteAlias()) {
            return CredentialOperationResult.INCOMPLETE
        }
        if (cipher.aliasExists()) return CredentialOperationResult.INCOMPLETE
        finishAbsentCommitLocked(current)
    }

    /**
     * Explicit recovery/reclassification path: completes alias-absent
     * cleanup, or re-attempts classification after a not-proven-
     * permanent failure. Never retries decryption in a loop.
     */
    fun recover(): CredentialOperationResult = gate.withLock {
        if (recoveryRequired) return CredentialOperationResult.RECOVERY_REQUIRED
        unavailableNotProvenPermanent = false
        classifyLocked() ?: CredentialOperationResult.SUCCESS
    }

    /**
     * Classifies persisted state. Returns a blocking result when the
     * credential cannot proceed, or null when state is consistent
     * (ABSENT clean, or ACTIVE with alias present).
     */
    private fun classifyLocked(): CredentialOperationResult? {
        val current = persistence.read()
        if (current.schema != SCHEMA_VERSION && current.state != null) {
            recoveryRequired = true
            return CredentialOperationResult.RECOVERY_REQUIRED
        }
        return when (current.state) {
            null, STATE_ABSENT -> {
                if (current.ciphertext != null || current.iv != null) {
                    // Orphaned ciphertext under ABSENT: alias-first cleanup.
                    if (cipher.aliasExists() && !cipher.deleteAlias()) {
                        CredentialOperationResult.INCOMPLETE
                    } else {
                        finishAbsentCommitLocked(current)
                    }
                } else {
                    if (cipher.aliasExists()) cipher.deleteAlias()
                    null
                }
            }
            STATE_ACTIVE -> {
                if (current.ciphertext == null || current.iv == null) {
                    // Malformed stored pair: permanent (4.4.2).
                    cleanupPermanentlyUnusableLocked(current)
                } else if (!cipher.aliasExists()) {
                    // Alias-absent recovery (4.4.1), cause-neutral.
                    finishAbsentCommitLocked(current)
                } else {
                    null
                }
            }
            else -> {
                recoveryRequired = true
                CredentialOperationResult.RECOVERY_REQUIRED
            }
        }
    }

    /** W2-H cleanup: alias first, then final ABSENT commit, marker +1. */
    private fun cleanupPermanentlyUnusableLocked(
        current: PersistedCredential,
    ): CredentialOperationResult {
        if (cipher.aliasExists() && !cipher.deleteAlias()) {
            recoveryRequired = true
            return CredentialOperationResult.INCOMPLETE
        }
        if (cipher.aliasExists()) {
            recoveryRequired = true
            return CredentialOperationResult.INCOMPLETE
        }
        return finishAbsentCommitLocked(current)
    }

    private fun finishAbsentCommitLocked(
        current: PersistedCredential,
    ): CredentialOperationResult {
        val next = PersistedCredential(
            schema = SCHEMA_VERSION,
            state = STATE_ABSENT,
            ciphertext = null,
            iv = null,
            marker = current.marker + 1,
        )
        if (!persistence.commit(next)) {
            recoveryRequired = true
            return CredentialOperationResult.INCOMPLETE
        }
        unavailableNotProvenPermanent = false
        return CredentialOperationResult.SUCCESS
    }

    private fun decodeOrNull(value: String?): ByteArray? = try {
        value?.let { Base64.getDecoder().decode(it) }
    } catch (e: IllegalArgumentException) {
        null
    }

    companion object {
        internal const val PREFS_NAME = "skimlingo_cloud_credential"
        internal const val SCHEMA_VERSION = 1
        internal const val STATE_ACTIVE = "ACTIVE"
        internal const val STATE_ABSENT = "ABSENT"
        internal const val GCM_IV_BYTES = 12
    }
}

internal class SharedPreferencesCredentialPersistence(
    private val prefs: SharedPreferences,
) : CredentialPersistence {
    override fun read(): PersistedCredential = PersistedCredential(
        schema = prefs.getInt(KEY_SCHEMA, CredentialStore.SCHEMA_VERSION),
        state = prefs.getString(KEY_STATE, null),
        ciphertext = prefs.getString(KEY_CIPHERTEXT, null),
        iv = prefs.getString(KEY_IV, null),
        marker = prefs.getLong(KEY_MARKER, 0L),
    )

    override fun commit(next: PersistedCredential): Boolean {
        val editor = prefs.edit()
            .putInt(KEY_SCHEMA, next.schema)
            .putString(KEY_STATE, next.state)
            .putLong(KEY_MARKER, next.marker)
        if (next.ciphertext == null) {
            editor.remove(KEY_CIPHERTEXT)
        } else {
            editor.putString(KEY_CIPHERTEXT, next.ciphertext)
        }
        if (next.iv == null) {
            editor.remove(KEY_IV)
        } else {
            editor.putString(KEY_IV, next.iv)
        }
        return editor.commit()
    }

    private companion object {
        const val KEY_SCHEMA = "schema"
        const val KEY_STATE = "state"
        const val KEY_CIPHERTEXT = "ciphertext"
        const val KEY_IV = "iv"
        const val KEY_MARKER = "marker"
    }
}

internal class AndroidKeystoreCredentialCipher : CredentialCipher {
    override fun aliasExists(): Boolean = keyStore().containsAlias(ALIAS)

    override fun deleteAlias(): Boolean {
        val store = keyStore()
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS)
        return !store.containsAlias(ALIAS)
    }

    override fun encrypt(plaintext: ByteArray): EncryptedCredential {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val ciphertext = cipher.doFinal(plaintext)
            return EncryptedCredential(ciphertext, cipher.iv)
        } catch (e: Exception) {
            throw CredentialCipherException(permanent = isPermanent(e))
        }
    }

    override fun decrypt(ciphertext: ByteArray, iv: ByteArray): ByteArray {
        try {
            val key = keyStore().getKey(ALIAS, null) as? SecretKey
                ?: throw CredentialCipherException(permanent = true)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return cipher.doFinal(ciphertext)
        } catch (e: CredentialCipherException) {
            throw e
        } catch (e: Exception) {
            throw CredentialCipherException(permanent = isPermanent(e))
        }
    }

    private fun getOrCreateKey(): SecretKey {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                // W2-D: not user-authentication-bound in v1.
                .build(),
        )
        return generator.generateKey()
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /**
     * Positive evidence of permanent unusability only (4.4.2). A generic
     * InvalidKeyException is NOT permanent evidence.
     */
    private fun isPermanent(e: Exception): Boolean = when (e) {
        is KeyPermanentlyInvalidatedException -> true
        is UnrecoverableKeyException -> true
        is AEADBadTagException -> true
        else -> e.cause?.let { cause ->
            cause is KeyPermanentlyInvalidatedException ||
                cause is UnrecoverableKeyException ||
                cause is AEADBadTagException
        } ?: false
    }

    private companion object {
        const val ALIAS = "skimlingo.cloud.credential.v1"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
