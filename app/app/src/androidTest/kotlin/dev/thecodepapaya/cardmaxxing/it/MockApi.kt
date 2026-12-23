package dev.thecodepapaya.cardmaxxing.it

import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest

/**
 * A stand-in for the Go API, on the emulator's loopback inside the test process. The debug network security config
 * allows cleartext to 127.0.0.1 only for debug builds. Routes are plain lambdas keyed by "METHOD /path".
 */
class MockApi : AutoCloseable {
    val server = MockWebServer()
    val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val routes = LinkedHashMap<String, (RecordedRequest) -> MockResponse>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val key = "${request.method} ${request.url.encodedPath}"
                return routes[key]?.invoke(request)
                    ?: MockResponse.Builder().code(404).body("""{"error":{"code":"not_found","message":"no route $key"}}""").build()
            }
        }
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    val baseUrl: String get() = "http://127.0.0.1:${server.port}"

    fun route(methodAndPath: String, handler: (RecordedRequest) -> MockResponse) {
        routes[methodAndPath] = handler
    }

    fun json(code: Int, body: String): MockResponse =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    fun bytes(body: ByteArray): MockResponse =
        MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(okio.Buffer().write(body)).build()

    fun paths(): List<String> = requests.map { "${it.method} ${it.url.encodedPath}" }

    override fun close() = server.close()
}
