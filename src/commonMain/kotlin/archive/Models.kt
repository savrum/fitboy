package archive

import kotlinx.serialization.Serializable

data class GameSummary(
    val title: String,
    val url: String,
    val imageUrl: String,
    val category: String? = null,
    val date: String? = null,
)

data class MagnetLink(
    val url: String,
    val hash: String,
    val source: String?,
)

data class GameDetails(
    val title: String,
    val url: String,
    val imageUrl: String?,
    val magnets: List<MagnetLink>,
    val info: Map<String, String>,
    val screenshots: List<String>,
) {
    val primaryMagnet: MagnetLink? get() = magnets.firstOrNull()
    val infoHash: String? get() = primaryMagnet?.hash
}

data class PageResult(
    val games: List<GameSummary>,
    val currentPage: Int,
    val totalPages: Int,
) {
    val hasNext: Boolean get() = currentPage < totalPages
    val hasPrev: Boolean get() = currentPage > 1
}

enum class CacheState { UNKNOWN, CHECKING, CACHED, NOT_CACHED, NO_KEY, ERROR }

data class TorBoxAddResult(
    val success: Boolean,
    val detail: String,
    val torrentId: Long? = null,
    val hash: String? = null,
    val errorCode: String? = null,
)

@Serializable
data class TorBoxEnvelope<T>(
    val success: Boolean = false,
    val error: String? = null,
    val detail: String? = null,
    val data: T? = null,
)

@Serializable
data class TorBoxAddData(
    val hash: String? = null,
    val torrent_id: Long? = null,
    val auth_id: String? = null,
)

@Serializable
data class TorBoxFile(
    val id: Long,
    val name: String,
    val size: Long = 0,
    val short_name: String? = null,
)

@Serializable
data class JdLink(
    val name: String? = null,
    val uuid: Long? = null,
    val packageUUID: Long? = null,
    val bytesLoaded: Long? = null,
    val bytesTotal: Long? = null,
    val speed: Double? = null,
    val eta: Long? = null,
    val status: String? = null,
    val finished: Boolean? = null,
    val running: Boolean? = null,
    val skipped: Boolean? = null,
    val host: String? = null,
    val extractionStatus: String? = null,
)

@Serializable
data class JdPackage(
    val name: String? = null,
    val uuid: Long? = null,
    val bytesLoaded: Long? = null,
    val bytesTotal: Long? = null,
    val speed: Double? = null,
    val eta: Long? = null,
    val status: String? = null,
    val finished: Boolean? = null,
    val running: Boolean? = null,
    val childCount: Int? = null,
    val saveTo: String? = null,
)

const val APP_VERSION = "1.0.6"

@Serializable
data class GitHubRelease(
    val tag_name: String = "",
    val html_url: String = "",
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
data class GitHubAsset(
    val name: String = "",
    val browser_download_url: String = "",
    val size: Long = 0,
)

data class UpdateInfo(
    val version: String,
    val releaseUrl: String,
    val assetName: String,
    val assetUrl: String,
    val sizeBytes: Long,
)

enum class Provider(val label: String, val baseUrl: String) {
    FITGIRL("FitGirl", FitGirlScraper.BASE_URL),
    IGGGAMES("IGGGames", "https://igg-games.com"),
    PCGAMESTORRENTS("PCGamesTorrents", "https://pcgamestorrents.com"),
    DODIREPACKS("Dodi Repacks", "https://dodi-repacks.site"),
    TORRENT_SEARCH("Torrent Search", ""),
}

enum class TorznabBackend { JACKETT, PROWLARR }

data class TorrentResult(
    val title: String,
    val magnetUrl: String,
    val infoHash: String?,
    val sizeBytes: Long = 0,
    val seeders: Int? = null,
    val leechers: Int? = null,
    val indexer: String? = null,
    val downloadUrl: String? = null,
) {
    val key: String get() = infoHash?.lowercase() ?: magnetUrl
}

enum class InstallerKind { INNO_SETUP, NSIS }

data class InstallResult(
    val success: Boolean,
    val message: String,
    val exitCode: Int? = null,
)

fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return "%.1f %s".format(value, units[index])
}
