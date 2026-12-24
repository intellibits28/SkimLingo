package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * WP-05 pinned glossary fingerprint vectors (Authorization Request
 * f0e61797...). On mismatch: STOP and investigate; never auto-replace.
 */
class GlossaryFingerprintTest {

    @Test
    fun pinnedVector() {
        val entries = listOf(
            GlossaryEntry("chapter", "\u1021\u1001\u1014\u103a\u1038"),
            GlossaryEntry("SkimLingo", "SkimLingo"),
        )
        assertEquals(
            "3d51cbad4dcfd7366369b068a4c2d3601cefb3b153e0c1800b8b54e2e87f4354",
            GlossaryFingerprint.fingerprint(entries),
        )
    }

    @Test
    fun emptyVectorDistinctFromAbsent() {
        assertEquals(
            "0e4b6170462cae191513d84044d8b1f55ee2f5af7fc33f12ab2e119125287e2d",
            GlossaryFingerprint.fingerprint(emptyList()),
        )
    }

    @Test
    fun orderIndependentDuplicatesKept() {
        val a = GlossaryEntry("alpha", "A")
        val b = GlossaryEntry("beta", "B")
        assertEquals(
            GlossaryFingerprint.fingerprint(listOf(a, b)),
            GlossaryFingerprint.fingerprint(listOf(b, a)),
        )
        assertNotEquals(
            GlossaryFingerprint.fingerprint(listOf(a, b)),
            GlossaryFingerprint.fingerprint(listOf(a, b, b)),
        )
    }
}
