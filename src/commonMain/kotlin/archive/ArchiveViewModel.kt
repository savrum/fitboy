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
enum class WorkspaceTabKind { GAME, JD_MONITOR }

data class WorkspaceTab(val id: String, val title: String, val kind: WorkspaceTabKind)

/** Holds UI state and coordinates scraping + TorBox API calls + JDownloader. */
class ArchiveViewModel(
    private val scrapers: Map<Provider, FitGirlScraper>,
    private val torbox: TorBoxClient,
    private val jd: JDownloaderClient,
    private val torznab: TorznabClient,
    private val posterMatcher: PosterMatcher,
    private val updateClient: UpdateClient,
) {
    companion object {
        const val INITIAL_PAGES = 5
        const val JD_TAB_ID = "__jd_monitor__"
    }

    private val defaultScraper: FitGirlScraper get() = scrapers.getValue(Provider.FITGIRL)
    private fun scraperFor(url: String): FitGirlScraper =
        scrapers.values.firstOrNull { url.startsWith(it.baseUrl, ignoreCase = true) } ?: defaultScraper
    private val activeScraper: FitGirlScraper get() = scrapers[activeProvider] ?: defaultScraper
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

    // Horizontal provider tabs + vertical right-side workspace tabs
    var activeProvider by mutableStateOf(Provider.FITGIRL)
        private set
    var workspaceTabs by mutableStateOf(
        listOf(WorkspaceTab(JD_TAB_ID, "JDownloader", WorkspaceTabKind.JD_MONITOR)),
    )
        private set
    var activeTabId by mutableStateOf<String?>(null)
        private set
    val activeWorkspaceTab: WorkspaceTab? get() = workspaceTabs.firstOrNull { it.id == activeTabId }
    var posterUrls by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    // Settings (persisted locally)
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

    // Torznab (Jackett / Prowlarr) torrent search
    var torznabBackend by mutableStateOf(
        runCatching { TorznabBackend.valueOf(loadSetting("torznabBackend", "JACKETT")) }
            .getOrDefault(TorznabBackend.JACKETT),
    )
    var torznabBaseUrl by mutableStateOf(loadSetting("torznabBaseUrl", TorznabClient.JACKETT_DEFAULT))
    var torznabApiKey by mutableStateOf(loadSetting("torznabApiKey"))
    var torrentQuery by mutableStateOf("")
    var torrentResults by mutableStateOf<List<TorrentResult>>(emptyList())
        private set
    var torrentSearching by mutableStateOf(false)
        private set
    var torrentError by mutableStateOf<String?>(null)
        private set
    var torrentStatus by mutableStateOf<String?>(null)
        private set
    var torrentDiagnostic by mutableStateOf<String?>(null)
        private set
    var searchCacheStates by mutableStateOf<Map<String, CacheState>>(emptyMap())
        private set
    var searchTorrentIds by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    var searchFiles by mutableStateOf<Map<String, List<TorBoxFile>>>(emptyMap())
        private set
    var searchSelectedFiles by mutableStateOf<Map<String, Set<Long>>>(emptyMap())
        private set
    var searchMessages by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    // Name-matched torrents for a catalogue game without direct magnets (IGG / Dodi / PCGT)
    var matchedTorrents by mutableStateOf<List<TorrentResult>>(emptyList())
        private set
    var matchingTorrents by mutableStateOf(false)
        private set
    var matchStatus by mutableStateOf<String?>(null)
        private set

    // GitHub OTA updates
    var updateInfo by mutableStateOf<UpdateInfo?>(null)
        private set
    var updateChecking by mutableStateOf(false)
        private set
    var updateProgressMb by mutableStateOf<Int?>(null)
        private set
    var updateMessage by mutableStateOf<String?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loadJob: Job? = null
    private var detailJob: Job? = null
    private var jdPollJob: Job? = null
    private val hashesByUrl = mutableMapOf<String, String>()
    private val detailsCache = mutableMapOf<String, GameDetails>()

    init {
        loadInitialPages(INITIAL_PAGES)
        startJdPolling()
        checkForUpdates()
    }

    fun checkForUpdates() {
        scope.launch {
            updateChecking = true
            updateMessage = null
            try {
                val found = updateClient.latestUpdate()
                updateInfo = found
                updateMessage = if (found == null) "Up to date (v$APP_VERSION)" else null
            } catch (e: Exception) {
                updateMessage = "Update check failed: ${friendlyError(e)}"
            } finally {
                updateChecking = false
            }
        }
    }

    fun installUpdate() {
        val info = updateInfo ?: return
        scope.launch {
            updateProgressMb = 0
            updateMessage = "Downloading ${info.assetName}..."
            updateMessage = runCatching {
                downloadAndInstallUpdate(info.assetUrl, info.assetName) { mb ->
                    updateProgressMb = mb
                }
            }.getOrElse { "Update failed: ${friendlyError(it)}" }
            updateProgressMb = null
        }
    }

    fun dismissUpdate() {
        updateInfo = null
        updateMessage = null
    }

    fun updateJdBaseUrl(value: String) {
        jdBaseUrl = value
        saveSetting("jdBaseUrl", value.trim())
    }

    fun updateJdDownloadDir(value: String) {
        val raw = value.trim()
        jdDownloadDir = raw
        saveSetting("jdDownloadDir", raw)
        if (raw.isNotBlank() && !directoryExists(raw)) {
            jdActionMessage = "Folder does not exist: $raw — click Create folder or leave blank to use JD2's default."
        } else {
            jdActionMessage = null
        }
    }

    fun createJdDownloadDir() {
        val raw = jdDownloadDir.trim()
        if (raw.isEmpty()) return
        if (createDirectory(raw)) {
            jdDownloadDir = normalizeDirectory(raw)
            saveSetting("jdDownloadDir", jdDownloadDir)
            jdActionMessage = "Created folder: $jdDownloadDir"
        } else {
            jdActionMessage = "Could not create folder: $raw (check drive/permissions)"
        }
    }

    /** Returns a normalized existing folder path, "" for JD2's default, or null on error. */
    private fun ensureJdFolder(): String? {
        val raw = jdDownloadDir.trim()
        if (raw.isEmpty()) return ""
        if (!directoryExists(raw)) {
            if (!createDirectory(raw)) {
                jdActionMessage = "JDownloader download folder not found and could not be created: $raw. " +
                    "Use Create folder, pick an existing folder, or leave blank to use JD2's default."
                return null
            }
        }
        val normalized = normalizeDirectory(raw)
        if (normalized != raw) {
            jdDownloadDir = normalized
            saveSetting("jdDownloadDir", normalized)
        }
        return normalized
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
                        jdStatus = jdDiagnostic(e)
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
            val result = runCatching { jd.isReachable() }
            val ok = result.getOrDefault(false)
            jdReachable = ok
            jdActionMessage = if (ok) {
                "Connected to JDownloader at $jdBaseUrl"
            } else {
                val cause = result.exceptionOrNull()?.let { jdDiagnostic(it) }
                    ?: "no response from $jdBaseUrl"
                "Cannot use JDownloader: $cause"
            }
            jdBusy = false
        }
    }

    fun clearTorrentError() {
        torrentError = null
    }

    fun updateTorznabBackend(backend: TorznabBackend) {
        torznabBackend = backend
        saveSetting("torznabBackend", backend.name)
        torznabBaseUrl = when (backend) {
            TorznabBackend.JACKETT -> TorznabClient.JACKETT_DEFAULT
            TorznabBackend.PROWLARR -> TorznabClient.PROWLARR_DEFAULT
        }
        saveSetting("torznabBaseUrl", torznabBaseUrl)
        torrentStatus = null
    }

    fun updateTorznabBaseUrl(value: String) {
        torznabBaseUrl = value
        saveSetting("torznabBaseUrl", value.trim())
    }

    fun updateTorznabApiKey(value: String) {
        torznabApiKey = value
        saveSetting("torznabApiKey", value.trim())
    }

    fun testTorznabConnection() {
        scope.launch {
            torrentSearching = true
            torrentError = null
            val result = runCatching { torznab.testConnection() }
            torrentSearching = false
            val configured = runCatching { torznab.configuredIndexers() }.getOrDefault(emptyList())
            torrentDiagnostic = torznab.lastDiagnostic
            torrentStatus = if (result.getOrDefault(false)) {
                val indexers = if (configured.isNotEmpty()) " — enabled: ${configured.joinToString(", ")}" else " — no public indexers enabled yet!"
                "Connected to ${torznabBackend.name} at $torznabBaseUrl$indexers"
            } else {
                "Cannot query ${torznabBackend.name} at $torznabBaseUrl: ${friendlyError(result.exceptionOrNull() ?: IllegalStateException("no response"))}"
            }
        }
    }

    fun searchTorrents() {
        val q = torrentQuery.trim()
        if (q.isEmpty()) return
        scope.launch {
            torrentSearching = true
            torrentError = null
            torrentStatus = null
            torrentDiagnostic = null
            try {
                val results = torznab.search(q)
                torrentResults = results
                torrentDiagnostic = torznab.lastDiagnostic
                resolvePosters(results.take(12).map { it.key to it.title })
                if (results.isEmpty()) torrentStatus = "No results for '$q'"
                if (apiKey.isNotBlank()) {
                    val hashes = results.mapNotNull { it.infoHash }
                    val cached = torbox.checkCached(hashes)
                    searchCacheStates = hashes.associateWith { hash ->
                        if (cached[hash] == true) CacheState.CACHED else CacheState.NOT_CACHED
                    }
                } else {
                    searchCacheStates = emptyMap()
                }
            } catch (e: Exception) {
                torrentError = friendlyError(e)
                torrentDiagnostic = torznab.lastDiagnostic
            } finally {
                torrentSearching = false
            }
        }
    }

    fun addTorrentResultToTorBox(result: TorrentResult) {
        val hasMagnet = result.magnetUrl.startsWith("magnet:", ignoreCase = true)
        val torrentUrl = result.downloadUrl
        if (!hasMagnet && torrentUrl.isNullOrBlank()) {
            searchMessages = searchMessages + (result.key to "This result has no magnet or .torrent link")
            return
        }
        if (apiKey.isBlank()) {
            searchMessages = searchMessages + (result.key to "Set your TorBox API key first")
            return
        }
        searchMessages = searchMessages + (result.key to "Adding to TorBox...")
        scope.launch {
            try {
                val added = if (hasMagnet) {
                    torbox.addMagnet(result.magnetUrl, name = result.title, onlyIfCached = false)
                } else {
                    // Download the .torrent bytes from the indexer proxy and upload to TorBox.
                    val bytes = torznab.fetchTorrentBytes(torrentUrl!!)
                    torbox.addTorrentBytes(bytes, result.title)
                }
                if (!added.success) {
                    searchMessages = searchMessages + (result.key to added.detail)
                    return@launch
                }
                val id = added.torrentId
                if (id != null) {
                    searchTorrentIds = searchTorrentIds + (result.key to id)
                    val files = torbox.getTorrentFiles(id)
                    searchFiles = searchFiles + (result.key to files)
                    searchSelectedFiles = searchSelectedFiles + (result.key to files.map { it.id }.toSet())
                    result.infoHash?.let { hash ->
                        searchCacheStates = searchCacheStates + (hash to CacheState.CACHED)
                    }
                }
                searchMessages = searchMessages + (result.key to added.detail)
            } catch (e: Exception) {
                searchMessages = searchMessages + (result.key to friendlyError(e))
            }
        }
    }

    fun toggleSearchFile(resultKey: String, fileId: Long) {
        val current = searchSelectedFiles[resultKey].orEmpty()
        searchSelectedFiles = searchSelectedFiles + (
            resultKey to if (fileId in current) current - fileId else current + fileId
        )
    }

    fun selectAllSearchFiles(resultKey: String, select: Boolean) {
        val files = searchFiles[resultKey].orEmpty()
        searchSelectedFiles = searchSelectedFiles + (resultKey to if (select) files.map { it.id }.toSet() else emptySet())
    }

    fun sendSearchFilesToJd(result: TorrentResult) {
        val torrentId = searchTorrentIds[result.key]
        val chosen = searchFiles[result.key].orEmpty()
            .filter { it.id in searchSelectedFiles[result.key].orEmpty() }
        if (torrentId == null || chosen.isEmpty()) {
            searchMessages = searchMessages + (result.key to "Add to TorBox and select files first")
            return
        }
        val links = chosen.map { torbox.downloadLink(torrentId, it.id) }
        sendFilesToJd(links, result.title)
    }

    private fun jdDiagnostic(e: Throwable): String {
        val msg = e.message.orEmpty()
        return when {
            "Connection refused" in msg || "ConnectException" in e::class.simpleName.orEmpty() ->
                "JDownloader is not listening at $jdBaseUrl — start JD2 and check the API port"
            "404" in msg || "API_INTERFACE_NOT_FOUND" in msg || "API_COMMAND_NOT_FOUND" in msg ->
                "Deprecated API is disabled — in JD2: Settings > Advanced Settings > RemoteAPI: Deprecated API, then restart JD2"
            e is JdApiException -> msg
            else -> msg.take(250).ifEmpty { e::class.simpleName ?: "unknown error" }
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

    fun selectProvider(provider: Provider) {
        activeProvider = provider
        activeTabId = null
        searchText = ""
        activeQuery = null
        clearDetailState()
        if (provider == Provider.TORRENT_SEARCH) {
            loadJob?.cancel()
            games = emptyList()
            loadedPages = 0
            totalPages = 1
            loading = false
        } else {
            loadInitialPages(INITIAL_PAGES)
        }
    }

    fun posterFor(game: GameSummary): String? =
        posterUrls[game.url] ?: game.imageUrl.ifBlank { null }

    fun posterForResult(result: TorrentResult): String? = posterUrls[result.key]

    private suspend fun rememberPosters(newGames: List<GameSummary>) {
        val additions = mutableMapOf<String, String>()
        val missing = mutableListOf<Pair<String, String>>()
        newGames.forEach { game ->
            if (game.imageUrl.isNotBlank()) {
                posterMatcher.remember(game.title, game.imageUrl)
                additions[game.url] = game.imageUrl
            } else {
                missing += game.url to game.title
            }
        }
        if (additions.isNotEmpty()) posterUrls = posterUrls + additions
        if (missing.isNotEmpty()) resolvePosters(missing)
    }

    private fun resolvePosters(keys: List<Pair<String, String>>) {
        scope.launch {
            val limiter = Semaphore(3)
            coroutineScope {
                keys.take(12).forEach { (key, title) ->
                    launch {
                        limiter.withPermit {
                            posterMatcher.findPoster(title)?.let { url ->
                                posterUrls = posterUrls + (key to url)
                            }
                        }
                    }
                }
            }
        }
    }

    /** Loads page 1 immediately, then the remaining [pagesToLoad] pages in parallel. */
    fun loadInitialPages(pagesToLoad: Int = INITIAL_PAGES) {
        loadJob?.cancel()
        val scraper = activeScraper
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
        val scraper = activeScraper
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

    private suspend fun appendPage(result: PageResult) {
        val known = games.mapTo(HashSet()) { it.url }
        val fresh = result.games.filter { known.add(it.url) }
        games = games + fresh
        rememberPosters(fresh)
        loadedPages = maxOf(loadedPages, result.currentPage)
        totalPages = result.totalPages
    }

    fun toggleCardCacheCheck(enabled: Boolean) {
        checkCardsCache = enabled
        if (enabled && apiKey.isNotBlank()) {
            scope.launch { refreshCardCache(games) }
        }
    }

    private fun clearDetailState() {
        detailJob?.cancel()
        selected = null
        detailError = null
        detailLoading = false
        addResult = null
        addedTorrentId = null
        torrentFiles = emptyList()
        selectedFileIds = emptySet()
        fileMessage = null
        jdActionMessage = null
        installResult = null
        installerPath = ""
        matchedTorrents = emptyList()
        matchingTorrents = false
        matchStatus = null
    }

    private suspend fun loadDetails(url: String): GameDetails {
        detailsCache[url]?.let { return it }
        val details = scraperFor(url).fetchGame(url)
        detailsCache[url] = details
        details.infoHash?.let { hashesByUrl[details.url] = it }
        return details
    }

    private suspend fun onDetailsLoaded(details: GameDetails) {
        selected = details
        details.imageUrl?.let { posterMatcher.remember(details.title, it) }
        if (details.infoHash != null && apiKey.isNotBlank()) {
            checkHashes(listOf(details.infoHash!!))
            if (cacheStateFor(details) == CacheState.CACHED) loadFilesForSelected()
        }
        // Sites without plain magnets (IGGGames, Dodi, PCGamesTorrents): auto-match by title.
        if (details.magnets.isEmpty() && torznabApiKey.isNotBlank()) {
            matchTorrentsForCurrent()
        }
    }

    fun matchTorrentsForCurrent(query: String? = null) {
        val details = selected ?: return
        val q = (query ?: TitleNormalizer.clean(details.title)).trim()
        if (q.isEmpty()) {
            matchStatus = "Could not derive a search term from the title"
            return
        }
        matchingTorrents = true
        matchStatus = "Searching Jackett/Prowlarr for '$q'..."
        scope.launch {
            try {
                val results = torznab.search(q)
                val words = q.split(' ').filter { it.length > 1 }.toSet()
                val ranked = results.map { result ->
                    val candidate = TitleNormalizer.clean(result.title)
                    val score = words.count { it in candidate }.toDouble() / words.size.coerceAtLeast(1)
                    result to score
                }.filter { it.second >= 0.5 }
                    .sortedByDescending { it.second }
                    .take(10)
                    .map { it.first }
                matchedTorrents = ranked
                matchStatus = if (ranked.isEmpty()) {
                    "No matching torrents for '$q' (check enabled indexers in Jackett/Prowlarr)"
                } else {
                    "${ranked.size} name match(es) for '$q'"
                }
                if (apiKey.isNotBlank()) {
                    val hashes = ranked.mapNotNull { it.infoHash }
                    val cached = torbox.checkCached(hashes)
                    searchCacheStates = searchCacheStates + hashes.associateWith { hash ->
                        if (cached[hash] == true) CacheState.CACHED else CacheState.NOT_CACHED
                    }
                }
                resolvePosters(ranked.take(8).map { it.key to it.title })
            } catch (e: Exception) {
                matchStatus = "Torrent match failed: ${friendlyError(e)}"
                matchedTorrents = emptyList()
            } finally {
                matchingTorrents = false
            }
        }
    }

    /** Left-click: quick-view modal over the current catalogue. */
    fun openGame(game: GameSummary) {
        clearDetailState()
        detailLoading = true
        detailJob = scope.launch {
            try {
                onDetailsLoaded(loadDetails(game.url))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                detailError = friendlyError(e)
            } finally {
                detailLoading = false
            }
        }
    }

    /** Middle-click (or "Open in new tab"): dedicated tab on the right-side strip. */
    fun openGameInNewTab(game: GameSummary) {
        if (workspaceTabs.none { it.id == game.url }) {
            workspaceTabs = workspaceTabs + WorkspaceTab(game.url, game.title, WorkspaceTabKind.GAME)
        }
        activateTab(game.url)
    }

    fun activateTab(id: String) {
        if (activeTabId == id && (id == JD_TAB_ID || selected != null)) return
        activeTabId = id
        clearDetailState()
        val tab = workspaceTabs.firstOrNull { it.id == id } ?: return
        if (tab.kind == WorkspaceTabKind.GAME) {
            detailLoading = true
            detailJob = scope.launch {
                try {
                    onDetailsLoaded(loadDetails(id))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    detailError = friendlyError(e)
                } finally {
                    detailLoading = false
                }
            }
        }
    }

    fun closeTab(id: String) {
        if (id == JD_TAB_ID) return
        workspaceTabs = workspaceTabs.filterNot { it.id == id }
        if (activeTabId == id) {
            activeTabId = null
            goBack()
        }
    }

    fun showJdMonitor() = activateTab(JD_TAB_ID)

    fun goBack() {
        activeTabId = null
        clearDetailState()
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
        sendFilesToJd(chosen.map { torbox.downloadLink(torrentId, it.id) }, details.title)
    }

    /** Shared JD handoff for both catalogue details and Torznab search results. */
    private fun sendFilesToJd(links: List<String>, packageName: String) {
        val folder = ensureJdFolder()
        if (folder == null) {
            jdBusy = false
            return
        }
        jdBusy = true
        jdActionMessage = null
        scope.launch {
            try {
                val sent = jd.addLinks(links, packageName = packageName, destinationFolder = folder)
                jdActionMessage = "Sent $sent selected file(s) to JDownloader" +
                    if (folder.isEmpty()) " (JD2 default folder)" else " ($folder)"
                jdReachable = true
            } catch (e: Exception) {
                jdActionMessage = "JDownloader error: ${jdDiagnostic(e)}"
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
                            runCatching { scraperFor(game.url).fetchGame(game.url).infoHash }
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
