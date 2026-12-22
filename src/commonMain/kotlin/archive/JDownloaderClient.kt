package archive

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Talks to a local JDownloader 2 instance through its offline "Deprecated API"
 * (enable Settings > Advanced Settings > RemoteAPI: Deprecated API; default port 3128).
 */
class JDownloaderClient(
    private val http: HttpClient,
    private val baseUrlProvider: () -> String,
) {
    companion object {
        const val DEFAULT_BASE_URL = "http://127.0.0.1:3128"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    private fun base(): String = baseUrlProvider().trim().trimEnd('/').ifEmpty { DEFAULT_BASE_URL }

    suspend fun isReachable(): Boolean = withContext(Dispatchers.Default) {
        runCatching {
            val text = http.get("${base()}/downloadsV2/queryPackages") {
                parameter("queryParams", """{"startAt":0,"maxResults":1}""")
            }.bodyAsText()
            text.isNotBlank() && !text.trim().equals("null", ignoreCase = true)
        }.getOrDefault(false)
    }

    /** Adds links to JD's LinkGrabber and optionally autostarts them. */
    suspend fun addLinks(
        links: List<String>,
        packageName: String,
        destinationFolder: String? = null,
        autostart: Boolean = true,
    ): String = withContext(Dispatchers.Default) {
        val query = buildJsonObject {
            put("links", links.joinToString("\n"))
            put("packageName", packageName)
            put("autostart", autostart)
            if (!destinationFolder.isNullOrBlank()) put("destinationFolder", destinationFolder)
        }.toString()
        http.get("${base()}/linkgrabberv2/addLinks") {
            parameter("query", query)
        }.bodyAsText()
    }

    suspend fun queryLinks(limit: Int = 200): List<JdLink> = withContext(Dispatchers.Default) {
        val query = buildJsonObject {
            put("startAt", 0)
            put("maxResults", limit)
            put("bytesLoaded", true)
            put("bytesTotal", true)
            put("speed", true)
            put("eta", true)
            put("status", true)
            put("finished", true)
            put("running", true)
            put("skipped", true)
            put("host", true)
            put("extractionStatus", true)
        }.toString()
        val text = http.get("${base()}/downloadsV2/queryLinks") {
            parameter("queryParams", query)
        }.bodyAsText()
        parseList<JdLink>(text)
    }

    suspend fun queryPackages(limit: Int = 100): List<JdPackage> = withContext(Dispatchers.Default) {
        val query = buildJsonObject {
            put("startAt", 0)
            put("maxResults", limit)
            put("bytesLoaded", true)
            put("bytesTotal", true)
            put("speed", true)
            put("eta", true)
            put("status", true)
            put("finished", true)
            put("running", true)
            put("childCount", true)
            put("saveTo", true)
        }.toString()
        val text = http.get("${base()}/downloadsV2/queryPackages") {
            parameter("queryParams", query)
        }.bodyAsText()
        parseList<JdPackage>(text)
    }

    private inline fun <reified T> parseList(text: String): List<T> {
        if (text.isBlank() || text.trim().equals("null", ignoreCase = true)) return emptyList()
        val parsed: JsonElement = json.parseToJsonElement(text)
        val array: JsonArray = when (parsed) {
            is JsonArray -> parsed
            is JsonObject -> (parsed["data"] as? JsonArray) ?: return emptyList()
            else -> return emptyList()
        }
        return array.mapNotNull { runCatching { json.decodeFromJsonElement<T>(it) }.getOrNull() }
    }
}
