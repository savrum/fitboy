package archive

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import java.net.URLDecoder

/** Run with ./gradlew jdSmokeTest to verify JD API payloads and error parsing offline. */
fun main() = runBlocking {
    var lastAddLinksQuery = ""
    var failAddLinks = false

    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    fun HttpServer.reply(path: String, status: Int, body: String, onRequest: (String) -> Unit = {}) {
        createContext(path) { exchange ->
            val raw = exchange.requestURI.rawQuery.orEmpty()
            onRequest(raw)
            val failing = failAddLinks && path.contains("addLinks")
            val payload = if (failing) {
                """{"src":"DEVICE","type":"BAD_PARAMETERS","data":"Destination folder not found: Z:\\missing"}"""
            } else body
            val bytes = payload.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(if (failing) 400 else status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    server.reply("/linkgrabberv2/addLinks", 200, """{"jobID":1}""") { raw ->
        lastAddLinksQuery = URLDecoder.decode(raw.substringAfter("query="), "UTF-8")
    }
    server.reply(
        "/downloadsV2/queryPackages",
        200,
        """[{"name":"Cohen 1939","uuid":1,"bytesLoaded":50,"bytesTotal":100,"speed":1024,"status":"Downloading","finished":false}]""",
    )
    server.reply("/downloadsV2/queryLinks", 200, """[{"name":"part1.rar","uuid":2,"bytesLoaded":50,"bytesTotal":100}]""")
    server.start()

    try {
        val client = JDownloaderClient(createHttpClient()) { "http://127.0.0.1:${server.address.port}" }
        check(client.isReachable()) { "isReachable should be true" }
        check(client.queryPackages().single().name == "Cohen 1939") { "queryPackages parsing failed" }
        check(client.queryLinks().single().name == "part1.rar") { "queryLinks parsing failed" }

        val count = client.addLinks(
            links = listOf("https://api.torbox.app/v1/api/torrents/requestdl?token=abc&torrent_id=1&file_id=2"),
            packageName = "Cohen 1939",
            destinationFolder = "D:\\Games\\Cohen 1939",
        )
        check(count == 1) { "addLinks count mismatch" }
        check("overwritePackagizerRules" in lastAddLinksQuery) { "overwritePackagizerRules missing" }
        check("D:\\\\Games\\\\Cohen 1939" in lastAddLinksQuery) { "Windows path not JSON-escaped: $lastAddLinksQuery" }

        failAddLinks = true
        val error = runCatching {
            client.addLinks(listOf("https://example.com/file"), "Test", destinationFolder = "Z:\\missing")
        }.exceptionOrNull()
        check(error is JdApiException && "BAD_PARAMETERS" in (error.errorType ?: "")) {
            "Expected structured JD error, got: $error"
        }

        println("JD client smoke test passed (folder, escaping, batching, error parsing)")
    } finally {
        server.stop(0)
    }
}
