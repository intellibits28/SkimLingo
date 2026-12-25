package ai.voxnexus.mt.demo.ui

import ai.voxnexus.mt.demo.cloud.AppMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** WP-07: Home routes Cloud only in explicit Cloud mode. */
class HomeCloudRoutingTest {
    @Test fun cloudModeUsesCloud() {
        assertTrue(homeUsesCloud(AppMode.CLOUD))
    }
    @Test fun localModeStaysLocal() {
        assertFalse(homeUsesCloud(AppMode.LOCAL))
    }
}
