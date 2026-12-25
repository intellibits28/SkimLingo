package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Test

/** Cloud Reliability D4 Retry-After cap: >60s pauses. */
class RetryAfterParserTest {
    @Test
    fun waitsUpToCapAndPausesBeyond() {
        assertEquals(
            RetryAfterParser.Result.Wait(30),
            RetryAfterParser.parse("30"),
        )
        assertEquals(
            RetryAfterParser.Result.Wait(60),
            RetryAfterParser.parse(" 60 "),
        )
        assertEquals(
            RetryAfterParser.Result.Pause,
            RetryAfterParser.parse("61"),
        )
        assertEquals(
            RetryAfterParser.Result.Pause,
            RetryAfterParser.parse("120"),
        )
    }

    @Test
    fun missingOrUnparseablePauses() {
        assertEquals(
            RetryAfterParser.Result.Pause,
            RetryAfterParser.parse(null),
        )
        assertEquals(
            RetryAfterParser.Result.Pause,
            RetryAfterParser.parse("soon"),
        )
        assertEquals(
            RetryAfterParser.Result.Pause,
            RetryAfterParser.parse("-5"),
        )
    }
}
