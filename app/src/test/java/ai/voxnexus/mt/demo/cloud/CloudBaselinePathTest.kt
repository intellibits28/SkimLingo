package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * WP-06B device-gate regression: baseline asset path must match
 * the bundled asset, and a missing baseline must never be
 * classified as CONSENT_INVALID.
 */
class CloudBaselinePathTest {

    @Test
    fun baselineAssetPathMatchesBundledAsset() {
        assertEquals(
            "cloud/baseline/baseline-my-v1.txt",
            CloudBookDispatchFactory.BASELINE_ASSET_PATH,
        )
    }

    @Test
    fun missingBaselineIsNotConsentInvalid() {
        val paused = CloudJobStart.Paused(
            CloudPauseReason.BASELINE_MISSING,
        )
        assertNotEquals(
            CloudPauseReason.CONSENT_INVALID,
            paused.reason,
        )
    }
}
