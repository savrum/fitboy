package archive

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.parser.Parser
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Queries a local Jackett (Torznab XML) or Prowlarr (JSON search API) instance.
 * Results supply magnet links that flow into TorBox's cache check + add + JD selection.
 */
class TorznabClient(
    private val http: HttpClient,
    private val backendProvider: () -> TorznabBackend,
    private val baseUrlProvider: () -> String,
    private val apiKeyProvider: () -> String,
) {
    companion object {
        const val JACKETT_DEFAULT = "http://127.0.0.1:9117"
        const val PROWLARR_DEFAULT = "http://127.0.0.1:9696"
        private val MAGNET_HASH = Regex("(?i)btih:([0-9a-f]{40})")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    private fun base(): String = baseUrlProvider().trim().trimEnd('/').ifEmpty {
        if (backendProvider() == TorznabBackend.JACKETT) JACKETT_DEFAULT else PROWLARR_DEFAULT
    }

    suspend fun search(query: String): List<TorrentResult> = withContext(Dispatchers.Default) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val text = request(q)
        when (backendProvider()) {
            TorznabBackend.PROWLARR -> parseProwlarrJson(text)
            TorznabBackend.JACKETT -> parseTorznabXml(text)
        }
    }

    suspend fun fetchTorrentBytes(url: String): ByteArray = withContext(Dispatchers.Default) {
        http.get(url).bodyAsBytes()
    }

    suspend fun testConnection(): Boolean = withContext(Dispatchers.Default) {
        runCatching { request("test-connection-check") }.isSuccess
    }

    private suspend fun request(query: String): String {
        val key = apiKeyProvider().trim()
        val base = base()
        return try {
            when (backendProvider()) {
                TorznabBackend.PROWLARR -> {
                    http.get("$base/api/v1/search") {
                        if (key.isNotEmpty()) header("X-Api-Key", key)
                        parameter("query", query)
                    }.bodyAsText()
                }
                TorznabBackend.JACKETT -> {
                    // "all" is Jackett's built-in aggregate indexer over every configured tracker.
                    http.get("$base/api/v2.0/Indexers/all/Search") {
                        parameter("apikey", key)
                        parameter("q", query)
                    }.bodyAsText()
                }
            }
        } catch (e: ClientRequestException) {
            val body = runCatching { e.response.bodyAsText() }.getOrDefault("")
            val hint = if (e.response.status.value == 404) {
                " — check backend type, URL and API key"
            } else ""
            throw JdApiException("Indexer HTTP ${e.response.status.value}: ${body.take(250)}$hint")
        }
    }

    private fun parseProwlarrJson(text: String): List<TorrentResult> {
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val title = obj["title"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val magnet = obj["magnetUrl"]?.jsonPrimitive?.content.orEmpty()
            val hash = obj["infoHash"]?.jsonPrimitive?.content?.lowercase()
                ?: MAGNET_HASH.find(magnet)?.groupValues?.get(1)?.lowercase()
            TorrentResult(
                title = title,
                magnetUrl = magnet.ifBlank { obj["downloadUrl"]?.jsonPrimitive?.content.orEmpty() },
                infoHash = hash,
                sizeBytes = obj["size"]?.jsonPrimitive?.longOrNull ?: 0,
                seeders = obj["seeders"]?.jsonPrimitive?.content?.toIntOrNull(),
                leechers = obj["leechers"]?.jsonPrimitive?.content?.toIntOrNull(),
                indexer = obj["indexer"]?.jsonPrimitive?.content,
                downloadUrl = obj["downloadUrl"]?.jsonPrimitive?.content,
            )
        }.filter { it.magnetUrl.startsWith("magnet:", ignoreCase = true) }
    }

    /** Returns names of enabled/configured Jackett indexers (diagnostics). */
    suspend fun configuredIndexers(): List<String> = withContext(Dispatchers.Default) {
        if (backendProvider() != TorznabBackend.JACKETT) return@withContext emptyList()
        runCatching {
            val text = http.get("${base()}/api/v2.0/Indexers") {
                parameter("apikey", apiKeyProvider().trim())
            }.bodyAsText()
            val element = json.parseToJsonElement(text)
            val array = element as? JsonArray ?: return@runCatching emptyList()
            array.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val configured = obj["configured"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: true
                if (configured) (obj["title"]?.jsonPrimitive?.content ?: obj["id"]?.jsonPrimitive?.content) else null
            }
        }.getOrDefault(emptyList())
    }

    private fun parseTorznabXml(xml: String): List<TorrentResult> {
        if (xml.isBlank()) return emptyList()
        val doc = Ksoup.parse(xml, Parser.xmlParser(), "")
        return doc.select("item").mapNotNull { item ->
            val title = item.selectFirst("title")?.text()?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            val attrs = item.select("[name][value]").associate {
                it.attr("name").lowercase() to it.attr("value").trim()
            }
            val link = item.selectFirst("link")?.text()?.trim().orEmpty()
            val magnetAttr = attrs["magneturl"]?.takeIf { it.startsWith("magnet:", ignoreCase = true) }
            val hash = attrs["infohash"]?.lowercase()
                ?: MAGNET_HASH.find(magnetAttr ?: link)?.groupValues?.get(1)?.lowercase()
            val magnet = magnetAttr
                ?: link.takeIf { it.startsWith("magnet:", ignoreCase = true) }
                ?: hash?.let { "magnet:?xt=urn:btih:$it" }
                ?: ""
            val size = attrs["size"]?.toLongOrNull()
                ?: item.selectFirst("size")?.text()?.trim()?.toLongOrNull() ?: 0L
            val seeders = attrs["seeders"]?.toIntOrNull()
            val leechers = attrs["leechers"]?.toIntOrNull()
                ?: attrs["peers"]?.toIntOrNull()?.let { peers -> maxOf(0, peers - (seeders ?: 0)) }
            TorrentResult(
                title = title,
                magnetUrl = magnet,
                infoHash = hash,
                sizeBytes = size,
                seeders = seeders,
                leechers = leechers,
                indexer = item.selectFirst("jackettindexer")?.text()?.trim(),
                downloadUrl = link.takeIf { it.isNotEmpty() && !it.startsWith("magnet:", ignoreCase = true) },
            )
        }
    }
}
