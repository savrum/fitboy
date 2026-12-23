package archive

import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Minimal TorBox v1 API client for cache checks and magnet adds. */
class TorBoxClient(
    private val http: HttpClient,
    private val apiKeyProvider: () -> String,
) {
    companion object {
        private const val BASE = "https://api.torbox.app/v1/api/torrents"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    /**
     * Returns a map of lowercase info-hash -> cached flag for the hashes TorBox knows as cached.
     * Uses GET /torrents/checkcached with format=object (only cached items are returned).
     */
    suspend fun checkCached(hashes: List<String>): Map<String, Boolean> = withContext(Dispatchers.Default) {
        val key = apiKeyProvider().trim()
        val unique = hashes.map { it.lowercase() }.distinct().filter { it.isNotEmpty() }
        if (key.isEmpty() || unique.isEmpty()) return@withContext emptyMap()

        val result = LinkedHashMap<String, Boolean>()
        unique.chunked(100).forEach { chunk ->
            val text = http.get("$BASE/checkcached") {
                bearerAuth(key)
                parameter("hash", chunk.joinToString(","))
                parameter("format", "object")
                parameter("list_files", "false")
            }.bodyAsText()
            val env = parseEnvelope<JsonElement>(text)
            if (!env.success) throw IllegalStateException(env.detail ?: env.error ?: "TorBox cache check failed")
            val data = env.data
            when {
                data == null || data is JsonNull -> Unit
                data is JsonObject -> chunk.forEach { hash ->
                    result[hash] = isCachedValue(data[hash])
                }
                data is JsonArray -> {
                    data.forEach { item ->
                        val obj = item as? JsonObject ?: return@forEach
                        val hash = obj["hash"]?.jsonPrimitive?.content?.lowercase() ?: return@forEach
                        result[hash] = isCachedValue(item)
                    }
                }
            }
        }
        result
    }

    /** Adds a magnet via POST /torrents/createtorrent (multipart/form-data). */
    suspend fun addMagnet(
        magnet: String,
        name: String? = null,
        onlyIfCached: Boolean = false,
    ): TorBoxAddResult = withContext(Dispatchers.Default) {
        val key = apiKeyProvider().trim()
        if (key.isEmpty()) {
            return@withContext TorBoxAddResult(false, "Set your TorBox API key first")
        }
        val text = http.post("$BASE/createtorrent") {
            bearerAuth(key)
            setBody(MultiPartFormDataContent(formData {
                append("magnet", magnet)
                if (!name.isNullOrBlank()) append("name", name)
                append("add_only_if_cached", onlyIfCached.toString())
            }))
        }.bodyAsText()

        val env = parseEnvelope<TorBoxAddData>(text)
        if (!env.success) {
            val message = when (env.error) {
                "DOWNLOAD_NOT_CACHED" -> "Not cached on TorBox (add_only_if_cached was set)"
                "UNAUTHORIZED", "INVALID_TOKEN" -> "Invalid TorBox API key"
                "ACTIVE_LIMIT" -> "TorBox has no free active download slots"
                else -> env.detail ?: env.error ?: "TorBox rejected the magnet"
            }
            return@withContext TorBoxAddResult(false, message, errorCode = env.error)
        }
        val added = env.data
        TorBoxAddResult(
            success = true,
            detail = when {
                onlyIfCached -> "Added cached torrent to TorBox"
                added?.torrent_id != null -> "Added to TorBox — download started"
                else -> "Added to TorBox — checking torrent"
            },
            torrentId = added?.torrent_id,
            hash = added?.hash,
        )
    }

    /** Adds a .torrent file (used when a torrent indexer only supplies a .torrent URL). */
    suspend fun addTorrentBytes(bytes: ByteArray, name: String? = null): TorBoxAddResult = withContext(Dispatchers.Default) {
        val key = apiKeyProvider().trim()
        if (key.isEmpty()) return@withContext TorBoxAddResult(false, "Set your TorBox API key first")
        val filename = (name?.replace(Regex("[^A-Za-z0-9._ -]"), "_") ?: "upload").take(80) + ".torrent"
        val text = http.post("$BASE/createtorrent") {
            bearerAuth(key)
            setBody(MultiPartFormDataContent(formData {
                append(
                    "file",
                    bytes,
                    io.ktor.http.headers { append(io.ktor.http.HttpHeaders.ContentDisposition, "filename=\"$filename\"") },
                )
                if (!name.isNullOrBlank()) append("name", name)
            }))
        }.bodyAsText()
        val env = parseEnvelope<TorBoxAddData>(text)
        if (!env.success) {
            return@withContext TorBoxAddResult(false, env.detail ?: env.error ?: "TorBox rejected the torrent", errorCode = env.error)
        }
        TorBoxAddResult(
            success = true,
            detail = "Added .torrent to TorBox",
            torrentId = env.data?.torrent_id,
            hash = env.data?.hash,
        )
    }

    /** File list for a cached torrent, from checkcached with list_files=true. */
    suspend fun getCachedFiles(hash: String): List<TorBoxFile> = withContext(Dispatchers.Default) {
        val key = apiKeyProvider().trim()
        if (key.isEmpty()) return@withContext emptyList()
        val text = http.get("$BASE/checkcached") {
            bearerAuth(key)
            parameter("hash", hash.lowercase())
            parameter("format", "object")
            parameter("list_files", "true")
        }.bodyAsText()
        val env = parseEnvelope<JsonElement>(text)
        val data = env.data as? JsonObject ?: return@withContext emptyList()
        val entry = data[hash.lowercase()] as? JsonObject ?: return@withContext emptyList()
        parseFiles(entry["files"])
    }

    /** File list for a torrent already added to the account, from mylist?id=... */
    suspend fun getTorrentFiles(torrentId: Long): List<TorBoxFile> = withContext(Dispatchers.Default) {
        val key = apiKeyProvider().trim()
        if (key.isEmpty()) return@withContext emptyList()
        val text = http.get("$BASE/mylist") {
            bearerAuth(key)
            parameter("id", torrentId.toString())
            parameter("bypass_cache", "true")
        }.bodyAsText()
        val env = parseEnvelope<JsonElement>(text)
        if (!env.success) throw IllegalStateException(env.detail ?: env.error ?: "TorBox list failed")
        val obj = env.data as? JsonObject ?: return@withContext emptyList()
        parseFiles(obj["files"])
    }

    /** Permalink for a single selected file (embeds the API key — treat as secret). */
    fun downloadLink(torrentId: Long, fileId: Long): String =
        "$BASE/requestdl?token=${apiKeyProvider().trim()}&torrent_id=$torrentId&file_id=$fileId&redirect=true&append_name=true"

    private fun parseFiles(element: JsonElement?): List<TorBoxFile> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0
            TorBoxFile(id, name, size, obj["short_name"]?.jsonPrimitive?.content)
        }
    }

    private inline fun <reified T> parseEnvelope(text: String): TorBoxEnvelope<T> =
        json.decodeFromString<TorBoxEnvelope<T>>(text)

    private fun isCachedValue(element: JsonElement?): Boolean = when (element) {
        null, is JsonNull -> false
        is JsonObject -> element["cached"]?.jsonPrimitive?.booleanOrNull ?: true
        is JsonPrimitive -> element.booleanOrNull ?: true
        else -> false
    }
}
