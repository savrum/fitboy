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
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Queries a local Jackett (JSON API /api/v2.0) or Prowlarr (/api/v1/search) instance.
 * Results supply magnet links (or .torrent proxy URLs) that flow into TorBox + JD.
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

    /** Last request/response summary for troubleshooting (API key masked). */
    var lastDiagnostic: String? = null
        private set

    suspend fun search(query: String): List<TorrentResult> = withContext(Dispatchers.Default) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val key = apiKeyProvider().trim()
        val base = base()
        val isJackett = backendProvider() == TorznabBackend.JACKETT
        val path = if (isJackett) "/api/v2.0/indexers/all/results" else "/api/v1/search"
        val url = "$base$path"
        lastDiagnostic = "${backendProvider().name} GET $url"

        val text = try {
            http.get(url) {
                if (isJackett) {
                    parameter("apikey", key)
                    parameter("query", q)
                } else {
                    if (key.isNotEmpty()) header("X-Api-Key", key)
                    parameter("query", q)
                }
            }.bodyAsText()
        } catch (e: ClientRequestException) {
            val body = runCatching { e.response.bodyAsText() }.getOrDefault("").take(300)
            val hint = if (e.response.status.value == 404) {
                " — check backend type, URL, and enable Deprecated API for Prowlarr"
            } else ""
            lastDiagnostic = "HTTP ${e.response.status.value}: $body"
            throw JdApiException("Indexer HTTP ${e.response.status.value}: $body$hint")
        } catch (e: Exception) {
            lastDiagnostic = "Connection error: ${e.message}"
            throw e
        }

        val results = if (isJackett) parseJackettJson(text) else parseProwlarrJson(text)
        val indexerNotes = if (isJackett && results.isEmpty()) jackettIndexerNotes(text) else ""
        lastDiagnostic = "${backendProvider().name} → ${results.size} result(s) for '$q'$indexerNotes"
        results
    }

    /** Extracts Jackett's per-indexer status/error messages for troubleshooting empty searches. */
    private fun jackettIndexerNotes(text: String): String {
        val obj = json.parseToJsonElement(text) as? JsonObject ?: return ""
        val arr = obj["Indexers"] as? JsonArray ?: return ""
        val notes = arr.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            val name = o["Name"]?.jsonPrimitive?.content ?: o["ID"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val status = o["Status"]?.jsonPrimitive?.content.orEmpty()
            val error = o["Error"]?.jsonPrimitive?.content?.take(90).orEmpty()
            if (status.equals("Error", ignoreCase = true) || error.isNotEmpty()) {
                "$name: $error".take(120)
            } else null
        }
        return if (notes.isEmpty()) "" else " | " + notes.take(3).joinToString("; ")
    }

    suspend fun fetchTorrentBytes(url: String): ByteArray = withContext(Dispatchers.Default) {
        http.get(url).bodyAsBytes()
    }

    suspend fun testConnection(): Boolean = withContext(Dispatchers.Default) {
        val key = apiKeyProvider().trim()
        val base = base()
        try {
            if (backendProvider() == TorznabBackend.JACKETT) {
                val text = http.get("$base/api/v2.0/indexers") {
                    parameter("apikey", key)
                }.bodyAsText()
                checkError(text)
                json.parseToJsonElement(text) is JsonArray
            } else {
                val text = http.get("$base/api/v1/system/status") {
                    if (key.isNotEmpty()) header("X-Api-Key", key)
                }.bodyAsText()
                checkError(text)
                text.trim().startsWith("{")
            }
        } catch (e: Exception) {
            lastDiagnostic = "Test failed: ${e.message}"
            false
        }
    }

    /** Returns names of enabled/configured Jackett indexers (diagnostics). */
    suspend fun configuredIndexers(): List<String> = withContext(Dispatchers.Default) {
        if (backendProvider() != TorznabBackend.JACKETT) return@withContext emptyList()
        runCatching {
            val text = http.get("${base()}/api/v2.0/indexers") {
                parameter("apikey", apiKeyProvider().trim())
            }.bodyAsText()
            val array = json.parseToJsonElement(text) as? JsonArray ?: return@runCatching emptyList()
            array.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val configured = obj["configured"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: true
                if (configured) (obj["title"]?.jsonPrimitive?.content ?: obj["id"]?.jsonPrimitive?.content) else null
            }
        }.getOrDefault(emptyList())
    }

    private fun checkError(text: String) {
        if (text.isBlank()) return
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return
        if (element is JsonObject && element.containsKey("src") && element.containsKey("type")) {
            val type = element["type"]?.jsonPrimitive?.content
            val data = element["data"]?.let { if (it is JsonObject) it.toString() else it.jsonPrimitive.content }
            throw JdApiException("Indexer API error (${type ?: "UNKNOWN"}): ${data ?: "no details"}", type)
        }
    }

    @Serializable
    private data class JackettResponse(val Results: List<JackettItem> = emptyList())

    @Serializable
    private data class JackettItem(
        val Title: String? = null,
        val Tracker: String? = null,
        val TrackerId: String? = null,
        val Size: Long? = null,
        val Seeders: Int? = null,
        val Peers: Int? = null,
        val MagnetUri: String? = null,
        val Link: String? = null,
        @SerialName("InfoHash") val InfoHashValue: String? = null,
    )

    private fun parseJackettJson(text: String): List<TorrentResult> {
        if (text.isBlank()) return emptyList()
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return emptyList()
        val items = when (element) {
            is JsonObject -> runCatching { json.decodeFromJsonElement<JackettResponse>(element) }
                .getOrNull()?.Results ?: emptyList()
            is JsonArray -> element.mapNotNull { runCatching { json.decodeFromJsonElement<JackettItem>(it) }.getOrNull() }
            else -> emptyList()
        }
        return items.mapNotNull { item ->
            val title = item.Title?.trim().orEmpty()
            if (title.isEmpty()) return@mapNotNull null
            val magnet = item.MagnetUri?.trim()?.takeIf { it.startsWith("magnet:", ignoreCase = true) }
                ?: item.Link?.trim()?.takeIf { it.startsWith("magnet:", ignoreCase = true) }
                ?: item.InfoHashValue?.lowercase()?.let { "magnet:?xt=urn:btih:$it" }
                ?: ""
            val hash = item.InfoHashValue?.lowercase()
                ?: MAGNET_HASH.find(magnet)?.groupValues?.get(1)?.lowercase()
            TorrentResult(
                title = title,
                magnetUrl = magnet,
                infoHash = hash,
                sizeBytes = item.Size ?: 0,
                seeders = item.Seeders,
                leechers = item.Peers?.let { peers -> maxOf(0, peers - (item.Seeders ?: 0)) },
                indexer = item.Tracker ?: item.TrackerId,
                downloadUrl = item.Link?.takeIf { !it.startsWith("magnet:", ignoreCase = true) },
            )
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
        }.filter { it.magnetUrl.startsWith("magnet:", ignoreCase = true) || !it.downloadUrl.isNullOrBlank() }
    }

    /** Fallback Torznab XML parser (used if a proxy exposes RSS/XML instead of JSON). */
    fun parseTorznabXml(xml: String): List<TorrentResult> {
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
