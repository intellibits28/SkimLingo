package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cloud Reliability D1/D4 pacing schedule bounds. */
class RetryPolicyTest {
    @Test
    fun scheduleIsOneTwoFourSecondsWithJitterBounds() {
        assertEquals(1_000L, RetryPolicy.delayMs(0, 0.0))
        assertTrue(RetryPolicy.delayMs(1, 0.2) in 1_600L..2_400L)
        assertTrue(RetryPolicy.delayMs(2, -0.2) in 3_200L..4_800L)
        // Jitter input is clamped to +/-20%.
        assertEquals(RetryPolicy.delayMs(0, 0.2), RetryPolicy.delayMs(0, 5.0))
        assertEquals(RetryPolicy.delayMs(0, -0.2), RetryPolicy.delayMs(0, -5.0))
    }

    @Test
    fun maxThreeRetriesThenExhausted() {
        assertEquals(3, RetryPolicy.MAX_RETRIES)
        assertNull(RetryPolicy.delayMsOrNull(3, 0.0))
        assertNull(RetryPolicy.delayMsOrNull(-1, 0.0))
    }

    @Test
    fun capacityStatusesAre429And503Only() {
        assertTrue(RetryPolicy.isCapacityStatus(429))
        assertTrue(RetryPolicy.isCapacityStatus(503))
        assertFalse(RetryPolicy.isCapacityStatus(500))
        assertFalse(RetryPolicy.isCapacityStatus(400))
    }
}
