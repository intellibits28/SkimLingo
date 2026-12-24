package ai.voxnexus.mt.demo.cloud

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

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

    /** Never render headers or body: they may carry credentials/content. */
    override fun toString(): String =
        "CloudHttpRequest(url=$url, bodyBytes=${body.size})"
}

data class CloudHttpResponse(
    val statusCode: Int,
    val body: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is CloudHttpResponse && statusCode == other.statusCode &&
            body.contentEquals(other.body)

    override fun hashCode(): Int =
        31 * statusCode + body.contentHashCode()

    override fun toString(): String =
        "CloudHttpResponse(statusCode=$statusCode, bodyBytes=${body.size})"
}

/** Transport failure classified for G-09 outcome mapping. */
class CloudTransportException(
    val kind: AmbiguousOutcomeKind,
    cause: Throwable? = null,
) : Exception("transport failure: $kind", cause)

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
            connection.outputStream.use { it.write(request.body) }
            val status = connection.responseCode
            val stream = if (status in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val body = stream?.use { readBounded(it) } ?: ByteArray(0)
            return CloudHttpResponse(status, body)
        } catch (e: SocketTimeoutException) {
            throw CloudTransportException(AmbiguousOutcomeKind.TIMEOUT, e)
        } catch (e: IOException) {
            throw CloudTransportException(
                AmbiguousOutcomeKind.CONNECTION_RESET,
                e,
            )
        } finally {
            if (requestId != null) activeConnections.remove(requestId)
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
