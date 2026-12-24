package ai.voxnexus.mt.demo.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudFeedbackControllerTest {

    private fun record(
        id: String,
        state: CloudRequestState,
        input: Int? = null,
        output: Int? = null,
        sequence: Long = 1L,
    ) = CloudRequestRecord(
        requestId = id,
        requestIdentityDigest = "digest-$id",
        sourcePayloadDigest = "payload-$id",
        state = state,
        createdAtMillis = 0L,
        updatedAtMillis = 0L,
        sequence = sequence,
        attemptOf = null,
        jobId = null,
        bookId = null,
        chunkIndex = null,
        segmentOrdinal = null,
        providerId = "example-provider",
        modelId = "example-model",
        endpointHash = "hash",
        consentCredentialMarker = 1L,
        usageInputTokens = input,
        usageOutputTokens = output,
        errorCategory = null,
        responsePayload = null,
        recoveryNotified = false,
    )

    @Test
    fun testConnectionFailsClosed() {
        val controller = CloudFeedbackController({ emptyList() }, { null })
        assertEquals(
            TestConnectionState.NOT_YET_ENABLED,
            controller.testConnection(),
        )
    }

    @Test
    fun usageHonestyAndRecovery() {
        val records = mutableListOf(
            record("a", CloudRequestState.COMPLETED, 100, 50, 1L),
            record("b", CloudRequestState.COMPLETED, null, null, 2L),
            record("c", CloudRequestState.OUTCOME_UNKNOWN, null, null, 3L),
        )
        val controller = CloudFeedbackController(
            { records.toList() },
            { id ->
                val found = records.firstOrNull { it.requestId == id }
                if (found != null) records.remove(found)
                found
            },
        )
        val summary = controller.usageSummary()
        assertEquals(100L, summary.reportedInputTokens)
        assertEquals(50L, summary.reportedOutputTokens)
        assertEquals(1, summary.requestsWithUsage)
        assertEquals(1, summary.requestsWithoutUsage)
        assertEquals(1, summary.outcomeUnknownCount)
        assertEquals(listOf("c"), controller.outcomeUnknown().map {
            it.requestId
        })
        assertTrue(controller.discard("c"))
        assertFalse(controller.discard("missing"))
        assertEquals(0, controller.usageSummary().outcomeUnknownCount)
    }
}
