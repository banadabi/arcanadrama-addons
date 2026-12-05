package dev.arcana.dramawavetr

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.io.ByteArrayOutputStream
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

class DramaWaveTRProvider : MainAPI() {
    override var name = "(Arcana Drama) WaveTR"
    override var mainUrl = WAVE_ORIGIN
    override var lang = "tr"
    override var supportedTypes = setOf(TvType.TvSeries)
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val mainPage = mainPageOf(
        "dublajli" to "Türkçe Dublaj",
        "altyazili" to "Türkçe Altyazı",
        "yeni" to "Yeni Eklenenler",
        "all" to "Tüm Diziler",
        "daily" to "Günlük Popüler",
        "weekly" to "Haftalık Popüler",
        "monthly" to "Aylık Popüler",
        "yearly" to "Yıllık Popüler",
        "categories" to "Kategoriler"
    )

    private val catalogLock = Mutex()
    private var cachedCatalog: Pair<Long, WaveCatalog>? = null

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page < 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
        return when (request.data) {
            "all" -> pagedShelf(page, request, catalog()?.titles.orEmpty())
            "dublajli" -> pagedShelf(page, request, catalog()?.titles.orEmpty().filter { it.dubbed == true })
            "altyazili" -> pagedShelf(page, request, catalog()?.titles.orEmpty().filter { it.dubbed == false })
            "yeni" -> newTitles(page, request)
            "daily", "weekly", "monthly", "yearly" -> pagedShelf(page, request, catalog()?.ranking(request.data).orEmpty())
            "categories" -> categoryShelves(page)
            else -> newHomePageResponse(request.name, emptyList(), hasNext = false)
        }
    }

    private suspend fun categoryShelves(page: Int): HomePageResponse {
        if (page != 1) return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        val snapshot = catalog() ?: return newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        // One catalogue request supplies all categories. Each host lazily draws the cards in a rail.
        val cards = snapshot.titles.associate { it.slug to card(it) }
        val shelves = snapshot.categories.mapNotNull { category ->
            val members = snapshot.inCategory(category.slug).mapNotNull { cards[it.slug] }
            if (members.isEmpty()) null else HomePageList("Kategori · ${category.name}", members)
        }
        return newHomePageResponse(shelves, hasNext = false)
    }

    private fun pagedShelf(page: Int, request: MainPageRequest, titles: List<WaveTitle>): HomePageResponse {
        val start = (page.toLong() - 1) * PAGE_SIZE
        val items = if (start < titles.size) titles.drop(start.toInt()).take(PAGE_SIZE) else emptyList()
        return newHomePageResponse(request.name, items.map(::card), hasNext = start + PAGE_SIZE < titles.size)
    }

    private suspend fun newTitles(page: Int, request: MainPageRequest): HomePageResponse {
        val document = document("/yeni?page=$page") ?: return newHomePageResponse(request.name, emptyList(), hasNext = false)
        val items = readShelf(document, readCatalog(document))
        val next = document.select(".dw-pagination a[href], link[rel=next][href]").any { anchor ->
            val target = publicHttps(anchor.attr("href"), WAVE_ORIGIN)
            target?.host == SOURCE && target.path == "/yeni" && target.rawQuery == "page=${page.toLong() + 1}"
        }
        return newHomePageResponse(request.name, items.map(::card), hasNext = next)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        if (query.isBlank()) emptyList() else catalog()?.find(query)?.map(::card).orEmpty()

    private suspend fun catalog(): WaveCatalog? = catalogLock.withLock {
        val now = System.currentTimeMillis()
        cachedCatalog?.takeIf { now - it.first in 0 until CACHE_MILLIS }?.second?.let { return@withLock it }
        document("/kategoriler")?.let(::readCatalog)?.also { cachedCatalog = now to it }
    }

    private fun card(item: WaveTitle): SearchResponse = newTvSeriesSearchResponse(
        decoratedTitle(item.title, item.dubbed), "$WAVE_ORIGIN/dizi/${item.slug}", TvType.TvSeries
    ) {
        posterUrl = item.image
    }

    override suspend fun load(url: String): LoadResponse? {
        val slug = wavePath(url, SERIES_PATH)?.groupValues?.get(1) ?: return null
        val detailUrl = "$WAVE_ORIGIN/dizi/$slug"
        val page = document("/dizi/$slug") ?: return null
        val item = readCatalog(page)?.title(slug)
        val title = page.selectFirst("main h1, .dw-ssr-detail h1, h1")?.text()?.takeIf(String::isNotBlank)
            ?: item?.title ?: return null
        val chapters = page.select(".dw-ssr-episodes a[href], .episodes-panel a[href]")
            .mapNotNull { wavePath(it.attr("href"), WATCH_PATH) }
            .filter { it.groupValues[1] == slug }
            .map { it.groupValues[2].toInt() }.distinct().sorted()
        if (chapters.isEmpty()) return null
        val episodes = chapters.map { number ->
            val payload = JSONObject().put("watch", "$WAVE_ORIGIN/izle/$slug/$number")
                .put("dubbed", item?.dubbed).toString()
            newEpisode(payload) {
                name = "$number. Bölüm"
                season = 1
                episode = number
            }
        }
        return newTvSeriesLoadResponse(decoratedTitle(title, item?.dubbed), detailUrl, TvType.TvSeries, episodes) {
            posterUrl = item?.image ?: page.selectFirst(".detail-poster img[src]")?.attr("src")
                ?.let { publicHttps(it, detailUrl)?.toString() }
            plot = page.selectFirst(".dw-ssr-detail .synopsis, meta[name=description]")
                ?.let { if (it.tagName() == "meta") it.attr("content") else it.text() }
            tags = item?.tags ?: page.select(".detail-tags a").eachText()
        }
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val payload = runCatching { JSONObject(data) }.getOrNull() ?: return@withContext false
        val match = wavePath(payload.optString("watch"), WATCH_PATH) ?: return@withContext false
        val (_, slug, episode) = match.groupValues
        val watch = "$WAVE_ORIGIN/izle/$slug/$episode"
        val session = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
        if (read(watch, session, readBody = false) == null) return@withContext false
        val content = read("$WAVE_ORIGIN/service.php?action=play&slug=$slug&episode=$episode", session, referer = watch)
            ?: return@withContext false
        val result = runCatching { JSONObject(content).optJSONObject("episode") }.getOrNull()
            ?: return@withContext false
        if (result.optInt("number") != episode.toInt() || !result.optBoolean("ready")) return@withContext false
        val stream = mediaUri(result.optString("url"), watch) ?: return@withContext false
        val mediaType = when {
            result.optString("type") == "hls" || stream.path.endsWith(".m3u8", true) -> ExtractorLinkType.M3U8
            result.optString("type") == "mp4" || stream.path.endsWith(".mp4", true) -> ExtractorLinkType.VIDEO
            else -> return@withContext false
        }
        val playbackHeaders = buildMap {
            put("Referer", watch)
            System.getProperty("http.agent")?.takeIf(String::isNotBlank)?.let { put("User-Agent", it) }
        }
        result.optJSONArray("subtitles")?.let { tracks ->
            for (index in 0 until tracks.length()) {
                val track = tracks.optJSONObject(index) ?: continue
                val lang = track.optString("lang").takeIf(LANGUAGE::matches) ?: continue
                val subtitle = sequenceOf("url", "src", "file").map { track.optString(it) }
                    .mapNotNull { mediaUri(it, watch) }
                    .firstOrNull { it.path.endsWith(".vtt", true) || it.path.endsWith(".srt", true) } ?: continue
                subtitleCallback(newSubtitleFile(lang, subtitle.toString()) { headers = playbackHeaders })
            }
        }
        val linkName = if (payload.optBoolean("dubbed")) "$name · Türkçe dublaj" else name
        callback(newExtractorLink(name, linkName, stream.toString(), mediaType) {
            referer = watch
            headers = playbackHeaders
        })
        true
    }

    private suspend fun document(path: String): Document? = withContext(Dispatchers.IO) {
        read(WAVE_ORIGIN + path)?.let { Jsoup.parse(it, WAVE_ORIGIN + path) }
    }

    private fun read(
        address: String, session: CookieManager? = null, referer: String? = null, readBody: Boolean = true
    ): String? {
        val target = URI.create(address)
        val connection = target.toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5500
            connection.readTimeout = 5500
            if (referer != null) connection.setRequestProperty("Referer", referer)
            session?.get(target, emptyMap())?.forEach { (header, values) ->
                if (header.equals("Cookie", true) && values.isNotEmpty()) {
                    connection.setRequestProperty(header, values.joinToString("; "))
                }
            }
            if (connection.responseCode != 200) return null
            session?.put(target, connection.headerFields.filterKeys { it != null })
            if (!readBody) return ""
            return connection.inputStream.use { input ->
                val buffer = ByteArray(8192)
                val output = ByteArrayOutputStream()
                var count = input.read(buffer)
                while (count >= 0) {
                    if (output.size() + count > MAX_RESPONSE_BYTES) return null
                    output.write(buffer, 0, count)
                    count = input.read(buffer)
                }
                output.toString(Charsets.UTF_8.name())
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun mediaUri(value: String, base: String): URI? =
        publicHttps(value, base)?.takeIf { it.host in MEDIA_HOSTS && it.rawFragment == null }

    private fun decoratedTitle(title: String, dubbed: Boolean?): String =
        if (dubbed == true && !title.contains("dublaj", true)) "$title (Dublajlı)" else title

    private companion object {
        const val SOURCE = "dramawavetr.com"
        const val CACHE_MILLIS = 8 * 60 * 1000L
        const val MAX_RESPONSE_BYTES = 3 * 1024 * 1024
        const val PAGE_SIZE = 24
        val LANGUAGE = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")
        val MEDIA_HOSTS = setOf(SOURCE, "cdn.dramatr.com")
    }
}
