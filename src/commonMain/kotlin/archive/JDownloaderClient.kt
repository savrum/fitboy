package archive

import io.ktor.client.HttpClient
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class JdApiException(message: String, val errorType: String? = null) : Exception(message)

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
        private const val LINKS_PER_CALL = 15
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    private fun base(): String = baseUrlProvider().trim().trimEnd('/').ifEmpty { DEFAULT_BASE_URL }

    /** Performs a GET, translating JD's structured error responses into readable exceptions. */
    private suspend fun jdGet(path: String, vararg params: Pair<String, String>): String {
        val url = base() + path
        try {
            val text = http.get(url) {
                params.forEach { (key, value) -> parameter(key, value) }
            }.bodyAsText()
            checkError(text)
            return text
        } catch (e: ClientRequestException) {
            val body = runCatching { e.response.bodyAsText() }.getOrDefault("")
            checkError(body)
            val hint = when (e.response.status) {
                HttpStatusCode.NotFound -> "Deprecated API is likely disabled in JD2 (Settings > Advanced Settings > RemoteAPI)"
                HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden -> "JD2 rejected the request (check RemoteAPI settings)"
                else -> ""
            }
            throw JdApiException("JDownloader HTTP ${e.response.status.value}: ${body.take(250)}${if (hint.isNotEmpty()) " — $hint" else ""}")
        }
    }

    private fun checkError(text: String) {
        if (text.isBlank()) return
        val element = runCatching { json.parseToJsonElement(text) }.getOrNull() ?: return
        if (element is JsonObject && element.containsKey("src") && element.containsKey("type")) {
            val type = element["type"]?.jsonPrimitive?.content
            val data = element["data"]?.let { if (it is JsonObject) it.toString() else it.jsonPrimitive.content }
            throw JdApiException("JDownloader API error (${type ?: "UNKNOWN"}): ${data ?: "no details"}", type)
        }
    }

    suspend fun isReachable(): Boolean = withContext(Dispatchers.Default) {
        runCatching {
            val text = jdGet("/downloadsV2/queryPackages", "queryParams" to """{"startAt":0,"maxResults":1}""")
            text.isNotBlank() && !text.trim().equals("null", ignoreCase = true)
        }.getOrDefault(false)
    }

    /** Adds links to JD's LinkGrabber in small batches; returns the number of links sent. */
    suspend fun addLinks(
        links: List<String>,
        packageName: String,
        destinationFolder: String? = null,
        autostart: Boolean = true,
    ): Int = withContext(Dispatchers.Default) {
        val batches = links.chunked(LINKS_PER_CALL)
        batches.forEachIndexed { index, batch ->
            val query = buildJsonObject {
                put("links", batch.joinToString("\n"))
                put("packageName", if (batches.size > 1) "$packageName (${index + 1}/${batches.size})" else packageName)
                put("autostart", autostart)
                if (!destinationFolder.isNullOrBlank()) {
                    put("destinationFolder", destinationFolder)
                    // Without this, JD's Packagizer rules override destinationFolder or reject it.
                    put("overwritePackagizerRules", true)
                }
            }.toString()
            jdGet("/linkgrabberv2/addLinks", "query" to query)
        }
        links.size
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
        parseList<JdLink>(jdGet("/downloadsV2/queryLinks", "queryParams" to query))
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
        parseList<JdPackage>(jdGet("/downloadsV2/queryPackages", "queryParams" to query))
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
