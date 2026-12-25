package ai.voxnexus.mt.demo.cloud

import ai.voxnexus.mt.demo.persistence.TranslationCacheKeys
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cloud Reliability zero-change guard: Local identity stays
 * byte-identical. Literals are the WP-00B golden vectors GV-01,
 * GV-05 and GV-07 (see LocalIdentityGoldenVectorTest); a mismatch
 * means stop and investigate, never update the literal to pass.
 */
class LocalIdentityTest {
    @Test
    fun gv01CacheHashLiteralUnchanged() {
        assertEquals(
            "991218271f7a642989963b74b13c900b75bc6a03b7ad91afceec9b77eb094a25",
            TranslationCacheKeys.cacheSourceHash("Hello world"),
        )
        assertEquals(
            "991218271f7a642989963b74b13c900b75bc6a03b7ad91afceec9b77eb094a25",
            TranslationCacheKeys.cacheSourceHash("  Hello world  "),
        )
    }

    @Test
    fun gv05VersionSuffixesUnchanged() {
        assertEquals(3, TranslationCacheKeys.CHUNKING_VERSION)
        assertEquals(2, TranslationCacheKeys.PROCESSING_VERSION)
    }

    @Test
    fun gv07JobIdLiteralUnchanged() {
        assertEquals(
            "epub-job-v1:abc123:en:my",
            TranslationCacheKeys.jobId("abc123", "en", "my"),
        )
    }
}
