package archive

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress

/** Run with ./gradlew torznabSmokeTest to verify Jackett JSON and Prowlarr JSON parsing offline. */
fun main() = runBlocking {
    var backend = TorznabBackend.JACKETT
    var lastQuery = ""
    var lastApiKey = ""

    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    fun reply(path: String, body: String, onRequest: (com.sun.net.httpserver.HttpExchange) -> Unit = {}) {
        server.createContext(path) { exchange ->
            onRequest(exchange)
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }

    reply(
        "/api/v2.0/indexers/all/results",
        """{"Results":[{"Title":"Game A","Tracker":"1337x","Size":123456789,"Seeders":12,"Peers":15,
        "MagnetUri":"magnet:?xt=urn:btih:1111111111111111111111111111111111111111&dn=GameA",
        "Link":"http://127.0.0.1:9117/dl/1337x/?jackett_apikey=secret&path=abc"}]}""",
    ) { ex ->
        lastQuery = ex.requestURI.query.orEmpty()
        lastApiKey = ""
    }

    reply("/api/v2.0/indexers", """[{"id":"1337x","title":"1337x","configured":true}]""")

    reply(
        "/api/v1/search",
        """[{"title":"Game B","magnetUrl":"magnet:?xt=urn:btih:2222222222222222222222222222222222222222&dn=GameB","infoHash":"2222222222222222222222222222222222222222","size":987654321,"seeders":5,"leechers":1,"indexer":"1337x"}]""",
    ) { ex ->
        lastQuery = ex.requestURI.query.orEmpty()
        lastApiKey = ex.requestHeaders.getFirst("X-Api-Key").orEmpty()
    }

    reply("/api/v1/system/status", """{"version":"1.0.0"}""") { ex ->
        lastApiKey = ex.requestHeaders.getFirst("X-Api-Key").orEmpty()
    }
    server.start()

    try {
        val client = TorznabClient(
            http = createHttpClient(),
            backendProvider = { backend },
            baseUrlProvider = { "http://127.0.0.1:${server.address.port}" },
            apiKeyProvider = { "secret-key" },
        )

        check(client.testConnection()) { "Jackett testConnection failed" }
        check(client.configuredIndexers() == listOf("1337x")) { "configuredIndexers mismatch" }

        val jackett = client.search("game a")
        check(jackett.size == 1) { "Jackett JSON returned ${jackett.size} items" }
        check(jackett[0].title == "Game A") { "Jackett title mismatch" }
        check(jackett[0].infoHash == "1111111111111111111111111111111111111111") { "Jackett hash mismatch" }
        check(jackett[0].sizeBytes == 123_456_789L && jackett[0].seeders == 12 && jackett[0].leechers == 3) {
            "Jackett attrs mismatch: ${jackett[0]}"
        }
        check(jackett[0].indexer == "1337x") { "Jackett indexer mismatch" }
        check("apikey=secret-key" in lastQuery && "query=game+a" in lastQuery && "Tracker" !in lastQuery) {
            "Jackett query mismatch (must not send empty Tracker[]): $lastQuery"
        }

        // XML fallback
        val xml = """<?xml version="1.0"?><rss><channel><item><title>Game C</title>
        <link>http://127.0.0.1:9117/dl/1337x/?path=abc</link><size>555</size>
        <torznab:attr name="magneturl" value="magnet:?xt=urn:btih:3333333333333333333333333333333333333333"/>
        <torznab:attr name="seeders" value="7"/></item></channel></rss>"""
        val xmlResults = client.parseTorznabXml(xml)
        check(xmlResults.size == 1 && xmlResults[0].infoHash == "3333333333333333333333333333333333333333") {
            "Torznab XML fallback failed"
        }

        backend = TorznabBackend.PROWLARR
        check(client.testConnection()) { "Prowlarr testConnection failed" }
        val prowlarr = client.search("game b")
        check(prowlarr.size == 1) { "Prowlarr JSON returned ${prowlarr.size} items" }
        check(prowlarr[0].title == "Game B" && prowlarr[0].sizeBytes == 987_654_321L && prowlarr[0].seeders == 5) {
            "Prowlarr parse mismatch: ${prowlarr[0]}"
        }
        check(lastApiKey == "secret-key" && "query=game+b" in lastQuery) { "Prowlarr auth/query mismatch" }

        println("Torznab smoke test passed (Jackett JSON + XML fallback + Prowlarr JSON)")
    } finally {
        server.stop(0)
    }
}
