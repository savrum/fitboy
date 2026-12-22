package archive

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.URLBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Scrapes the public FitGirl Repacks WordPress pages (listing, search, post detail). */
class FitGirlScraper(private val http: HttpClient) {

    companion object {
        const val BASE_URL = "https://fitgirl-repacks.site"

        private val MAGNET_HASH = Regex("(?i)btih:([0-9a-f]{40})")
        private val MAGNET_ANY = Regex("""magnet:\?xt=urn:btih:[^\s"'<>]+""", RegexOption.IGNORE_CASE)
        private val INFO_LINE = Regex(
            "^(Genres/Tags|Genre|Company|Companies|Languages|Original Size|Repack Size):\\s*(.+)$",
            RegexOption.IGNORE_CASE,
        )
        private val PAGE_NUMBER = Regex("""/page/(\d+)""")
        private val PAGED_PARAM = Regex("""[?&]paged=(\d+)""")
    }

    /** Page 1 is the homepage (or first search results page). */
    suspend fun fetchPage(page: Int = 1, query: String? = null): PageResult = withContext(Dispatchers.Default) {
        val current = page.coerceAtLeast(1)
        val url = pageUrl(current, query)
        val html = http.get(url).bodyAsText()
        val doc = Ksoup.parse(html, url)

        val seen = LinkedHashSet<String>()
        val games = doc.select("[id^=\"post-\"], article.post").mapNotNull { post ->
            val titleEl = post.selectFirst(".entry-title") ?: return@mapNotNull null
            val linkEl = titleEl.selectFirst("a[href]") ?: post.selectFirst(".thumbnail-link[href]")
            val href = linkEl?.attr("href")?.trim().orEmpty()
            val title = titleEl.text().trim()
            if (title.isEmpty() || href.isEmpty() || !seen.add(href)) return@mapNotNull null

            val category = post.selectFirst(".entry-category a")?.text()?.trim()
                ?: post.selectFirst(".cat-links a")?.text()?.trim()
            // Skip site announcements and update digests; show repack posts only.
            if (category.equals("Uncategorized", ignoreCase = true) ||
                category.equals("Updates Digest", ignoreCase = true)
            ) return@mapNotNull null

            val img = post.selectFirst(".thumbnail-wrap img")
                ?: post.selectFirst(".entry-content img[src*=imageban]")
                ?: post.selectFirst(".entry-content img")
                ?: post.selectFirst("img")
            val imageUrl = img?.let { it.attr("src").ifBlank { it.attr("data-src") } }
                ?.takeIf { !it.contains("tenor.com", ignoreCase = true) }
                .orEmpty()

            GameSummary(
                title = title,
                url = href,
                imageUrl = imageUrl,
                category = category,
                date = post.selectFirst(".entry-date")?.text()?.trim(),
            )
        }

        PageResult(
            games = games,
            currentPage = current,
            totalPages = parseTotalPages(doc, current),
        )
    }

    /** Fetches a repack post and extracts its metadata, screenshots and magnet links. */
    suspend fun fetchGame(url: String): GameDetails = withContext(Dispatchers.Default) {
        val html = http.get(url).bodyAsText()
        val doc = Ksoup.parse(html, url)
        val content = doc.selectFirst(".entry-content")
            ?: doc.selectFirst("article")
            ?: error("Could not find the repack content on the page")
        val title = doc.selectFirst("h1.entry-title")?.text()?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: doc.title().substringBefore(" - FitGirl")
        val imageUrl = doc.head().selectFirst("meta[property=og:image]")?.attr("content")?.trim()
            ?: content.selectFirst("img")?.attr("src")?.trim()

        GameDetails(
            title = title,
            url = url,
            imageUrl = imageUrl,
            magnets = extractMagnets(content, html),
            info = extractInfo(content),
            screenshots = extractScreenshots(content, imageUrl),
        )
    }

    private fun pageUrl(page: Int, query: String?): String {
        val hasQuery = !query.isNullOrBlank()
        // Plain paging uses /page/N/; WordPress search paging uses ?s=...&paged=N
        val path = if (page > 1 && !hasQuery) "page/$page/" else ""
        return URLBuilder("$BASE_URL/$path").apply {
            if (hasQuery) {
                parameters.append("s", query.trim())
                if (page > 1) parameters.append("paged", page.toString())
            }
        }.buildString()
    }

    private fun parseTotalPages(doc: Document, current: Int): Int {
        var max = current
        doc.select(".pagination .page-numbers, .paging-navigation .page-numbers, .nav-links .page-numbers")
            .forEach { el ->
                el.text().trim().toIntOrNull()?.let { max = maxOf(max, it) }
            }
        if (max <= current) {
            val nextHref = doc.selectFirst("a.next[href], link[rel=next][href]")?.attr("href").orEmpty()
            val found = PAGE_NUMBER.find(nextHref) ?: PAGED_PARAM.find(nextHref)
            found?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { max = maxOf(max, it) }
        }
        if (max == current && doc.selectFirst("a.next.page-numbers, a.next[href]") != null) {
            max = current + 1
        }
        return max
    }

    private fun extractMagnets(content: Element, rawHtml: String): List<MagnetLink> {
        val found = LinkedHashMap<String, MagnetLink>()

        content.select("a[href]").forEach { a ->
            val href = a.attr("href").trim()
            if (!href.startsWith("magnet:", ignoreCase = true)) return@forEach
            val hash = MAGNET_HASH.find(href)?.groupValues?.get(1)?.lowercase() ?: return@forEach
            val source = closestLi(a)?.text()?.substringBefore("|")?.trim()
                ?.takeIf { it.isNotEmpty() && it.length <= 60 }
            found.putIfAbsent(hash, MagnetLink(href, hash, source))
        }

        // Fallback in case the site embeds magnet URIs outside of <a href>.
        if (found.isEmpty()) {
            MAGNET_ANY.findAll(rawHtml).forEach { match ->
                val magnet = match.value.replace("&amp;", "&")
                val hash = MAGNET_HASH.find(magnet)?.groupValues?.get(1)?.lowercase() ?: return@forEach
                found.putIfAbsent(hash, MagnetLink(magnet, hash, null))
            }
        }
        return found.values.toList()
    }

    private fun closestLi(element: Element): Element? {
        var node = element.parent()
        while (node != null && !node.tagName().equals("li", ignoreCase = true)) {
            node = node.parent()
        }
        return node
    }

    private fun extractInfo(content: Element): Map<String, String> {
        val info = LinkedHashMap<String, String>()
        plainTextWithBreaks(content).lineSequence().forEach { line ->
            val match = INFO_LINE.find(line.trim()) ?: return@forEach
            info[match.groupValues[1].trim()] = match.groupValues[2].trim()
        }
        return info
    }

    private fun plainTextWithBreaks(content: Element): String {
        return content.html().take(6000)
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("</(p|div|li|h[1-6])>"), "\n")
            .replace(Regex("<[^>]+>"), "")
            .replace("&#038;", "&")
            .replace("&amp;", "&")
            .replace("&#8211;", "–")
            .replace("&#8217;", "’")
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    private fun extractScreenshots(content: Element, primaryImage: String?): List<String> {
        return content.select("img")
            .map { it.attr("src").trim() }
            .filter { src ->
                src.startsWith("http") &&
                    src != primaryImage &&
                    (src.contains("riotpixels", ignoreCase = true) || src.contains("steamstatic", ignoreCase = true))
            }
            .distinct()
            .take(6)
    }
}
