package archive

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Holds UI state and coordinates scraping + TorBox API calls. */
enum class AppTab { CATALOGUE, JD_MONITOR }

/** Holds UI state and coordinates scraping + TorBox API calls + JDownloader. */
class ArchiveViewModel(
    private val scraper: FitGirlScraper,
    private val torbox: TorBoxClient,
    private val jd: JDownloaderClient,
) {
    var apiKey by mutableStateOf(loadApiKey())
        private set

    var searchText by mutableStateOf("")
    var activeQuery by mutableStateOf<String?>(null)
        private set

    var games by mutableStateOf<List<GameSummary>>(emptyList())
        private set
    var loadedPages by mutableStateOf(0)
        private set
    var totalPages by mutableStateOf(1)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadingMore by mutableStateOf(false)
        private set
    val hasMore: Boolean get() = loadedPages < totalPages
    var error by mutableStateOf<String?>(null)
        private set

    var selected by mutableStateOf<GameDetails?>(null)
        private set
    var detailLoading by mutableStateOf(false)
        private set
    var detailError by mutableStateOf<String?>(null)
        private set

    var cacheStates by mutableStateOf<Map<String, CacheState>>(emptyMap())
        private set
    var cacheError by mutableStateOf<String?>(null)
        private set
    var addResult by mutableStateOf<TorBoxAddResult?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    var onlyIfCached by mutableStateOf(false)
    var checkCardsCache by mutableStateOf(false)

    // Settings (persisted locally)
    var activeTab by mutableStateOf(AppTab.CATALOGUE)
    var jdBaseUrl by mutableStateOf(loadSetting("jdBaseUrl", JDownloaderClient.DEFAULT_BASE_URL))
    var jdDownloadDir by mutableStateOf(loadSetting("jdDownloadDir"))
    var installDir by mutableStateOf(loadSetting("installDir", "C:\\Games"))

    // TorBox file selection for the current game
    var addedTorrentId by mutableStateOf<Long?>(null)
        private set
    var torrentFiles by mutableStateOf<List<TorBoxFile>>(emptyList())
        private set
    var selectedFileIds by mutableStateOf<Set<Long>>(emptySet())
        private set
    var filesLoading by mutableStateOf(false)
        private set
    var fileMessage by mutableStateOf<String?>(null)
        private set

    // JDownloader status monitor
    var jdMonitoring by mutableStateOf(true)
    var jdReachable by mutableStateOf(false)
        private set
    var jdStatus by mutableStateOf<String?>(null)
        private set
    var jdActionMessage by mutableStateOf<String?>(null)
        private set
    var jdPackages by mutableStateOf<List<JdPackage>>(emptyList())
        private set
    var jdLinks by mutableStateOf<List<JdLink>>(emptyList())
        private set
    var jdBusy by mutableStateOf(false)
        private set

    // Windows silent install
    var installerPath by mutableStateOf("")
    var installerKind by mutableStateOf(InstallerKind.INNO_SETUP)
    var installBusy by mutableStateOf(false)
        private set
    var installResult by mutableStateOf<InstallResult?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loadJob: Job? = null
    private var detailJob: Job? = null
    private var jdPollJob: Job? = null
    private val hashesByUrl = mutableMapOf<String, String>()

    companion object {
        const val INITIAL_PAGES = 5
    }

    init {
        loadInitialPages(INITIAL_PAGES)
        startJdPolling()
    }

    fun updateJdBaseUrl(value: String) {
        jdBaseUrl = value
        saveSetting("jdBaseUrl", value.trim())
    }

    fun updateJdDownloadDir(value: String) {
        jdDownloadDir = value
        saveSetting("jdDownloadDir", value.trim())
    }

    fun updateInstallDir(value: String) {
        installDir = value
        saveSetting("installDir", value.trim())
    }

    private fun startJdPolling() {
        jdPollJob?.cancel()
        jdPollJob = scope.launch {
            while (isActive) {
                if (jdMonitoring) {
                    runCatching {
                        val links = jd.queryLinks()
                        val packages = jd.queryPackages()
                        jdLinks = links
                        jdPackages = packages
                        jdReachable = true
                        jdStatus = null
                    }.onFailure { e ->
                        jdReachable = false
                        jdStatus = friendlyError(e)
                        jdLinks = emptyList()
                        jdPackages = emptyList()
                    }
                }
                delay(2_500)
            }
        }
    }

    fun testJdConnection() {
        scope.launch {
            jdBusy = true
            val ok = jd.isReachable()
            jdReachable = ok
            jdActionMessage = if (ok) {
                "Connected to JDownloader at $jdBaseUrl"
            } else {
                "Cannot reach JDownloader at $jdBaseUrl — enable Settings > Advanced Settings > RemoteAPI: Deprecated API (default port 3128)"
            }
            jdBusy = false
        }
    }

    fun updateApiKey(value: String) {
        apiKey = value
        saveApiKey(value)
    }

    fun search() {
        activeQuery = searchText.trim().ifEmpty { null }
        loadInitialPages(1)
    }

    fun clearSearch() {
        searchText = ""
        activeQuery = null
        loadInitialPages(INITIAL_PAGES)
    }

    /** Loads page 1 immediately, then the remaining [pagesToLoad] pages in parallel. */
    fun loadInitialPages(pagesToLoad: Int = INITIAL_PAGES) {
        loadJob?.cancel()
        loadJob = scope.launch {
            loading = true
            loadingMore = false
            error = null
            games = emptyList()
            loadedPages = 0
            totalPages = 1
            try {
                val first = scraper.fetchPage(1, activeQuery)
                appendPage(first)
                val tail = (2..minOf(pagesToLoad, first.totalPages)).toList()
                if (tail.isNotEmpty()) {
                    val results = tail.map { page ->
                        async { runCatching { scraper.fetchPage(page, activeQuery) } }
                    }.awaitAll()
                    results.forEach { result -> result.getOrNull()?.let { appendPage(it) } }
                    val failed = results.count { it.isFailure }
                    if (failed > 0) error = "Failed to load $failed of ${tail.size} background pages"
                }
                if (checkCardsCache && apiKey.isNotBlank()) refreshCardCache(games)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                loading = false
            }
        }
    }

    /** Appends the next page when the user scrolls near the end of the grid. */
    fun loadNextPage() {
        if (loading || loadingMore || !hasMore || loadJob?.isActive == true) return
        loadJob = scope.launch {
            loadingMore = true
            error = null
            try {
                val result = scraper.fetchPage(loadedPages + 1, activeQuery)
                appendPage(result)
                if (checkCardsCache && apiKey.isNotBlank()) refreshCardCache(result.games)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = friendlyError(e)
            } finally {
                loadingMore = false
            }
        }
    }

    private fun appendPage(result: PageResult) {
        val known = games.mapTo(HashSet()) { it.url }
        games = games + result.games.filter { known.add(it.url) }
        loadedPages = maxOf(loadedPages, result.currentPage)
        totalPages = result.totalPages
    }

    fun toggleCardCacheCheck(enabled: Boolean) {
        checkCardsCache = enabled
        if (enabled && apiKey.isNotBlank()) {
            scope.launch { refreshCardCache(games) }
        }
    }

    fun openGame(game: GameSummary) {
        detailJob?.cancel()
        selected = null
        addResult = null
        detailError = null
        addedTorrentId = null
        torrentFiles = emptyList()
        selectedFileIds = emptySet()
        fileMessage = null
        detailLoading = true
        activeTab = AppTab.CATALOGUE
        detailJob = scope.launch {
            try {
                val details = scraper.fetchGame(game.url)
                details.infoHash?.let { hashesByUrl[details.url] = it }
                selected = details
                if (details.infoHash != null && apiKey.isNotBlank()) {
                    checkHashes(listOf(details.infoHash!!))
                    if (cacheStateFor(details) == CacheState.CACHED) loadFilesForSelected()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detailError = friendlyError(e)
            } finally {
                detailLoading = false
            }
        }
    }

    fun goBack() {
        detailJob?.cancel()
        selected = null
        detailError = null
        addResult = null
        addedTorrentId = null
        torrentFiles = emptyList()
        selectedFileIds = emptySet()
        fileMessage = null
        jdActionMessage = null
        installResult = null
        installerPath = ""
    }

    fun refreshCacheStatus() {
        val hash = selected?.infoHash ?: return
        scope.launch { checkHashes(listOf(hash), force = true) }
    }

    fun addSelectedToTorBox() {
        val details = selected ?: return
        val magnet = details.primaryMagnet
        if (magnet == null) {
            addResult = TorBoxAddResult(false, "No magnet link found on this repack page")
            return
        }
        busy = true
        addResult = null
        scope.launch {
            try {
                val result = torbox.addMagnet(
                    magnet = magnet.url,
                    name = details.title,
                    onlyIfCached = onlyIfCached,
                )
                addResult = result
                if (result.success) {
                    val hash = result.hash ?: magnet.hash
                    hashesByUrl[details.url] = hash
                    addedTorrentId = result.torrentId
                    checkHashes(listOf(hash), force = true)
                    if (result.torrentId != null) loadFilesForSelected()
                }
            } catch (e: Exception) {
                addResult = TorBoxAddResult(false, friendlyError(e))
            } finally {
                busy = false
            }
        }
    }

    fun loadFilesForSelected() {
        val details = selected ?: return
        filesLoading = true
        fileMessage = null
        scope.launch {
            try {
                val torrentId = addedTorrentId
                val files = when {
                    torrentId != null -> torbox.getTorrentFiles(torrentId)
                    details.infoHash != null && cacheStateFor(details) == CacheState.CACHED ->
                        torbox.getCachedFiles(details.infoHash!!)
                    else -> emptyList()
                }
                torrentFiles = files
                selectedFileIds = files.map { it.id }.toSet()
                fileMessage = if (files.isEmpty()) {
                    "File list not available yet — add the torrent to TorBox first, then reload."
                } else {
                    "${files.size} files available (${formatBytes(files.sumOf { it.size })} total)"
                }
            } catch (e: Exception) {
                fileMessage = friendlyError(e)
            } finally {
                filesLoading = false
            }
        }
    }

    fun toggleFile(id: Long) {
        selectedFileIds = if (id in selectedFileIds) selectedFileIds - id else selectedFileIds + id
    }

    fun selectAllFiles() {
        selectedFileIds = torrentFiles.map { it.id }.toSet()
    }

    fun clearFileSelection() {
        selectedFileIds = emptySet()
    }

    fun sendSelectedToJd() {
        val details = selected ?: return
        val torrentId = addedTorrentId
        when {
            torrentId == null -> {
                jdActionMessage = "Add the torrent to TorBox first to get a torrent ID."
                return
            }
            apiKey.isBlank() -> {
                jdActionMessage = "Set your TorBox API key first."
                return
            }
            selectedFileIds.isEmpty() -> {
                jdActionMessage = "Select at least one file to send."
                return
            }
        }
        val chosen = torrentFiles.filter { it.id in selectedFileIds }
        jdBusy = true
        jdActionMessage = null
        scope.launch {
            try {
                val links = chosen.map { torbox.downloadLink(torrentId, it.id) }
                jd.addLinks(links, packageName = details.title, destinationFolder = jdDownloadDir)
                jdActionMessage = "Sent ${links.size} selected file(s) to JDownloader" +
                    if (jdDownloadDir.isNotBlank()) " ($jdDownloadDir)" else ""
                jdReachable = true
            } catch (e: Exception) {
                jdActionMessage = "JDownloader error: ${friendlyError(e)} — enable RemoteAPI: Deprecated API (port 3128)."
            } finally {
                jdBusy = false
            }
        }
    }

    fun startSilentInstall() {
        if (installerPath.isBlank()) {
            installResult = InstallResult(false, "Choose the repack setup.exe first")
            return
        }
        installBusy = true
        installResult = null
        scope.launch(Dispatchers.IO) {
            installResult = runSilentInstall(installerPath, installDir, installerKind)
            installBusy = false
        }
    }

    fun cacheStateFor(game: GameSummary): CacheState {
        val hash = hashesByUrl[game.url] ?: return CacheState.UNKNOWN
        return cacheStates[hash] ?: CacheState.UNKNOWN
    }

    fun cacheStateFor(details: GameDetails): CacheState {
        val hash = details.infoHash ?: return CacheState.UNKNOWN
        return cacheStates[hash] ?: CacheState.UNKNOWN
    }

    private suspend fun checkHashes(hashes: Collection<String>, force: Boolean = false) {
        val requested = hashes.map { it.lowercase() }.distinct().filter { it.isNotEmpty() }
        val unique = if (force) requested else requested.filter { cacheStates[it] == null }
        if (unique.isEmpty()) return
        if (apiKey.isBlank()) {
            cacheError = null
            cacheStates = cacheStates + unique.associateWith { CacheState.NO_KEY }
            return
        }
        cacheError = null
        cacheStates = cacheStates + unique.associateWith { CacheState.CHECKING }
        try {
            val cached = torbox.checkCached(unique)
            cacheStates = cacheStates + unique.associateWith { hash ->
                if (cached[hash] == true) CacheState.CACHED else CacheState.NOT_CACHED
            }
        } catch (e: Exception) {
            cacheError = friendlyError(e)
            cacheStates = cacheStates + unique.associateWith { CacheState.ERROR }
        }
    }

    /** Opt-in: resolve magnet hashes for the current page so cache badges can be shown in the grid. */
    private suspend fun refreshCardCache(list: List<GameSummary>) {
        val missing = list.filter { !hashesByUrl.containsKey(it.url) }.take(24)
        if (missing.isNotEmpty()) {
            val limiter = Semaphore(4)
            coroutineScope {
                missing.forEach { game ->
                    launch {
                        limiter.withPermit {
                            runCatching { scraper.fetchGame(game.url).infoHash }
                                .getOrNull()
                                ?.let { hashesByUrl[game.url] = it }
                        }
                    }
                }
            }
        }
        checkHashes(list.mapNotNull { hashesByUrl[it.url] })
    }

    private fun friendlyError(e: Throwable): String =
        e.message?.take(300) ?: e::class.simpleName ?: "Something went wrong"
}
