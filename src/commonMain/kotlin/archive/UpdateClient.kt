package archive

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Checks savrum/fitboy's GitHub releases for an OTA update matching this OS. */
class UpdateClient(private val http: HttpClient) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun latestUpdate(): UpdateInfo? = withContext(Dispatchers.Default) {
        val text = http.get("https://api.github.com/repos/savrum/fitboy/releases/latest").bodyAsText()
        val release = json.decodeFromString<GitHubRelease>(text)
        val version = release.tag_name.removePrefix("v")
        if (!isNewer(version, APP_VERSION)) return@withContext null
        val asset = release.assets.firstOrNull { it.name == updateAssetName() }
            ?: return@withContext null
        UpdateInfo(version, release.html_url, asset.name, asset.browser_download_url, asset.size)
    }

    private fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrNull(i) ?: 0
            val y = b.getOrNull(i) ?: 0
            if (x != y) return x > y
        }
        return false
    }
}
