package archive

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage

/** Cover dimensions measured from assets/sample_poster.jpg (375 x 500, 3:4 portrait). */
private const val POSTER_ASPECT_RATIO = 375f / 500f

private val Accent = Color(0xFFF887FF)
private val CachedGreen = Color(0xFF4ADE80)
private val PendingAmber = Color(0xFFFBBF24)
private val ErrorRed = Color(0xFFF87171)

@Composable
fun App(vm: ArchiveViewModel) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Color(0xFF1A0B1C),
            secondary = Color(0xFF9A8BD6),
            surface = Color(0xFF121216),
            onSurface = Color(0xFFF2EEF5),
            surfaceVariant = Color(0xFF22222B),
            background = Color(0xFF0C0C10),
        ),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Horizontal provider tabs in the header
                Row(
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Provider.entries.forEach { provider ->
                        val selected = vm.activeProvider == provider && vm.activeTabId == null
                        TextButton(onClick = { vm.selectProvider(provider) }) {
                            Text(
                                (if (selected) "▸ " else "") + provider.label,
                                color = if (selected) Accent else MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        if (vm.apiKey.isNotBlank()) "TorBox ●" else "TorBox ○",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (vm.apiKey.isNotBlank()) CachedGreen else PendingAmber,
                    )
                    TextButton(onClick = { vm.checkForUpdates() }, enabled = !vm.updateChecking) {
                        Text(if (vm.updateChecking) "Checking..." else "v$APP_VERSION · Check updates")
                    }
                }
                if (vm.updateInfo != null || vm.updateMessage != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().background(Accent.copy(alpha = 0.12f))
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val info = vm.updateInfo
                        if (info != null) {
                            Text(
                                "Update available: v${info.version} (${formatBytes(info.sizeBytes)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = Accent,
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = { vm.installUpdate() }, enabled = vm.updateProgressMb == null) {
                                Text(if (vm.updateProgressMb == null) "Download & install" else "Downloaded ${vm.updateProgressMb} MB...")
                            }
                            TextButton(onClick = { openInBrowser(info.releaseUrl) }) { Text("Release notes") }
                            TextButton(onClick = { vm.dismissUpdate() }) { Text("Dismiss") }
                        } else {
                            Text(
                                vm.updateMessage ?: "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.dismissUpdate() }) { Text("Dismiss") }
                        }
                    }
                }
                Row(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    Box(modifier = Modifier.weight(1f)) {
                        val tab = vm.activeWorkspaceTab
                        when {
                            tab?.kind == WorkspaceTabKind.JD_MONITOR -> JdMonitorScreen(vm)
                            tab?.kind == WorkspaceTabKind.GAME -> GameTabContent(vm)
                            vm.activeProvider == Provider.TORRENT_SEARCH -> TorrentSearchScreen(vm)
                            else -> HomeScreen(vm)
                        }
                    }
                    VerticalTabStrip(vm)
                }
            }

            if (vm.activeTabId == null && (vm.selected != null || vm.detailLoading || vm.detailError != null)) {
                Dialog(
                    onDismissRequest = { vm.goBack() },
                    properties = DialogProperties(
                        dismissOnClickOutside = true,
                        dismissOnBackPress = true,
                        usePlatformDefaultWidth = false,
                    ),
                ) {
                    Surface(
                        modifier = Modifier.width(1100.dp).height(760.dp)
                            .clip(RoundedCornerShape(16.dp)),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        shadowElevation = 12.dp,
                    ) {
                        val details = vm.selected
                        when {
                            vm.detailLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = Accent)
                            }
                            vm.detailError != null -> Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                TextButton(onClick = { vm.goBack() }) { Text("✕ Close") }
                                ErrorBanner(vm.detailError!!, onDismiss = { vm.goBack() })
                            }
                            details != null -> DetailScreen(vm, details)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerticalTabStrip(vm: ArchiveViewModel) {
    Column(
        modifier = Modifier.width(190.dp).fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Tabs", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        vm.workspaceTabs.forEach { tab ->
            val active = tab.id == vm.activeTabId
            Surface(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .clickable { vm.activateTab(tab.id) },
                shape = RoundedCornerShape(8.dp),
                color = if (active) Accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surface,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        tab.title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (active) Accent else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (tab.kind == WorkspaceTabKind.GAME) {
                        TextButton(
                            onClick = { vm.closeTab(tab.id) },
                            modifier = Modifier.width(28.dp),
                            contentPadding = PaddingValues(0.dp),
                        ) { Text("✕", style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
        }
        Text(
            "Middle-click a poster\nto open in a new tab",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

@Composable
private fun GameTabContent(vm: ArchiveViewModel) {
    when {
        vm.detailLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Accent)
        }
        vm.detailError != null -> Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(onClick = { vm.goBack() }) { Text("← Back to catalogue") }
            ErrorBanner(vm.detailError!!, onDismiss = { vm.goBack() })
        }
        vm.selected != null -> DetailScreen(vm, vm.selected!!)
    }
}

@Composable
private fun HomeScreen(vm: ArchiveViewModel) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "${vm.activeProvider.label} Archive",
                color = Accent,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(180.dp),
            )
            OutlinedTextField(
                value = vm.searchText,
                onValueChange = { vm.searchText = it },
                label = { Text("Search repacks") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { vm.search() }) { Text("Search") }
            if (vm.activeQuery != null) {
                OutlinedButton(onClick = { vm.clearSearch() }) { Text("All") }
            }
            OutlinedTextField(
                value = vm.apiKey,
                onValueChange = { vm.updateApiKey(it) },
                label = { Text("TorBox API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.width(260.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = vm.checkCardsCache,
                    onCheckedChange = { vm.toggleCardCacheCheck(it) },
                    enabled = vm.apiKey.isNotBlank(),
                )
                Text("Check cache on cards", style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.weight(1f))
            Text(
                "${vm.games.size} repacks · Pages 1–${vm.loadedPages} of ${vm.totalPages}" +
                    if (vm.activeQuery != null) " · Search: ${vm.activeQuery}" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            )
            OutlinedButton(
                onClick = { vm.loadInitialPages(ArchiveViewModel.INITIAL_PAGES) },
                enabled = !vm.loading,
            ) { Text("Reload") }
        }

        if (vm.loading && vm.games.isNotEmpty()) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Accent)
        }
        if (vm.error != null) {
            ErrorBanner(
                vm.error!!,
                onDismiss = { if (vm.games.isEmpty()) vm.loadInitialPages() else vm.loadNextPage() },
            )
        }

        if (vm.loading && vm.games.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Accent)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 190.dp),
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                contentPadding = PaddingValues(bottom = 24.dp, top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                gridItems(vm.games, key = { it.url }) { game ->
                    GameCard(
                        game = game,
                        posterUrl = vm.posterFor(game),
                        cacheState = vm.cacheStateFor(game),
                        onClick = { vm.openGame(game) },
                        onMiddleClick = { vm.openGameInNewTab(game) },
                    )
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    LoadMoreFooter(vm)
                }
            }
        }
    }
}

@Composable
private fun LoadMoreFooter(vm: ArchiveViewModel) {
    LaunchedEffect(vm.loadedPages, vm.activeQuery, vm.hasMore, vm.loading, vm.loadingMore, vm.error) {
        if (vm.error == null && vm.hasMore && !vm.loading && !vm.loadingMore) {
            vm.loadNextPage()
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when {
            vm.loading || vm.loadingMore -> {
                CircularProgressIndicator(
                    modifier = Modifier.height(28.dp).width(28.dp),
                    color = Accent,
                    strokeWidth = 3.dp,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (vm.loading) "Loading initial pages..." else "Loading page ${vm.loadedPages + 1}...",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            vm.hasMore -> OutlinedButton(onClick = { vm.loadNextPage() }) { Text("Load more") }
            else -> Text(
                "All ${vm.games.size} repacks loaded",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
        }
    }
}

@Composable
private fun TorrentSearchScreen(vm: ArchiveViewModel) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Torrent Search", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Queries a local Jackett (Torznab XML, 'all' indexer) or Prowlarr (JSON search API) instance. " +
                "Configure your indexers in its web UI first; results flow into TorBox cache check, add, and JD file selection.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { vm.updateTorznabBackend(TorznabBackend.JACKETT) },
                enabled = vm.torznabBackend != TorznabBackend.JACKETT,
            ) { Text("Jackett") }
            OutlinedButton(
                onClick = { vm.updateTorznabBackend(TorznabBackend.PROWLARR) },
                enabled = vm.torznabBackend != TorznabBackend.PROWLARR,
            ) { Text("Prowlarr") }
            OutlinedTextField(
                value = vm.torznabBaseUrl,
                onValueChange = { vm.updateTorznabBaseUrl(it) },
                label = { Text("Indexer API URL") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = vm.torznabApiKey,
                onValueChange = { vm.updateTorznabApiKey(it) },
                label = { Text("Indexer API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.width(220.dp),
            )
            OutlinedButton(onClick = { vm.testTorznabConnection() }, enabled = !vm.torrentSearching) { Text("Test") }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = vm.torrentQuery,
                onValueChange = { vm.torrentQuery = it },
                label = { Text("Search torrents by game name") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = { vm.searchTorrents() }, enabled = vm.torrentQuery.isNotBlank() && !vm.torrentSearching) {
                Text(if (vm.torrentSearching) "Searching..." else "Search")
            }
        }
        if (vm.torrentSearching) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Accent)
        vm.torrentStatus?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = CachedGreen)
        }
        vm.torrentDiagnostic?.let {
            Text(
                it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        vm.torrentError?.let { ErrorBanner(it, onDismiss = { vm.clearTorrentError() }) }

        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(vm.torrentResults, key = { it.key }) { result ->
                TorrentResultCard(vm, result)
            }
            if (vm.torrentResults.isEmpty() && !vm.torrentSearching) {
                item {
                    Text(
                        "No results yet. Enter a game name and click Search.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    )
                }
            }
        }
    }
}

@Composable
private fun TorrentMatchPanel(vm: ArchiveViewModel, details: GameDetails) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Torrent matches (name match)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { vm.matchTorrentsForCurrent() },
                    enabled = !vm.matchingTorrents && vm.torznabApiKey.isNotBlank(),
                ) { Text(if (vm.matchingTorrents) "Searching..." else "Find torrents") }
            }
            if (details.magnets.isEmpty()) {
                Text(
                    "This source has no direct magnet. Matching its title against your configured Jackett/Prowlarr indexers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
            }
            if (vm.torznabApiKey.isBlank()) {
                Text(
                    "Set your Jackett/Prowlarr API key in the Torrent Search tab to enable automatic matching.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PendingAmber,
                )
                TextButton(onClick = { vm.selectProvider(Provider.TORRENT_SEARCH) }) { Text("Open Torrent Search →") }
            }
            if (vm.matchingTorrents) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Accent)
            vm.matchStatus?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
            }
            vm.matchedTorrents.forEach { result ->
                TorrentResultCard(vm, result)
            }
        }
    }
}

@Composable
private fun TorrentResultCard(vm: ArchiveViewModel, result: TorrentResult) {
    val cache = result.infoHash?.let { vm.searchCacheStates[it.lowercase()] } ?: CacheState.UNKNOWN
    val files = vm.searchFiles[result.key].orEmpty()
    val selected = vm.searchSelectedFiles[result.key].orEmpty()
    val message = vm.searchMessages[result.key]
    val poster = vm.posterForResult(result)

    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                modifier = Modifier.width(60.dp).height(80.dp).clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                if (!poster.isNullOrBlank()) {
                    AsyncImage(
                        model = poster,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        result.title,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    CacheBadge(cache, compact = true)
                }
            val meta = buildList {
                result.indexer?.let { add(it) }
                if (result.sizeBytes > 0) add(formatBytes(result.sizeBytes))
                result.seeders?.let { add("S:$it") }
                result.leechers?.let { add("L:$it") }
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { vm.addTorrentResultToTorBox(result) },
                    enabled = vm.apiKey.isNotBlank() && result.key !in vm.searchTorrentIds,
                ) { Text(if (result.key in vm.searchTorrentIds) "Added to TorBox" else "Add to TorBox") }
                if (result.magnetUrl.isNotBlank()) {
                    OutlinedButton(onClick = { copyToClipboard(result.magnetUrl) }) { Text("Copy magnet") }
                }
                if (!result.downloadUrl.isNullOrBlank()) {
                    TextButton(onClick = { copyToClipboard(result.downloadUrl) }) { Text("Copy .torrent URL") }
                }
            }
            if (message != null) {
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        message.contains("Added") || message.contains("Sent") -> CachedGreen
                        message.contains("error", ignoreCase = true) || message.contains("failed", ignoreCase = true) -> ErrorRed
                        else -> PendingAmber
                    },
                )
            }
            if (files.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.selectAllSearchFiles(result.key, true) }) { Text("Select all") }
                    TextButton(onClick = { vm.selectAllSearchFiles(result.key, false) }) { Text("None") }
                    Text(
                        "${selected.size} / ${files.size} files",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    )
                }
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                    files.forEach { file ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { vm.toggleSearchFile(result.key, file.id) }
                                .padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = file.id in selected,
                                onCheckedChange = { vm.toggleSearchFile(result.key, file.id) },
                            )
                            Text(
                                file.name,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                formatBytes(file.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { vm.sendSearchFilesToJd(result) },
                        enabled = selected.isNotEmpty() && !vm.jdBusy,
                    ) { Text("Send selected to JDownloader") }
                    TextButton(onClick = { vm.showJdMonitor() }) { Text("Open JD monitor →") }
                }
            }
            }
        }
    }
}

@Composable
private fun JdMonitorScreen(vm: ArchiveViewModel) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("JDownloader 2", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Setup in JD2: Settings → Advanced Settings → search RemoteAPI → enable Deprecated API (default port 3128), then restart JD2.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = vm.jdBaseUrl,
                onValueChange = { vm.updateJdBaseUrl(it) },
                label = { Text("JD local API URL") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { vm.testJdConnection() }, enabled = !vm.jdBusy) { Text("Test") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = vm.jdMonitoring, onCheckedChange = { vm.jdMonitoring = it })
                Text("Auto-refresh (2.5 s)", style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = vm.jdDownloadDir,
                onValueChange = { vm.updateJdDownloadDir(it) },
                label = { Text("JD download folder (blank = JD2 default)") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(onClick = { pickDirectory("JDownloader download folder")?.let { vm.updateJdDownloadDir(it) } }) {
                Text("Browse")
            }
            if (vm.jdDownloadDir.isNotBlank() && !directoryExists(vm.jdDownloadDir)) {
                OutlinedButton(onClick = { vm.createJdDownloadDir() }) { Text("Create folder") }
            }
        }
        if (vm.jdDownloadDir.isNotBlank() && !directoryExists(vm.jdDownloadDir)) {
            Text(
                "Folder '${vm.jdDownloadDir}' does not exist yet. Click Create folder, pick another, or clear it to use JD2's default.",
                style = MaterialTheme.typography.bodySmall,
                color = PendingAmber,
            )
        }
        Text(
            if (vm.jdReachable) "● Connected — ${vm.jdPackages.size} package(s), ${vm.jdLinks.size} file(s)"
            else "○ Not connected: ${vm.jdStatus ?: "checking..."}",
            color = if (vm.jdReachable) CachedGreen else PendingAmber,
            style = MaterialTheme.typography.bodySmall,
        )
        vm.jdActionMessage?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (it.startsWith("Connected") || it.startsWith("Sent")) CachedGreen else ErrorRed,
            )
        }
        HorizontalDivider()
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(vm.jdPackages, key = { it.uuid ?: it.name ?: it.hashCode().toLong() }) { pkg ->
                PackageStatusCard(pkg)
            }
            if (vm.jdPackages.isEmpty()) {
                item {
                    Text(
                        "No downloads in JDownloader yet. Open a repack, add it to TorBox, select files and send them to JD.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    )
                }
            }
            if (vm.jdLinks.isNotEmpty()) {
                item {
                    Text("Files (${vm.jdLinks.size})", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                }
                items(vm.jdLinks, key = { it.uuid ?: it.name ?: it.hashCode().toLong() }) { link ->
                    LinkStatusRow(link)
                }
            }
        }
    }
}

@Composable
private fun PackageStatusCard(pkg: JdPackage) {
    val total = pkg.bytesTotal ?: 0L
    val loaded = pkg.bytesLoaded ?: 0L
    val progress = if (total > 0) (loaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                pkg.name ?: "Package",
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.weight(1f),
                    color = if (pkg.finished == true) CachedGreen else Accent,
                )
                Text("${(progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
            }
            val summary = buildList {
                pkg.status?.let { add(it) }
                if (pkg.finished == true) add("finished")
                pkg.speed?.takeIf { it > 0 }?.let { add("${formatBytes(it.toLong())}/s") }
                pkg.eta?.takeIf { it > 0 }?.let { add("ETA ${it}s") }
                add("${formatBytes(loaded)} / ${formatBytes(total)}")
            }.joinToString(" · ")
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
            )
            pkg.saveTo?.takeIf { it.isNotBlank() }?.let {
                Text("Folder: $it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
        }
    }
}

@Composable
private fun LinkStatusRow(link: JdLink) {
    val total = link.bytesTotal ?: 0L
    val loaded = link.bytesLoaded ?: 0L
    val progress = if (total > 0) (loaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                link.name ?: "File",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val info = buildList {
                link.status?.let { add(it) }
                link.speed?.takeIf { it > 0 }?.let { add("${formatBytes(it.toLong())}/s") }
                add("${formatBytes(loaded)} / ${formatBytes(total)}")
            }.joinToString(" · ")
            Text(
                info,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.width(90.dp),
            color = if (link.finished == true) CachedGreen else Accent,
        )
    }
}

@Composable
private fun FileSelectionPanel(vm: ArchiveViewModel) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Select files for JDownloader", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = { vm.loadFilesForSelected() },
                    enabled = !vm.filesLoading && vm.apiKey.isNotBlank(),
                ) { Text(if (vm.filesLoading) "Loading..." else "Load files") }
            }
            vm.fileMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
            }
            if (vm.torrentFiles.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { vm.selectAllFiles() }) { Text("Select all") }
                    TextButton(onClick = { vm.clearFileSelection() }) { Text("None") }
                    Text(
                        "${vm.selectedFileIds.size} / ${vm.torrentFiles.size} selected",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    )
                }
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                ) {
                    vm.torrentFiles.forEach { file ->
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { vm.toggleFile(file.id) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = file.id in vm.selectedFileIds,
                                onCheckedChange = { vm.toggleFile(file.id) },
                            )
                            Text(
                                file.name,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                formatBytes(file.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = vm.jdDownloadDir,
                        onValueChange = { vm.updateJdDownloadDir(it) },
                        label = { Text("JD download folder (blank = JD2 default)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedButton(onClick = { pickDirectory("JDownloader download folder")?.let { vm.updateJdDownloadDir(it) } }) {
                        Text("Browse")
                    }
                    if (vm.jdDownloadDir.isNotBlank() && !directoryExists(vm.jdDownloadDir)) {
                        OutlinedButton(onClick = { vm.createJdDownloadDir() }) { Text("Create folder") }
                    }
                }
                if (vm.jdDownloadDir.isNotBlank() && !directoryExists(vm.jdDownloadDir)) {
                    Text(
                        "Folder does not exist — click Create folder or clear it to use JD2's default.",
                        style = MaterialTheme.typography.bodySmall,
                        color = PendingAmber,
                    )
                }
                Button(
                    onClick = { vm.sendSelectedToJd() },
                    enabled = vm.addedTorrentId != null && vm.selectedFileIds.isNotEmpty() && !vm.jdBusy,
                ) {
                    Text(if (vm.jdBusy) "Sending..." else "Send selected to JDownloader")
                }
                vm.jdActionMessage?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (it.startsWith("Sent")) CachedGreen else ErrorRed,
                    )
                }
                TextButton(onClick = { vm.showJdMonitor() }) { Text("Open JD monitor →") }
            }
        }
    }
}

@Composable
private fun SilentInstallPanel(vm: ArchiveViewModel) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Silent install (Windows)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (!isSilentInstallSupported()) {
                Text(
                    "Windows-only repack installers cannot be launched silently from macOS/Linux.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                )
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = vm.installerPath,
                    onValueChange = { vm.installerPath = it },
                    label = { Text("Repack setup.exe path") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { pickFile("Choose repack setup.exe")?.let { vm.installerPath = it } }) { Text("Browse") }
                OutlinedButton(onClick = { revealPath(vm.installerPath) }, enabled = vm.installerPath.isNotBlank()) { Text("Open folder") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = vm.installDir,
                    onValueChange = { vm.updateInstallDir(it) },
                    label = { Text("Install folder") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(onClick = { pickDirectory("Game install folder")?.let { vm.updateInstallDir(it) } }) { Text("Browse") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Type:", style = MaterialTheme.typography.bodySmall)
                listOf(
                    InstallerKind.INNO_SETUP to "Inno Setup (FitGirl default)",
                    InstallerKind.NSIS to "NSIS",
                ).forEach { (kind, label) ->
                    RadioButton(selected = vm.installerKind == kind, onClick = { vm.installerKind = kind })
                    Text(label, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                }
            }
            Text(
                "Command: " + silentInstallCommandPreview(vm.installerPath, vm.installDir, vm.installerKind),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
            )
            Button(
                onClick = { vm.startSilentInstall() },
                enabled = vm.installerPath.isNotBlank() && !vm.installBusy,
            ) {
                Text(if (vm.installBusy) "Installing (please wait)..." else "Run silent install")
            }
            vm.installResult?.let {
                Text(
                    it.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.success) CachedGreen else ErrorRed,
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun GameCard(
    game: GameSummary,
    posterUrl: String?,
    cacheState: CacheState,
    onClick: () -> Unit,
    onMiddleClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .onPointerEvent(PointerEventType.Press) { event ->
                if (event.button == PointerButton.Tertiary) onMiddleClick()
            },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column {
            Box(
                modifier = Modifier.fillMaxWidth().aspectRatio(POSTER_ASPECT_RATIO)
                    .background(MaterialTheme.colorScheme.surface),
                contentAlignment = Alignment.Center,
            ) {
                if (!posterUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = posterUrl,
                        contentDescription = game.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text("No image", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                }
            }
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    game.title,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    game.category?.let {
                        Text(it, color = Accent, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    game.date?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                        )
                    }
                }
                CacheBadge(cacheState, compact = true)
            }
        }
    }
}

@Composable
private fun DetailScreen(vm: ArchiveViewModel, details: GameDetails) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(onClick = {
                val tab = vm.activeWorkspaceTab
                if (tab?.kind == WorkspaceTabKind.GAME) vm.closeTab(tab.id) else vm.goBack()
            }) { Text("✕ Close") }
            Text(
                details.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = {
                vm.openGameInNewTab(
                    GameSummary(details.title, details.url, details.imageUrl.orEmpty()),
                )
            }) { Text("Open in new tab ↗") }
        }
        HorizontalDivider()

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 24.dp, end = 24.dp, top = 16.dp, bottom = 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Box(
                        modifier = Modifier.width(240.dp).aspectRatio(POSTER_ASPECT_RATIO)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!details.imageUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = details.imageUrl,
                                contentDescription = details.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            details.title,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        details.info.forEach { (key, value) ->
                            Text(
                                "$key: $value",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                            )
                        }
                        TextButton(onClick = { openInBrowser(details.url) }) { Text("Open source page ↗") }
                    }
                }
            }

            item {
                TorBoxPanel(vm, details)
            }

            item {
                TorrentMatchPanel(vm, details)
            }

            item {
                FileSelectionPanel(vm)
            }

            item {
                SilentInstallPanel(vm)
            }

            item {
                val magnet = details.primaryMagnet
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Magnet source: ${magnet?.source ?: "none"}", fontWeight = FontWeight.SemiBold)
                        Text("Info hash: ${details.infoHash ?: "not found"}", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Magnets found: ${details.magnets.size}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        )
                        if (magnet != null) {
                            TextButton(onClick = { copyToClipboard(magnet.url) }) { Text("Copy magnet link") }
                        } else {
                            Text(
                                "This source does not expose a direct magnet (some use JS link generators). " +
                                    "Use Torrent Search (Jackett/Prowlarr) for a direct magnet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = PendingAmber,
                            )
                        }
                    }
                }
            }

            if (details.screenshots.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Screenshots", style = MaterialTheme.typography.titleMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(details.screenshots, key = { it }) { url ->
                                AsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.width(200.dp).height(114.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TorBoxPanel(vm: ArchiveViewModel, details: GameDetails) {
    val state = vm.cacheStateFor(details)
    val magnet = details.primaryMagnet
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("TorBox", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                CacheBadge(state)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { vm.refreshCacheStatus() }, enabled = vm.apiKey.isNotBlank() && details.infoHash != null) {
                    Text("Refresh cache")
                }
            }

            if (state == CacheState.ERROR && vm.cacheError != null) {
                Text(vm.cacheError!!, style = MaterialTheme.typography.bodySmall, color = ErrorRed)
            }
            if (state == CacheState.NOT_CACHED && !vm.onlyIfCached) {
                Text(
                    "Not cached on TorBox — adding it will start a peer download first.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PendingAmber,
                )
            }
            if (vm.apiKey.isBlank()) {
                Text(
                    "Paste your TorBox API key in the top bar to check cache status and add magnets.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = vm.onlyIfCached, onCheckedChange = { vm.onlyIfCached = it })
                Text("Only add if cached (skip uncached torrents)", style = MaterialTheme.typography.bodySmall)
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { vm.addSelectedToTorBox() },
                    enabled = magnet != null && vm.apiKey.isNotBlank() && !vm.busy,
                ) {
                    Text(if (vm.busy) "Adding..." else "Add to TorBox")
                }
                if (magnet != null) {
                    OutlinedButton(onClick = { copyToClipboard(magnet.url) }) { Text("Copy magnet") }
                }
            }
            if (vm.busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Accent)

            vm.addResult?.let { result ->
                val color = if (result.success) CachedGreen else ErrorRed
                Column(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(color.copy(alpha = 0.12f)).padding(12.dp),
                ) {
                    Text(result.detail, color = color, fontWeight = FontWeight.SemiBold)
                    result.torrentId?.let {
                        Text("TorBox torrent ID: $it", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun CacheBadge(state: CacheState, compact: Boolean = false) {
    if (state == CacheState.UNKNOWN) return
    val (label, color) = when (state) {
        CacheState.CACHED -> "Cached on TorBox" to CachedGreen
        CacheState.NOT_CACHED -> "Not cached" to Color(0xFF9CA3AF)
        CacheState.CHECKING -> "Checking cache..." to PendingAmber
        CacheState.NO_KEY -> "API key needed" to Color(0xFF9CA3AF)
        CacheState.ERROR -> "Cache check failed" to ErrorRed
        CacheState.UNKNOWN -> return
    }
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = color.copy(alpha = 0.16f),
    ) {
        Text(
            label,
            color = color,
            style = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        shape = RoundedCornerShape(8.dp),
        color = ErrorRed.copy(alpha = 0.14f),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(message, color = ErrorRed, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onDismiss) { Text("Dismiss", color = ErrorRed) }
        }
    }
}
