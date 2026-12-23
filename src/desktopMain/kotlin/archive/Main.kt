package archive

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import okhttp3.OkHttpClient

fun main() {
    val http = createHttpClient()
    val viewModel = ArchiveViewModel(
        scrapers = Provider.entries.filter { it.baseUrl.isNotEmpty() }.associateWith { provider ->
            FitGirlScraper(
                http = http,
                baseUrl = provider.baseUrl,
                style = when (provider) {
                    Provider.IGGGAMES, Provider.PCGAMESTORRENTS -> SiteStyle.UK_ARTICLE
                    else -> SiteStyle.WORDPRESS_GRID
                },
            )
        },
        torbox = TorBoxClient(http) { loadApiKey() },
        jd = JDownloaderClient(http) { loadSetting("jdBaseUrl", JDownloaderClient.DEFAULT_BASE_URL) },
        torznab = TorznabClient(
            http = http,
            backendProvider = {
                runCatching { TorznabBackend.valueOf(loadSetting("torznabBackend", "JACKETT")) }
                    .getOrDefault(TorznabBackend.JACKETT)
            },
            baseUrlProvider = { loadSetting("torznabBaseUrl", TorznabClient.JACKETT_DEFAULT) },
            apiKeyProvider = { loadSetting("torznabApiKey") },
        ),
        posterMatcher = PosterMatcher(http),
        updateClient = UpdateClient(http),
    )

    // FitGirl covers are hosted on imageban / wp.com; send a normal UA and referer.
    SingletonImageLoader.setSafe { context ->
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = {
                    OkHttpClient.Builder()
                        .addInterceptor { chain ->
                            val request = chain.request().newBuilder()
                                .header("User-Agent", USER_AGENT)
                                .header("Referer", "https://fitgirl-repacks.site/")
                                .build()
                            chain.proceed(request)
                        }
                        .build()
                }))
            }
            .build()
    }

    application {
        val windowState = rememberWindowState(size = DpSize(1280.dp, 820.dp))
        Window(
            onCloseRequest = ::exitApplication,
            title = "FitGirl Archive",
            state = windowState,
        ) {
            App(viewModel)
        }
    }
}
