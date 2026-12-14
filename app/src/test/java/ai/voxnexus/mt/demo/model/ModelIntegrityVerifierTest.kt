package ai.voxnexus.mt.demo.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.charset.StandardCharsets

class ModelIntegrityVerifierTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ggufHeaderAndSha256VerificationDetectCorruptionAndMatchExpected() {
        assertTrue(ModelIntegrityVerifier.verifyGgufHeader("GGUF".toByteArray(StandardCharsets.US_ASCII), 4))
        assertFalse(ModelIntegrityVerifier.verifyGgufHeader("GGU".toByteArray(StandardCharsets.US_ASCII), 3))
        assertFalse(ModelIntegrityVerifier.verifyGgufHeader("PK\u0003\u0004".toByteArray(StandardCharsets.US_ASCII), 4))

        val modelFile = tempFolder.newFile("imported.gguf")
        modelFile.writeBytes("GGUF\u0003\u0000\u0000\u0000payload-weights".toByteArray(StandardCharsets.US_ASCII))
        val digest = ModelIntegrityVerifier.computeSha256Hex(modelFile)

        assertTrue(ModelIntegrityVerifier.isValidSha256Hex(digest))
        assertFalse(ModelIntegrityVerifier.isValidSha256Hex("not-a-hash"))
        assertTrue(ModelIntegrityVerifier.verifyExpectedSha256(digest, null))
        assertTrue(ModelIntegrityVerifier.verifyExpectedSha256(digest, digest.uppercase()))
        assertFalse(ModelIntegrityVerifier.verifyExpectedSha256(digest, "0".repeat(64)))

        val metadata = ImportedModelMetadata("model.gguf", modelFile.length(), digest)
        assertTrue(ModelIntegrityVerifier.verifyImportedFileIntegrity(modelFile, metadata))

        // Legacy imported.json without sha256 still validates header and size cleanly.
        assertTrue(
            ModelIntegrityVerifier.verifyImportedFileIntegrity(
                modelFile,
                ImportedModelMetadata("model.gguf", modelFile.length(), null),
            ),
        )

        // Flip 1 byte without changing file size -> SHA-256 integrity check fails!
        val bytes = modelFile.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0x01).toByte()
        modelFile.writeBytes(bytes)
        assertFalse(ModelIntegrityVerifier.verifyImportedFileIntegrity(modelFile, metadata))
    }

    @Test
    fun parseSha256SidecarSelectsMatchingEntry() {
        val h1 = "a".repeat(64)
        val h2 = "b".repeat(64)
        val sidecar = """
            # checksums
            $h1  other-model.gguf
            $h2 *VoxNexus-MT-0.6B-Q4_0.gguf
        """.trimIndent()

        assertEquals(h2, ModelIntegrityVerifier.parseSha256Sidecar(sidecar, "path/VoxNexus-MT-0.6B-Q4_0.gguf"))
        assertEquals(h1, ModelIntegrityVerifier.parseSha256Sidecar(sidecar, null))
        assertNull(ModelIntegrityVerifier.parseSha256Sidecar("# empty only\n", null))
    }
}
