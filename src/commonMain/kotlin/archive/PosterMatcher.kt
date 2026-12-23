package archive

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class SteamSearchResponse(val items: List<SteamItem> = emptyList())

@Serializable
private data class SteamItem(val id: Long, val name: String)

/** Shared title cleanup used for poster lookup and Jackett/Prowlarr name matching. */
object TitleNormalizer {
    fun clean(raw: String): String {
        var s = raw.lowercase()
        s = s.replace(Regex("""\([^)]*\)|\[[^\]]*\]"""), " ")
        s = s.replace(
            Regex(
                """\b(free download|torrent|repack|dodi|fitgirl|igg|pcgamestorrents|crack|pc game|""" +
                    """v\d[^\s]*|update|dlc|multilingual|english|rune|codex|tenoke|skidrow|elamigos|build)\b"""
            ),
            " ",
        )
        s = s.replace(Regex("[^a-z0-9]+"), " ").trim()
        return s.replace(Regex("""\s+"""), " ")
    }
}

/** Matches a game title to a vertical portrait image (Steam Store or previously scraped covers). */
class PosterMatcher(private val http: HttpClient) {
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = mutableMapOf<String, String?>()
    private val mutex = Mutex()

    /** Registers a known title -> poster mapping from any catalogue source. */
    suspend fun remember(title: String, posterUrl: String?) {
        if (posterUrl.isNullOrBlank()) return
        val key = normalize(title)
        if (key.length >= 3) {
            mutex.withLock { cache[key] = posterUrl }
        }
    }

    suspend fun findPoster(title: String): String? {
        val key = normalize(title)
        if (key.length < 3) return null
        mutex.withLock { cache[key] }?.let { return it }
        val poster = lookupSteam(key)
        mutex.withLock { cache[key] = poster }
        return poster
    }

    private suspend fun lookupSteam(normalized: String): String? = withContext(Dispatchers.Default) {
        runCatching {
            val text = http.get("https://store.steampowered.com/api/storesearch/") {
                parameter("term", normalized.take(60))
                parameter("l", "english")
                parameter("cc", "US")
            }.bodyAsText()
            val items = json.decodeFromString<SteamSearchResponse>(text).items
            val words = normalized.split(' ').filter { it.length > 1 }.toSet()
            val best = items.map { item ->
                val name = normalize(item.name)
                val overlap = words.count { it in name }.toDouble() / words.size.coerceAtLeast(1)
                val bonus = if (name.startsWith(normalized.take(12))) 0.25 else 0.0
                item to overlap + bonus
            }.filter { it.second >= 0.6 }.maxByOrNull { it.second }?.first
            best?.let {
                "https://shared.fastly.steamstatic.com/store_item_assets/steam/apps/${it.id}/library_600x900_2x.jpg"
            }
        }.getOrNull()
    }

    private fun normalize(raw: String): String = TitleNormalizer.clean(raw)
}
