package ai.voxnexus.mt.demo.cloud

import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Diagnostic classification + sanitization (no secrets, ever). */
class CloudDiagnosticTest {

    @Test
    fun classifiesDnsConnectTlsTimeoutResetUnknown() {
        assertEquals(
            CloudFailureCategory.DNS,
            classifyTransportFailure(UnknownHostException("host")),
        )
        assertEquals(
            CloudFailureCategory.CONNECT,
            classifyTransportFailure(ConnectException("refused")),
        )
        assertEquals(
            CloudFailureCategory.TLS,
            classifyTransportFailure(SSLHandshakeException("bad cert")),
        )
        assertEquals(
            CloudFailureCategory.TIMEOUT,
            classifyTransportFailure(SocketTimeoutException("slow")),
        )
        assertEquals(
            CloudFailureCategory.CONNECTION_RESET,
            classifyTransportFailure(SocketException("reset")),
        )
        assertEquals(
            CloudFailureCategory.UNKNOWN,
            classifyTransportFailure(IOException("other")),
        )
    }

    @Test
    fun wrappedCauseIsFoundAndRootClassNamed() {
        val wrapped = IOException(
            "outer", UnknownHostException("generativelanguage"),
        )
        assertEquals(
            CloudFailureCategory.DNS,
            classifyTransportFailure(wrapped),
        )
        assertEquals(
            "UnknownHostException",
            rootCauseClassName(wrapped),
        )
    }

    @Test
    fun summaryContainsNoSecretMaterial() {
        val summary = CloudDiagnostic(
            category = CloudFailureCategory.HTTP_RESPONSE,
            phase = "read",
            rootCauseClass = "SocketException",
            elapsedMs = 42,
            httpStatus = 503,
            providerError = "UNAVAILABLE",
        ).summary()
        assertFalse(summary.contains("Bearer"))
        assertFalse(summary.contains("apiKey"))
        assertEquals(
            "HTTP_RESPONSE phase=read cause=SocketException " +
                "elapsedMs=42 http=503 provider=UNAVAILABLE",
            summary,
        )
    }
}
