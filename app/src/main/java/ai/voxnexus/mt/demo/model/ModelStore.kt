package ai.voxnexus.mt.demo.model

import ai.voxnexus.mt.demo.BuildConfig
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** A model file ready to be loaded. */
data class PreparedModel(
    val file: File,
    val name: String,
    val sizeBytes: Long,
    val source: Source,
    /** Time spent copying the model into private storage, 0 when it was already in place. */
    val copyMs: Long,
    val sha256: String? = null,
) {
    enum class Source { IMPORTED, BUNDLED, PUSHED }
}

/** Why no model could be prepared; the UI maps [kind] to a message. */
class ModelException(val kind: Kind, val bytes: Long = 0, cause: Throwable? = null) :
    IOException("model: $kind ($bytes bytes)", cause) {
    enum class Kind { NO_MODEL, NOT_ENOUGH_SPACE, NOT_GGUF, DAMAGED, IO }
}

internal object ImportedModelFiles {
    const val IMPORTED = "imported.gguf"
    const val IMPORTED_INFO = "imported.json"
    const val IMPORTED_TMP = "$IMPORTED.tmp"
    const val IMPORTED_INFO_TMP = "$IMPORTED_INFO.tmp"

    fun hasImported(dir: File): Boolean =
        File(dir, IMPORTED).isFile || File(dir, IMPORTED_INFO).isFile

    /** Deletes only the imported GGUF artifacts in [dir], leaving bundled or pushed models untouched. */
    fun deleteImported(dir: File): Boolean {
        val gguf = File(dir, IMPORTED)
        val info = File(dir, IMPORTED_INFO)
        val ggufTmp = File(dir, IMPORTED_TMP)
        val infoTmp = File(dir, IMPORTED_INFO_TMP)
        listOf(gguf, info, ggufTmp, infoTmp).forEach { file ->
            if (file.exists()) file.delete()
        }
        return !gguf.exists() && !info.exists()
    }

    /** Writes [jsonText] to [IMPORTED_INFO] via a temp file so failed writes never clear old metadata. */
    fun writeImportedInfoAtomically(dir: File, jsonText: String) {
        dir.mkdirs()
        val tmp = File(dir, IMPORTED_INFO_TMP)
        val target = File(dir, IMPORTED_INFO)
        try {
            tmp.outputStream().use { output ->
                output.write(jsonText.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                target.writeText(jsonText, Charsets.UTF_8)
                tmp.delete()
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }
}

/**
 * Finds the model to load, in this order:
 * 1. debug builds only: `model.gguf` pushed to the app's external files dir, to try another model without
 *    rebuilding: `adb push model.gguf /sdcard/Android/data/ai.skimlingo.app/files/model.gguf`
 * 2. a model the user imported through the system file picker ([import])
 * 3. the model bundled in the APK (assets/models), copied once to private storage because the engine maps
 *    files by path
 * Otherwise [prepare] throws [ModelException.Kind.NO_MODEL].
 */
class ModelStore(private val context: Context) {
    private val dir = File(context.noBackupFilesDir, "models")

    suspend fun prepare(onProgress: (Float) -> Unit): PreparedModel = withContext(Dispatchers.IO) {
        pushedModel()?.let { return@withContext it }
        importedModel()?.let { return@withContext it }
        bundledModel(onProgress)
    }

    fun hasImportedModel(): Boolean = ImportedModelFiles.hasImported(dir)

    suspend fun deleteImported(): Boolean = withContext(Dispatchers.IO) {
        ImportedModelFiles.deleteImported(dir)
    }

    /** Copies a GGUF chosen by the user into private storage; it replaces any earlier import. */
    suspend fun import(
        uri: Uri,
        onProgress: (Float) -> Unit,
        expectedSha256: String? = null,
    ): PreparedModel = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "model.gguf"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val input = resolver.openInputStream(uri) ?: throw ModelException(ModelException.Kind.IO)
        input.use { stream ->
            val magic = ByteArray(4)
            val magicRead = stream.readFully(magic)
            if (!ModelIntegrityVerifier.verifyGgufHeader(magic, magicRead)) {
                throw ModelException(ModelException.Kind.NOT_GGUF)
            }
            val cleanExpectedSha = expectedSha256?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanExpectedSha != null && !ModelIntegrityVerifier.isValidSha256Hex(cleanExpectedSha)) {
                throw ModelException(ModelException.Kind.DAMAGED)
            }
            val t0 = SystemClock.elapsedRealtime()
            dir.mkdirs()
            val target = File(dir, IMPORTED)
            val stats = copyTo(
                head = sequenceOf<Any>(magic, stream),
                target = target,
                size = size.takeIf { it > 0 },
                sha256 = cleanExpectedSha,
                onProgress = onProgress,
            )
            ImportedModelFiles.writeImportedInfoAtomically(
                dir,
                JSONObject()
                    .put("name", name)
                    .put("size", stats.bytesWritten)
                    .put("sha256", stats.sha256Hex)
                    .toString(),
            )
            PreparedModel(
                file = target,
                name = name,
                sizeBytes = stats.bytesWritten,
                source = PreparedModel.Source.IMPORTED,
                copyMs = SystemClock.elapsedRealtime() - t0,
                sha256 = stats.sha256Hex,
            )
        }
    }

    private fun pushedModel(): PreparedModel? {
        if (!BuildConfig.DEBUG) return null      // never load an unchecked file from shared storage in release
        val f = context.getExternalFilesDir(null)?.let { File(it, "model.gguf") } ?: return null
        if (!f.isFile || f.length() == 0L) return null
        return PreparedModel(f, f.name, f.length(), PreparedModel.Source.PUSHED, 0)
    }

    private fun importedModel(): PreparedModel? {
        val f = File(dir, IMPORTED)
        val info = File(dir, IMPORTED_INFO)
        if (!f.isFile || !info.isFile) return null
        val json = runCatching { JSONObject(info.readText()) }.getOrNull() ?: return null
        val name = json.optString("name", f.name)
        val expectedSize = json.optLong("size", -1L)
        val recordedSha = json.optString("sha256", "").trim().takeIf { it.isNotEmpty() }
        val metadata = ImportedModelMetadata(name = name, sizeBytes = expectedSize, sha256Hex = recordedSha)
        if (!ModelIntegrityVerifier.verifyImportedFileIntegrity(f, metadata)) {
            return null
        }
        val resolvedSha = recordedSha ?: runCatching { ModelIntegrityVerifier.computeSha256Hex(f) }.getOrNull()
        return PreparedModel(f, name, f.length(), PreparedModel.Source.IMPORTED, 0, sha256 = resolvedSha)
    }

    private fun bundledModel(onProgress: (Float) -> Unit): PreparedModel {
        val manifest = try {
            context.assets.open("$ASSET_DIR/model.json").use { JSONObject(it.readBytes().decodeToString()) }
        } catch (e: IOException) {
            throw ModelException(ModelException.Kind.NO_MODEL, cause = e)
        }
        val asset = manifest.getString("file")
        val size = manifest.getLong("size")
        val sha256 = manifest.getString("sha256")
        val name = manifest.optString("name", asset)

        val target = File(dir, asset)
        val marker = File(dir, "$asset.sha256")
        if (target.length() == size && marker.isFile && marker.readText().trim() == sha256) {
            return PreparedModel(target, name, size, PreparedModel.Source.BUNDLED, 0, sha256 = sha256)
        }

        // a different or partial copy: drop it and copy again
        target.delete()
        marker.delete()
        dir.mkdirs()
        val t0 = SystemClock.elapsedRealtime()
        context.assets.openFd("$ASSET_DIR/$asset").use { afd ->
            FileInputStream(afd.fileDescriptor).use { input ->
                input.channel.position(afd.startOffset)
                copyTo(sequenceOf<Any>(input.limited(size)), target, size, sha256, onProgress)
            }
        }
        marker.writeText(sha256)
        return PreparedModel(target, name, size, PreparedModel.Source.BUNDLED, SystemClock.elapsedRealtime() - t0, sha256 = sha256)
    }

    /**
     * Writes the [head] chunks and then the stream to [target] through a temporary file, after checking the
     * free space when the size is known; verifies [sha256] when given. Returns byte count and SHA-256 digest.
     */
    private fun copyTo(
        head: Sequence<Any>,
        target: File,
        size: Long?,
        sha256: String?,
        onProgress: (Float) -> Unit,
    ): ModelCopyStats {
        if (size != null) ensureSpace(size)
        val tmp = File(target.path + ".tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        var ok = false
        try {
            tmp.outputStream().use { output ->
                val buf = ByteArray(4 shl 20)
                for (part in head) {
                    when (part) {
                        is ByteArray -> {
                            digest.update(part)
                            output.write(part)
                            written += part.size
                        }
                        is InputStream -> while (true) {
                            val n = part.read(buf)
                            if (n < 0) break
                            digest.update(buf, 0, n)
                            output.write(buf, 0, n)
                            written += n
                            if (size != null) onProgress(written.toFloat() / size)
                        }
                    }
                }
                output.fd.sync()
            }
            if (size != null && written != size) throw ModelException(ModelException.Kind.DAMAGED, written)
            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (!ModelIntegrityVerifier.verifyExpectedSha256(actualSha, sha256)) {
                throw ModelException(ModelException.Kind.DAMAGED, written)
            }
            if (!tmp.renameTo(target)) throw ModelException(ModelException.Kind.IO)
            ok = true
            return ModelCopyStats(bytesWritten = written, sha256Hex = actualSha)
        } catch (e: ModelException) {
            throw e
        } catch (e: IOException) {
            throw ModelException(ModelException.Kind.IO, written, e)
        } finally {
            if (!ok) tmp.delete()
        }
    }

    private fun ensureSpace(size: Long) {
        val storage = context.getSystemService(StorageManager::class.java)
        val free = runCatching { storage.getAllocatableBytes(storage.getUuidForPath(dir)) }.getOrDefault(Long.MAX_VALUE)
        val needed = size + SPACE_MARGIN
        if (free < needed) throw ModelException(ModelException.Kind.NOT_ENOUGH_SPACE, needed)
    }

    /** Reads until [b] is full or the stream ends; returns the number of bytes read. */
    private fun InputStream.readFully(b: ByteArray): Int {
        var n = 0
        while (n < b.size) {
            val r = read(b, n, b.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    private fun InputStream.limited(limit: Long): InputStream = object : InputStream() {
        var left = limit
        override fun read(): Int = if (left <= 0) -1 else this@limited.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = this@limited.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
    }

    private companion object {
        const val ASSET_DIR = "models"
        const val IMPORTED = ImportedModelFiles.IMPORTED
        const val IMPORTED_INFO = ImportedModelFiles.IMPORTED_INFO
        const val SPACE_MARGIN = 64L shl 20
    }
}
