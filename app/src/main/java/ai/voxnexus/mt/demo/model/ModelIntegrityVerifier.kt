package ai.voxnexus.mt.demo.model

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

data class ModelCopyStats(
    val bytesWritten: Long,
    val sha256Hex: String,
)

data class ImportedModelMetadata(
    val name: String,
    val sizeBytes: Long,
    val sha256Hex: String?,
)

/**
 * Pure-JVM integrity helpers for verifying GGUF headers and SHA-256 digests on imported models.
 */
object ModelIntegrityVerifier {
    private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
    private val SIDECAR_LINE_REGEX = Regex("^([0-9a-fA-F]{64})(?:\\s+[* ]?(.+))?$")

    fun verifyGgufHeader(header: ByteArray, bytesRead: Int): Boolean =
        bytesRead >= 4 &&
            header.size >= 4 &&
            header[0] == 'G'.code.toByte() &&
            header[1] == 'G'.code.toByte() &&
            header[2] == 'U'.code.toByte() &&
            header[3] == 'F'.code.toByte()

    fun isValidSha256Hex(value: String?): Boolean {
        val trimmed = value?.trim() ?: return false
        return SHA256_HEX_REGEX.matches(trimmed)
    }

    fun verifyExpectedSha256(actualSha256: String, expectedSha256: String?): Boolean {
        val cleanExpected = expectedSha256?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        if (!isValidSha256Hex(cleanExpected) || !isValidSha256Hex(actualSha256)) return false
        return actualSha256.trim().equals(cleanExpected, ignoreCase = true)
    }

    fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }
    }

    fun parseSha256Sidecar(text: String, expectedFileName: String? = null): String? {
        val cleanExpectedName = expectedFileName?.trim()?.takeIf { it.isNotEmpty() }
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
        var firstValidDigest: String? = null
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            val match = SIDECAR_LINE_REGEX.matchEntire(line) ?: continue
            val digest = match.groupValues[1].lowercase(Locale.ROOT)
            val fileToken = match.groupValues.getOrNull(2)?.trim()
                ?.substringAfterLast('/')
                ?.substringAfterLast('\\')
                .orEmpty()
            if (firstValidDigest == null) {
                firstValidDigest = digest
            }
            if (cleanExpectedName != null && fileToken.equals(cleanExpectedName, ignoreCase = true)) {
                return digest
            }
        }
        return if (cleanExpectedName == null) firstValidDigest else firstValidDigest
    }

    fun verifyImportedFileIntegrity(file: File, metadata: ImportedModelMetadata): Boolean {
        if (!file.isFile || file.length() < 4L || file.length() != metadata.sizeBytes) {
            return false
        }
        val magic = ByteArray(4)
        val headerRead = runCatching {
            FileInputStream(file).use { it.read(magic) }
        }.getOrDefault(-1)
        if (!verifyGgufHeader(magic, headerRead)) {
            return false
        }
        val recordedSha = metadata.sha256Hex?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        if (!isValidSha256Hex(recordedSha)) {
            return false
        }
        val actualSha = runCatching { computeSha256Hex(file) }.getOrNull() ?: return false
        return actualSha.equals(recordedSha, ignoreCase = true)
    }
}
