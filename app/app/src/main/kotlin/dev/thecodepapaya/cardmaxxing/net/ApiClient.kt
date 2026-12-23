package dev.thecodepapaya.cardmaxxing.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException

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
    /** Upper bound on a snapshot download; anything larger is refused before it is read in full. */
    val maxSnapshotBytes: Long = 16L * 1024 * 1024,
    /** Upper bound on any JSON response. */
    val maxJsonBytes: Long = 8L * 1024 * 1024,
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
    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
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

    val maxSnapshotBytes: Long get() = config.maxSnapshotBytes

    /** GET /v1/catalog/latest. Null when the server has no snapshot yet (404). */
    suspend fun latestCatalog(): CatalogMeta? {
        val r = send("GET", "v1/catalog/latest", maxBytes = config.maxJsonBytes)
        if (r.status == 404) return null
        ensureOk(r)
        return decode(r) { JsonTypeCheck.decodeStrict(ApiJson, CatalogMeta.serializer(), it) }
    }

    /** The exact bytes at [path] (the `url` of [CatalogMeta]), which must be a path on the API host. */
    suspend fun snapshotBytes(path: String): ByteArray {
        require(path.startsWith("/") && !path.startsWith("//")) { "snapshot url must be a path on the API host" }
        val r = send("GET", path.removePrefix("/"), maxBytes = config.maxSnapshotBytes)
        ensureOk(r)
        return r.body
    }

    /** GET /v1/templates, one page. */
    internal suspend fun templatePage(sinceVersion: Long, limit: Int): TemplateSyncPage {
        require(sinceVersion >= 0) { "sinceVersion < 0" }
        val r = send("GET", "v1/templates", query = mapOf("since_version" to "$sinceVersion", "limit" to "$limit"), maxBytes = config.maxJsonBytes)
        ensureOk(r)
        return decode(r) { JsonTypeCheck.decodeStrict(ApiJson, TemplateSyncPage.serializer(), it) }
    }

    /**
     * POST /v1/templates/generate. The caller ([HttpTemplateBackend]) has already passed the body through
     * [ScrubbedPayloadGuard]; this method checks again, so no code path can send unscrubbed text.
     */
    internal suspend fun generateTemplate(request: GenerateTemplateRequest): HttpResult {
        ScrubbedPayloadGuard.preload()
        ScrubbedPayloadGuard.assertSendable(request.senderId, request.scrubbedText)
        val body = ApiJson.encodeToString(GenerateTemplateRequest.serializer(), request).toByteArray(Charsets.UTF_8)
        return send("POST", "v1/templates/generate", body = body, token = true, maxBytes = config.maxJsonBytes)
    }

    private suspend fun send(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        token: Boolean = false,
        maxBytes: Long,
    ): HttpResult = withContext(io) {
        val qs = if (query.isEmpty()) "" else query.entries.joinToString("&", prefix = "?") {
            URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
        }
        val url: URL = base.resolve(path + qs).toURL()
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = config.connectTimeoutMillis
            conn.readTimeout = config.readTimeoutMillis
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "application/json")
            if (token) conn.setRequestProperty("X-App-Token", config.appToken)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val status = conn.responseCode
            val stream: InputStream? = if (status in 200..299) conn.inputStream else conn.errorStream
            val declared = conn.contentLengthLong
            if (declared > maxBytes) throw ApiProtocolException("response larger than $maxBytes bytes")
            val bytes = stream?.use { readLimited(it, maxBytes) } ?: ByteArray(0)
            HttpResult(status, conn.headerFields.filterKeys { it != null }, bytes)
        } finally {
            conn.disconnect()
        }
    }

    private fun readLimited(input: InputStream, max: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > max) throw ApiProtocolException("response larger than $max bytes")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    internal companion object {
        const val USER_AGENT = "cardmaxxing-app"

        fun ensureOk(r: HttpResult) {
            if (r.status in 200..299) return
            throw ApiHttpException(r.status, errorCode(r), r.header("Retry-After")?.trim()?.toLongOrNull())
        }

        fun errorCode(r: HttpResult): String? = try {
            ApiJson.decodeFromString(ApiErrorBody.serializer(), r.body.toString(Charsets.UTF_8)).error.code
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }

        inline fun <T> decode(r: HttpResult, block: (String) -> T): T = try {
            block(r.body.toString(Charsets.UTF_8))
        } catch (e: SerializationException) {
            throw ApiProtocolException("unexpected response shape", e)
        } catch (e: IllegalArgumentException) {
            throw ApiProtocolException("unexpected response shape", e)
        }
    }
}
