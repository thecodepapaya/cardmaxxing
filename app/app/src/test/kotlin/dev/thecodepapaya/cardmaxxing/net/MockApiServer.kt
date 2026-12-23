package dev.thecodepapaya.cardmaxxing.net

import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue

/** A local mock web server for the API (JDK HttpServer on a random port). Records every request it receives. */
class MockApiServer : Closeable {

    data class Recorded(val method: String, val path: String, val query: String?, val headers: Map<String, String>, val body: String)

    class Reply(val status: Int, val body: ByteArray = ByteArray(0), val headers: Map<String, String> = emptyMap()) {
        companion object {
            fun json(status: Int, body: String, headers: Map<String, String> = emptyMap()) =
                Reply(status, body.toByteArray(Charsets.UTF_8), headers + ("Content-Type" to "application/json"))
        }
    }

    val requests = ConcurrentLinkedQueue<Recorded>()

    /** Handlers by "METHOD /path"; each gets the query string. Unknown routes answer 404. */
    private val routes = HashMap<String, (String?) -> Reply>()

    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") }
            requests += Recorded(ex.requestMethod, ex.requestURI.path, ex.requestURI.rawQuery, headers, body)
            val handler = synchronized(routes) { routes["${ex.requestMethod} ${ex.requestURI.path}"] }
            val reply = handler?.invoke(ex.requestURI.rawQuery) ?: Reply.json(404, """{"error":{"code":"not_found","message":"no route"}}""")
            reply.headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            ex.sendResponseHeaders(reply.status, if (reply.body.isEmpty()) -1 else reply.body.size.toLong())
            if (reply.body.isNotEmpty()) ex.responseBody.use { it.write(reply.body) } else ex.close()
        }
        start()
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.address.port}"

    fun on(method: String, path: String, handler: (query: String?) -> Reply) {
        synchronized(routes) { routes["$method $path"] = handler }
    }

    fun client(token: String = "test-app-token-0123456789abcdef0123"): ApiClient =
        ApiClient(ApiConfig(baseUrl, token, allowCleartext = true))

    override fun close() = server.stop(0)
}
