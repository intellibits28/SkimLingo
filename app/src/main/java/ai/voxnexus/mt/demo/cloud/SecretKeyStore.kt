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
 * Provider-namespaced API key store backed by Android Keystore AES-GCM
 * and private SharedPreferences (with `android:allowBackup="false"`).
 *
 * UI and ViewModels may only read non-secret [StoredSecretMeta] via
 * [getMeta]. [readForExecution] is restricted to the runtime/network
 * execution layer.
 */
interface SecretKeyStore {
    fun put(providerId: String, rawKey: String): StoredSecretMeta
    fun delete(providerId: String)
    fun getMeta(providerId: String): StoredSecretMeta
    fun readForExecution(providerId: String): CharArray?
    fun marker(providerId: String): Long

    companion object {
        const val KEY_PREFIX = "provider_api_key::"
        const val META_PREFIX = "provider_api_key_meta::"
        const val MARKER_PREFIX = "provider_api_key_marker::"
        const val MIGRATED_PREFIX = "provider_api_key_migrated::"

        fun secretStorageKey(providerId: String): String = "$KEY_PREFIX$providerId"
        fun metaStorageKey(providerId: String): String = "$META_PREFIX$providerId"
        fun markerStorageKey(providerId: String): String = "$MARKER_PREFIX$providerId"
        fun migratedStorageKey(providerId: String): String = "$MIGRATED_PREFIX$providerId"
    }
}

internal interface SecretStorageBackend {
    fun getString(key: String): String?
    fun getLong(key: String, defaultValue: Long): Long
    fun editCommit(
        puts: Map<String, String> = emptyMap(),
        longPuts: Map<String, Long> = emptyMap(),
        removes: Set<String> = emptySet(),
    ): Boolean
}

internal interface SecretKeystoreCipher {
    fun encrypt(alias: String, aad: ByteArray, plaintext: ByteArray): EncryptedCredential
    fun decrypt(alias: String, aad: ByteArray, ciphertext: ByteArray, iv: ByteArray): ByteArray
    fun deleteAlias(alias: String): Boolean
}

class AndroidSecretKeyStore internal constructor(
    private val backend: SecretStorageBackend,
    private val cipher: SecretKeystoreCipher,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : SecretKeyStore {

    constructor(context: Context) : this(
        backend = SharedPreferencesSecretStorageBackend(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ),
        cipher = AndroidKeystoreSecretCipher(),
    )

    private val gate = ReentrantLock()

    override fun put(providerId: String, rawKey: String): StoredSecretMeta =
        writeSecretLockedEntry(providerId, rawKey, exactMarker = null)

    internal fun putMigrated(
        providerId: String,
        rawKey: String,
        exactMarker: Long,
    ): StoredSecretMeta =
        writeSecretLockedEntry(providerId, rawKey, exactMarker = exactMarker)

    private fun writeSecretLockedEntry(
        providerId: String,
        rawKey: String,
        exactMarker: Long?,
    ): StoredSecretMeta = gate.withLock {
        val cleanId = providerId.trim()
        require(cleanId.isNotEmpty()) { "providerId must not be blank" }
        val trimmed = rawKey.trim()
        require(trimmed.isNotEmpty()) { "API key must not be blank" }
        val storageKey = SecretKeyStore.secretStorageKey(cleanId)
        val metaKey = SecretKeyStore.metaStorageKey(cleanId)
        val markerKey = SecretKeyStore.markerStorageKey(cleanId)
        val migratedKey = SecretKeyStore.migratedStorageKey(cleanId)
        val plaintext = trimmed.toByteArray(Charsets.UTF_8)
        try {
            val encrypted = cipher.encrypt(
                alias = aliasFor(cleanId),
                aad = storageKey.toByteArray(Charsets.UTF_8),
                plaintext = plaintext,
            )
            val ivB64 = Base64.getEncoder().encodeToString(encrypted.iv)
            val ctB64 = Base64.getEncoder().encodeToString(encrypted.ciphertext)
            val encodedSecret = "$ivB64:$ctB64"
            val meta = StoredSecretMeta(
                isConfigured = true,
                maskedPreview = maskApiKey(trimmed),
                updatedAtEpochMs = clockMs(),
            )
            val nextMarker = exactMarker ?: (backend.getLong(markerKey, 0L) + 1L)
            val committed = backend.editCommit(
                puts = mapOf(
                    storageKey to encodedSecret,
                    metaKey to encodeMeta(meta),
                    migratedKey to "1",
                ),
                longPuts = mapOf(markerKey to nextMarker),
            )
            if (!committed) {
                throw IllegalStateException("Failed to persist API key.")
            }
            meta
        } finally {
            plaintext.fill(0)
        }
    }

    override fun delete(providerId: String): Unit = gate.withLock {
        val cleanId = providerId.trim()
        if (cleanId.isEmpty()) return
        val storageKey = SecretKeyStore.secretStorageKey(cleanId)
        val metaKey = SecretKeyStore.metaStorageKey(cleanId)
        val markerKey = SecretKeyStore.markerStorageKey(cleanId)
        val migratedKey = SecretKeyStore.migratedStorageKey(cleanId)
        val hadData = backend.getString(storageKey) != null ||
            backend.getString(metaKey) != null
        cipher.deleteAlias(aliasFor(cleanId))
        val longPuts = if (hadData) {
            mapOf(markerKey to (backend.getLong(markerKey, 0L) + 1L))
        } else {
            emptyMap()
        }
        backend.editCommit(
            puts = mapOf(migratedKey to "1"),
            longPuts = longPuts,
            removes = setOf(storageKey, metaKey),
        )
    }

    override fun getMeta(providerId: String): StoredSecretMeta = gate.withLock {
        val cleanId = providerId.trim()
        if (cleanId.isEmpty()) return StoredSecretMeta.unconfigured()
        val hasCiphertext = backend.getString(SecretKeyStore.secretStorageKey(cleanId)) != null
        if (!hasCiphertext) return StoredSecretMeta.unconfigured()
        val encodedMeta = backend.getString(SecretKeyStore.metaStorageKey(cleanId))
            ?: return StoredSecretMeta.unconfigured()
        decodeMeta(encodedMeta) ?: StoredSecretMeta.unconfigured()
    }

    override fun readForExecution(providerId: String): CharArray? = gate.withLock {
        val cleanId = providerId.trim()
        if (cleanId.isEmpty()) return null
        val storageKey = SecretKeyStore.secretStorageKey(cleanId)
        val metaKey = SecretKeyStore.metaStorageKey(cleanId)
        val markerKey = SecretKeyStore.markerStorageKey(cleanId)
        val encoded = backend.getString(storageKey) ?: return null
        val parts = encoded.split(':', limit = 2)
        if (parts.size != 2) {
            cleanupCorruptLocked(cleanId, storageKey, metaKey, markerKey)
            return null
        }
        val iv = decodeBase64(parts[0])
        val ct = decodeBase64(parts[1])
        if (iv == null || ct == null || iv.size != GCM_IV_BYTES) {
            cleanupCorruptLocked(cleanId, storageKey, metaKey, markerKey)
            return null
        }
        val plaintext = try {
            cipher.decrypt(
                alias = aliasFor(cleanId),
                aad = storageKey.toByteArray(Charsets.UTF_8),
                ciphertext = ct,
                iv = iv,
            )
        } catch (e: CredentialCipherException) {
            if (e.permanent) {
                cleanupCorruptLocked(cleanId, storageKey, metaKey, markerKey)
            }
            return null
        } catch (e: Exception) {
            return null
        }
        try {
            val chars = String(plaintext, Charsets.UTF_8).toCharArray()
            if (chars.isEmpty() || chars.all { it.isWhitespace() }) {
                chars.fill('\u0000')
                cleanupCorruptLocked(cleanId, storageKey, metaKey, markerKey)
                return null
            }
            return chars
        } finally {
            plaintext.fill(0)
        }
    }

    override fun marker(providerId: String): Long = gate.withLock {
        val cleanId = providerId.trim()
        if (cleanId.isEmpty()) return 0L
        backend.getLong(SecretKeyStore.markerStorageKey(cleanId), 0L)
    }

    /**
     * Non-destructive, exception-safe one-time migration from WP-02 single-slot
     * [CredentialStore] into provider-namespaced storage, preserving the exact
     * legacy consent marker (no +1 drift) and leaving [legacyStore] intact so
     * rollbacks never lose credentials.
     */
    internal fun migrateLegacyIfNeeded(
        providerId: String,
        legacyStore: CredentialStore,
    ): Boolean = runCatching {
        val cleanId = providerId.trim()
        if (cleanId.isEmpty()) return@runCatching false
        if (backend.getString(SecretKeyStore.migratedStorageKey(cleanId)) != null) {
            return@runCatching false
        }
        if (getMeta(cleanId).isConfigured) return@runCatching false
        if (legacyStore.status().state != CredentialState.ACTIVE) return@runCatching false
        val legacyMarker = legacyStore.marker()
        val retrieved = legacyStore.retrieve() as? CredentialRetrieval.Available
            ?: return@runCatching false
        try {
            val raw = String(retrieved.secret)
            if (raw.isBlank()) return@runCatching false
            putMigrated(cleanId, raw, exactMarker = legacyMarker)
            true
        } finally {
            retrieved.secret.fill('\u0000')
        }
    }.getOrDefault(false)

    private fun cleanupCorruptLocked(
        providerId: String,
        storageKey: String,
        metaKey: String,
        markerKey: String,
    ) {
        cipher.deleteAlias(aliasFor(providerId))
        backend.editCommit(
            longPuts = mapOf(markerKey to (backend.getLong(markerKey, 0L) + 1L)),
            removes = setOf(storageKey, metaKey),
        )
    }

    private fun aliasFor(providerId: String): String = "$ALIAS_PREFIX$providerId"

    private fun encodeMeta(meta: StoredSecretMeta): String {
        val ts = meta.updatedAtEpochMs ?: 0L
        val previewB64 = Base64.getEncoder().encodeToString(
            (meta.maskedPreview ?: "").toByteArray(Charsets.UTF_8),
        )
        return "v1:$ts:$previewB64"
    }

    private fun decodeMeta(encoded: String): StoredSecretMeta? {
        val parts = encoded.split(':', limit = 3)
        if (parts.size != 3 || parts[0] != "v1") return null
        val ts = parts[1].toLongOrNull() ?: return null
        val previewBytes = decodeBase64(parts[2]) ?: return null
        val preview = String(previewBytes, Charsets.UTF_8).takeIf { it.isNotBlank() } ?: return null
        return StoredSecretMeta(
            isConfigured = true,
            maskedPreview = preview,
            updatedAtEpochMs = ts,
        )
    }

    private fun decodeBase64(value: String): ByteArray? = runCatching {
        Base64.getDecoder().decode(value)
    }.getOrNull()

    companion object {
        internal const val PREFS_NAME = "skimlingo_secret_keystore"
        private const val ALIAS_PREFIX = "skimlingo.secret.v1."
        private const val GCM_IV_BYTES = 12
    }
}

internal class SharedPreferencesSecretStorageBackend(
    private val prefs: SharedPreferences,
) : SecretStorageBackend {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun getLong(key: String, defaultValue: Long): Long =
        prefs.getLong(key, defaultValue)

    override fun editCommit(
        puts: Map<String, String>,
        longPuts: Map<String, Long>,
        removes: Set<String>,
    ): Boolean {
        val editor = prefs.edit()
        removes.forEach { editor.remove(it) }
        puts.forEach { (k, v) -> editor.putString(k, v) }
        longPuts.forEach { (k, v) -> editor.putLong(k, v) }
        return editor.commit()
    }
}

internal class AndroidKeystoreSecretCipher : SecretKeystoreCipher {
    override fun encrypt(
        alias: String,
        aad: ByteArray,
        plaintext: ByteArray,
    ): EncryptedCredential {
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))
            cipher.updateAAD(aad)
            val ciphertext = cipher.doFinal(plaintext)
            return EncryptedCredential(ciphertext, cipher.iv)
        } catch (e: Exception) {
            throw CredentialCipherException(permanent = isPermanent(e))
        }
    }

    override fun decrypt(
        alias: String,
        aad: ByteArray,
        ciphertext: ByteArray,
        iv: ByteArray,
    ): ByteArray {
        try {
            val key = keyStore().getKey(alias, null) as? SecretKey
                ?: throw CredentialCipherException(permanent = true)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(aad)
            return cipher.doFinal(ciphertext)
        } catch (e: CredentialCipherException) {
            throw e
        } catch (e: Exception) {
            throw CredentialCipherException(permanent = isPermanent(e))
        }
    }

    override fun deleteAlias(alias: String): Boolean {
        val ks = keyStore()
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        return !ks.containsAlias(alias)
    }

    private fun getOrCreateKey(alias: String): SecretKey {
        (keyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    private fun keyStore(): KeyStore =
        KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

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
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
    }
}
