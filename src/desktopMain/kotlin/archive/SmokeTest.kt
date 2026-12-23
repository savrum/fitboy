package archive

import kotlinx.coroutines.runBlocking

/** Run with ./gradlew smokeTest to verify the scraper against the live site. */
fun main() = runBlocking {
    val http = createHttpClient()
    val scraper = FitGirlScraper(http)

    val home = scraper.fetchPage(1)
    println("Home: ${home.games.size} games, totalPages=${home.totalPages}")
    home.games.take(3).forEach { println("  - ${it.title} | ${it.imageUrl}") }

    val page2 = scraper.fetchPage(2)
    println("Page 2: ${page2.games.size} games, first=${page2.games.firstOrNull()?.title}")

    val search = scraper.fetchPage(1, "cohen 1939")
    println("Search: ${search.games.size} games, first=${search.games.firstOrNull()?.title}")

    val target = search.games.firstOrNull() ?: home.games.first()
    val details = scraper.fetchGame(target.url)
    println("Detail: ${details.title}, magnets=${details.magnets.size}, hash=${details.infoHash}")
    println("Info: ${details.info}")
    println("Screenshots: ${details.screenshots.size}")

    val torbox = TorBoxClient(http) { "" }
    println("checkCached (no key): ${torbox.checkCached(listOfNotNull(details.infoHash))}")
    println("addMagnet (no key): ${torbox.addMagnet(details.primaryMagnet!!.url)}")

    // Verify API request/response shape with an intentionally invalid key.
    val liveClient = TorBoxClient(http) { "invalid-smoke-test-key" }
    runCatching { liveClient.checkCached(listOfNotNull(details.infoHash)) }
        .onSuccess { println("checkCached (bad key) returned: $it") }
        .onFailure { println("checkCached (bad key) error: ${it.message}") }
    println("addMagnet (bad key): ${liveClient.addMagnet(details.primaryMagnet!!.url)}")

    // Other catalogue providers
    val providers = listOf(
        Provider.IGGGAMES to SiteStyle.UK_ARTICLE,
        Provider.PCGAMESTORRENTS to SiteStyle.UK_ARTICLE,
        Provider.DODIREPACKS to SiteStyle.WORDPRESS_GRID,
    )
    providers.forEach { (provider, style) ->
        runCatching {
            val s = FitGirlScraper(http, provider.baseUrl, style)
            val page = s.fetchPage(1)
            println("${provider.label}: ${page.games.size} games, pages=${page.totalPages}, first=${page.games.firstOrNull()?.title} | ${page.games.firstOrNull()?.imageUrl}")
        }.onFailure { println("${provider.label} error: ${it.message}") }
    }

    val poster = PosterMatcher(http).findPoster("Cohen 1939")
    println("Poster match for 'Cohen 1939': $poster")
}
