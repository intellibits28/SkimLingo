package ai.voxnexus.mt.demo.cloud

import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * WP-04 HTTP transport (Scope Freeze fb1bf897..., C1/C3 ratified
 * 2026-12-24). Zero-dependency HttpURLConnection (D-07), HTTPS only
 * (D-08), non-streaming v1. No retries inside transport, ever: retry
 * policy belongs to explicit user action (WP-09), and ambiguity after
 * dispatch is OUTCOME_UNKNOWN (Recovery B).
 */
data class CloudHttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val body: ByteArray,
    val connectTimeoutMillis: Int = 15_000,
    val readTimeoutMillis: Int = 120_000,
) {
    override fun equals(other: Any?): Boolean =
        other is CloudHttpRequest && url == other.url &&
            headers == other.headers && body.contentEquals(other.body)

    override fun hashCode(): Int =
        31 * (31 * url.hashCode() + headers.hashCode()) + body.contentHashCode()

    /** Never render headers, body, or raw query params: they may carry credentials/content. */
    override fun toString(): String =
        "CloudHttpRequest(url=${SecretScrubber.scrubUrl(url)}, bodyBytes=${body.size})"
}

data class CloudHttpResponse(
    val statusCode: Int,
    val body: ByteArray,
    val retryAfterHeader: String? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is CloudHttpResponse && statusCode == other.statusCode &&
            body.contentEquals(other.body)

    override fun hashCode(): Int =
        31 * statusCode + body.contentHashCode()

    override fun toString(): String =
        "CloudHttpResponse(statusCode=$statusCode, bodyBytes=${body.size})"
}

/** Sanitized failure category for diagnostics; never carries secrets. */
enum class CloudFailureCategory {
    DNS, CONNECT, TLS, TIMEOUT, CONNECTION_RESET, HTTP_RESPONSE, UNKNOWN,
}

/**
 * Sanitized diagnostic detail: category, phase, root exception
 * class simple name, elapsed time, HTTP status, and allowlisted
 * provider error code/status only. Never keys, headers, or body text.
 */
data class CloudDiagnostic(
    val category: CloudFailureCategory,
    val phase: String,
    val rootCauseClass: String? = null,
    val elapsedMs: Long? = null,
    val httpStatus: Int? = null,
    val providerError: String? = null,
) {
    fun summary(): String = buildString {
        append(category.name)
        append(" phase=").append(phase)
        rootCauseClass?.let { append(" cause=").append(it) }
        elapsedMs?.let { append(" elapsedMs=").append(it) }
        httpStatus?.let { append(" http=").append(it) }
        providerError?.let { append(" provider=").append(it) }
    }
}

/** Classify a transport throwable; root cause class name only. */
fun classifyTransportFailure(e: Throwable): CloudFailureCategory {
    var cur: Throwable? = e
    while (cur != null) {
        when (cur) {
            is UnknownHostException -> return CloudFailureCategory.DNS
            is SSLException -> return CloudFailureCategory.TLS
            is SocketTimeoutException -> return CloudFailureCategory.TIMEOUT
            is ConnectException -> return CloudFailureCategory.CONNECT
            is SocketException -> return CloudFailureCategory.CONNECTION_RESET
        }
        cur = cur.cause
    }
    return CloudFailureCategory.UNKNOWN
}

fun rootCauseClassName(e: Throwable): String {
    var cur = e
    while (cur.cause != null && cur.cause !== cur) cur = cur.cause!!
    return cur.javaClass.simpleName
}

/** Transport failure classified for G-09 outcome mapping. */
class CloudTransportException(
    val kind: AmbiguousOutcomeKind,
    cause: Throwable? = null,
    val diagnostic: CloudDiagnostic? = null,
) : Exception(SecretScrubber.scrub("transport failure: $kind"), cause)

interface CloudTransport {
    /**
     * Performs one POST. Returns the response for any HTTP status
     * (error bodies included, for documented-rejection mapping);
     * throws [CloudTransportException] only when no complete HTTP
     * response was obtained.
     */
    fun post(
        request: CloudHttpRequest,
        requestId: String? = null,
    ): CloudHttpResponse

    /** Performs one GET (e.g., `/models` discovery). */
    fun get(
        url: String,
        headers: Map<String, String>,
    ): CloudHttpResponse = throw CloudTransportException(
        AmbiguousOutcomeKind.CONNECTION_RESET,
    )

    /** Best-effort disconnect of one in-flight call, if supported. */
    fun disconnect(requestId: String) {}
}

class HttpUrlConnectionTransport : CloudTransport {
    private val activeConnections =
        java.util.concurrent.ConcurrentHashMap<String, HttpURLConnection>()

    override fun post(
        request: CloudHttpRequest,
        requestId: String?,
    ): CloudHttpResponse {
        require(request.url.startsWith("https://")) {
            "Cloud transport is HTTPS only"
        }
        val startedNs = System.nanoTime()
        var phase = "connect"
        val connection = URL(request.url).openConnection() as HttpURLConnection
        if (requestId != null) activeConnections[requestId] = connection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = request.connectTimeoutMillis
            connection.readTimeout = request.readTimeoutMillis
            connection.doOutput = true
            connection.instanceFollowRedirects = false
            for ((name, value) in request.headers) {
                connection.setRequestProperty(name, value)
            }
            phase = "write"
            connection.outputStream.use { it.write(request.body) }
            phase = "read"
            val status = connection.responseCode
            val stream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val body = stream?.use { readBounded(it) } ?: ByteArray(0)
            return CloudHttpResponse(status, body, connection.getHeaderField("Retry-After"))
        } catch (e: SocketTimeoutException) {
            throw CloudTransportException(
                AmbiguousOutcomeKind.TIMEOUT, e,
                CloudDiagnostic(
                    CloudFailureCategory.TIMEOUT, phase,
                    rootCauseClassName(e),
                    (System.nanoTime() - startedNs) / 1_000_000,
                ),
            )
        } catch (e: IOException) {
            throw CloudTransportException(
                AmbiguousOutcomeKind.CONNECTION_RESET, e,
                CloudDiagnostic(
                    classifyTransportFailure(e), phase,
                    rootCauseClassName(e),
                    (System.nanoTime() - startedNs) / 1_000_000,
                ),
            )
        } finally {
            if (requestId != null) activeConnections.remove(requestId)
            connection.disconnect()
        }
    }

    override fun get(
        url: String,
        headers: Map<String, String>,
    ): CloudHttpResponse {
        require(url.startsWith("https://")) {
            "Cloud transport is HTTPS only"
        }
        val startedNs = System.nanoTime()
        var phase = "connect"
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = false
            for ((name, value) in headers) {
                connection.setRequestProperty(name, value)
            }
            phase = "read"
            val status = connection.responseCode
            val stream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val body = stream?.use { readBounded(it) } ?: ByteArray(0)
            return CloudHttpResponse(status, body, connection.getHeaderField("Retry-After"))
        } catch (e: SocketTimeoutException) {
            throw CloudTransportException(
                AmbiguousOutcomeKind.TIMEOUT,
                e,
                CloudDiagnostic(
                    CloudFailureCategory.TIMEOUT,
                    phase,
                    rootCauseClassName(e),
                    (System.nanoTime() - startedNs) / 1_000_000,
                ),
            )
        } catch (e: IOException) {
            throw CloudTransportException(
                AmbiguousOutcomeKind.CONNECTION_RESET,
                e,
                CloudDiagnostic(
                    classifyTransportFailure(e),
                    phase,
                    rootCauseClassName(e),
                    (System.nanoTime() - startedNs) / 1_000_000,
                ),
            )
        } finally {
            connection.disconnect()
        }
    }

    override fun disconnect(requestId: String) {
        activeConnections[requestId]?.disconnect()
    }

    /** Bounded body read: oversized bodies fail as interrupted. */
    private fun readBounded(stream: java.io.InputStream): ByteArray {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            out.write(buffer, 0, read)
            if (out.size() > MAX_BODY_BYTES) {
                throw CloudTransportException(
                    AmbiguousOutcomeKind.INTERRUPTED_RESPONSE,
                )
            }
        }
        return out.toByteArray()
    }

    private companion object {
        const val MAX_BODY_BYTES: Int = 4 * 1024 * 1024
    }
}
