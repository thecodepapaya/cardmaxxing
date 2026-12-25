package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.ports.TemplateRequest
import dev.thecodepapaya.cardmaxxing.pack.Pack
import dev.thecodepapaya.cardmaxxing.pack.PackManifest
import dev.thecodepapaya.cardmaxxing.pack.PackPart
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where the API is and how to call it. Filled from build config (see [NetBuildConfig]). */
data class ApiConfig(
    /** For example "https://api.example.com". No trailing path is needed; one is tolerated. */
    val baseUrl: String,
    /** Sent as X-App-Token on POST /v1/templates/generate only. */
    val appToken: String,
    /** Plain http is accepted only when true (debug builds talking to a local server). */
    val allowCleartext: Boolean = false,
    val connectTimeoutMillis: Int = 15_000,
    val readTimeoutMillis: Int = 30_000,
    /** Upper bound on the answer of /v1/templates/generate. */
    val maxJsonBytes: Long = 1024L * 1024,
) {
    init {
        val uri = URI(baseUrl)
        require(uri.scheme == "https" || (allowCleartext && uri.scheme == "http")) { "API base URL must be https" }
        require(!uri.host.isNullOrBlank()) { "API base URL has no host" }
    }
}

/** A non-2xx answer from the API. [code] is the Error schema's code when the body had one. */
class ApiHttpException(
    val status: Int,
    val code: String?,
    val retryAfterSeconds: Long?,
) : IOException("HTTP $status${code?.let { " ($it)" } ?: ""}")

/** A 2xx answer whose body did not have the documented shape. */
class ApiProtocolException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class HttpResult(val status: Int, val headers: Map<String, List<String>>, val body: ByteArray) {
    fun header(name: String): String? = headers.entries.firstOrNull { name.equals(it.key, ignoreCase = true) }?.value?.firstOrNull()
}

/**
 * Minimal HTTP client for api/openapi.yaml on HttpURLConnection: no cookies, no cache, a fixed User-Agent (the
 * platform default names the device model), and no body or token in any log.
 */
class ApiClient(
    private val config: ApiConfig,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val base: URI = URI(config.baseUrl.trimEnd('/') + "/")

    /** GET /v1/pack/manifest: the signed file, or null when the server has no pack or none but [activeVersion]. */
    suspend fun packManifest(activeVersion: Long): ByteArray? {
        val r = send("GET", "v1/pack/manifest", ifNoneMatch = "\"$activeVersion\"", maxBytes = PackManifest.MAX_SIGNED_BYTES.toLong())
        if (r.status == 304 || r.status == 404) return null
        ensureOk(r)
        return r.body
    }

    /** GET /v1/pack/parts/{sha256}: at most [size] bytes. The path is made from the hash, never taken from an answer. */
    suspend fun packPart(sha256: String, size: Long): ByteArray {
        val r = send("GET", "v1/pack/parts/$sha256", accept = "*/*", maxBytes = size)
        ensureOk(r)
        return r.body
    }

    /**
     * POST /v1/templates/generate. The last check before text leaves the phone: [ScrubbedPayloadGuard] with the rules of
     * [pack], whose hash goes along. Throws, and sends nothing, when the text breaks one or the rules cannot be read.
     */
    internal suspend fun generateTemplate(request: TemplateRequest, pack: Pack): HttpResult = withContext(io) {
        ScrubbedPayloadGuard.assertSendable(request.senderKey, request.scrubbedText, pack.scrubRules)
        val payload = GenerateTemplateRequest(request.senderKey, request.scrubbedText, request.detectedType, pack.sha256(PackPart.SCRUB_RULES))
        val body = ApiJson.encodeToString(GenerateTemplateRequest.serializer(), payload).toByteArray(Charsets.UTF_8)
        send("POST", "v1/templates/generate", body = body, token = true, maxBytes = config.maxJsonBytes)
    }

    private suspend fun send(
        method: String,
        path: String,
        accept: String = "application/json",
        ifNoneMatch: String? = null,
        body: ByteArray? = null,
        token: Boolean = false,
        maxBytes: Long,
    ): HttpResult = withContext(io) {
        val url: URL = base.resolve(path).toURL()
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = config.connectTimeoutMillis
            conn.readTimeout = config.readTimeoutMillis
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", accept)
            ifNoneMatch?.let { conn.setRequestProperty("If-None-Match", it) }
            if (token) conn.setRequestProperty("X-App-Token", config.appToken)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            val bytes = if (status in 200..299) {
                val declared = conn.contentLengthLong
                if (declared > maxBytes) throw tooLong(maxBytes)
                conn.inputStream.use { readUpTo(it, maxBytes + 1) }.also {
                    if (it.size > maxBytes) throw tooLong(maxBytes)
                    if (it.size < declared) throw IOException("response cut short")
                }
            } else {
                // [maxBytes] is for the answer that was asked for. A proxy's error page may be longer, and is still that error.
                conn.errorStream?.use { readUpTo(it, MAX_ERROR_BYTES) } ?: ByteArray(0)
            }
            HttpResult(status, conn.headerFields, bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun tooLong(max: Long) = ApiProtocolException("response larger than $max bytes")

    /** The first [max] bytes of [input], or all when there are fewer. */
    private fun readUpTo(input: InputStream, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (out.size() < max) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), max - out.size()).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal companion object {
        const val USER_AGENT = "cardmaxxing-app"
        const val MAX_ERROR_BYTES = 64L * 1024

        fun ensureOk(r: HttpResult) {
            if (r.status in 200..299) return
            throw ApiHttpException(r.status, errorCode(r), r.header("Retry-After")?.trim()?.toLongOrNull())
        }

        fun errorCode(r: HttpResult): String? = try {
            ApiJson.decodeFromString(ApiErrorBody.serializer(), r.body.toString(Charsets.UTF_8)).error.code
        } catch (e: IllegalArgumentException) {
            null
        }

        inline fun <T> decode(r: HttpResult, block: (String) -> T): T = shaped { block(r.body.toString(Charsets.UTF_8)) }

        /** [block], with what it throws at a wrong shape (SerializationException is one) as [ApiProtocolException]. */
        inline fun <T> shaped(block: () -> T): T = try {
            block()
        } catch (e: IllegalArgumentException) {
            throw ApiProtocolException("unexpected response shape", e)
        }
    }
}
