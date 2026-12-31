package dev.arcana.wioshort

import com.lagradost.cloudstream3.*
import android.os.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import okhttp3.Interceptor

class WioShortProvider : MainAPI() {
    override var name = "(Arcana Drama) WioShort"
    override var mainUrl = "https://wiojelt.github.io"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val BACKEND_URL = "https://api.movim.pro"
        const val MOVIM_UA = "Dalvik/2.1.0 (Linux; U; Android; MssStudio-MSPlayer/1.10.0)"
        const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }

    override val mainPage = mainPageOf(
        "new" to "Yeni Eklenen Diziler",
        "popular" to "Popüler Diziler",
        "dubbed" to "Türkçe Dublaj Diziler",
        "subbed" to "Türkçe Altyazılı Diziler",
        "all" to "Tüm Dikey Diziler"
    )

    data class ShortItem(
        val id: String,
        val title: String,
        val subtitle: String,
        val pageName: String,
        val sheetId: String,
        val imageUrl: String
    )

    private val catalogueLock = Mutex()
    private var loadedAt = 0L
    private var bootstrap: Triple<List<ShortItem>, List<ShortItem>, List<ShortItem>>? = null
    private val catalogue = linkedMapOf<String, ShortItem>()
    private val cursors = mutableSetOf<String>()
    private var cursor: String? = null
    private var pages = 0
    private var exhausted = false

    private fun parseItem(json: JSONObject): ShortItem? {
        val id = json.optString("id")
        val title = json.optString("title")
        val subtitle = json.optString("subtitle")
        val pageName = json.optString("pageName")
        val sheetId = json.optString("sheetId")
        val imageUrl = json.optString("imageUrl")
        if (id.isBlank() && pageName.isBlank()) return null
        if (pageName.contains("photofunny.org", ignoreCase = true)) return null
        return ShortItem(id, title, subtitle, pageName, sheetId, imageUrl)
    }

    private suspend fun fetchBootstrap(): Triple<List<ShortItem>, List<ShortItem>, List<ShortItem>> {
        val root = try {
            val response = app.get("$BACKEND_URL/v1/bootstrap", headers = mapOf("User-Agent" to MOVIM_UA), timeout = 15L).text
            JSONObject(response)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            return Triple(emptyList(), emptyList(), emptyList())
        }
        val newArr = root.optJSONArray("new") ?: org.json.JSONArray()
        val popArr = root.optJSONArray("popular") ?: org.json.JSONArray()
        val allObj = root.optJSONObject("all")
        val allArr = allObj?.optJSONArray("items") ?: org.json.JSONArray()

        val newList = (0 until newArr.length()).mapNotNull { parseItem(newArr.getJSONObject(it)) }
        val popList = (0 until popArr.length()).mapNotNull { parseItem(popArr.getJSONObject(it)) }
        val allList = (0 until allArr.length()).mapNotNull { parseItem(allArr.getJSONObject(it)) }

        return Triple(newList, popList, allList)
    }

    private fun append(items: List<ShortItem>) {
        for (item in items) catalogue.putIfAbsent(item.id.ifBlank { item.pageName }, item)
    }

    // All rows share the same cursor. Stop as soon as the requested row has a lookahead item.
    private suspend fun catalogueRow(key: String, needed: Int): List<ShortItem> = catalogueLock.withLock {
        if (bootstrap == null || SystemClock.elapsedRealtime() - loadedAt >= 900_000L) {
            val seed = fetchBootstrap()
            catalogue.clear()
            cursors.clear()
            cursor = null
            exhausted = false
            pages = 0
            append(seed.first)
            append(seed.second)
            append(seed.third)
            bootstrap = seed
            loadedAt = SystemClock.elapsedRealtime()
        }
        val seed = checkNotNull(bootstrap)
        if (key == "new") return@withLock seed.first
        if (key == "popular") return@withLock seed.second

        fun matches(item: ShortItem): Boolean {
            val label = when (key) {
                "dubbed" -> "dublaj"
                "subbed" -> "altyaz"
                else -> return true
            }
            return item.subtitle.contains(label, true) || item.title.contains(label, true)
        }

        var count = catalogue.values.count(::matches)
        while (count < needed && !exhausted && pages < 25) {
            val url = "$BACKEND_URL/v1/series" + (cursor?.let { "?cursor=$it" } ?: "")
            val root = try {
                JSONObject(app.get(url, headers = mapOf("User-Agent" to MOVIM_UA), timeout = 10L).text)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            val items = root.optJSONArray("items") ?: break
            append((0 until items.length()).mapNotNull { items.optJSONObject(it)?.let(::parseItem) })
            pages++
            count = catalogue.values.count(::matches)
            val next = root.optString("nextCursor").takeIf { it.isNotBlank() }
            exhausted = items.length() == 0 || !root.optBoolean("hasMore") || next == null || !cursors.add(next)
            cursor = next
        }
        if (catalogue.isEmpty()) bootstrap = null
        catalogue.values.filter(::matches)
    }

    private suspend fun loadAllCatalogue() = catalogueRow("all", Int.MAX_VALUE)

    private fun toSearchResponse(item: ShortItem): SearchResponse {
        val displayTitle = if (item.subtitle.isNotBlank()) "${item.title} (${item.subtitle})" else item.title
        val internalUrl = "wioshort://${item.id}?sheetId=${URLEncoder.encode(item.sheetId, "UTF-8")}&pageName=${URLEncoder.encode(item.pageName, "UTF-8")}&title=${URLEncoder.encode(item.title, "UTF-8")}&image=${URLEncoder.encode(item.imageUrl, "UTF-8")}"
        return newTvSeriesSearchResponse(displayTitle, internalUrl, TvType.AsianDrama) {
            this.posterUrl = item.imageUrl
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val single = request.data == "new" || request.data == "popular"
        if (page < 1 || (single && page > 1)) return newHomePageResponse(request.name, emptyList(), false)
        val start = (page - 1) * 20
        val row = catalogueRow(request.data, start + 21)
        val items = if (single) row else row.drop(start).take(20)
        return newHomePageResponse(request.name, items.map(::toSearchResponse), !single && row.size > start + 20)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim().lowercase()
        if (q.isBlank()) return emptyList()
        val all = loadAllCatalogue()
        return all.filter {
            it.title.lowercase().contains(q) || it.subtitle.lowercase().contains(q) || it.pageName.lowercase().contains(q)
        }.map { toSearchResponse(it) }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    private fun parseCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        var inQuotes = false
        val sb = StringBuilder()
        for (ch in line) {
            if (ch == '\"') {
                inQuotes = !inQuotes
            } else if (ch == ',' && !inQuotes) {
                result.add(sb.toString().trim())
                sb.clear()
            } else {
                sb.append(ch)
            }
        }
        result.add(sb.toString().trim())
        return result
    }

    override suspend fun load(url: String): LoadResponse? {
        val queryPart = url.substringAfter("?", "")
        val params = if (queryPart.isNotBlank()) {
            queryPart.split("&").associate {
                val kv = it.split("=", limit = 2)
                val k = kv.getOrNull(0) ?: ""
                val v = kv.getOrNull(1) ?: ""
                k to URLDecoder.decode(v, "UTF-8")
            }
        } else emptyMap()

        val seriesId = url.removePrefix("wioshort://").substringBefore("?")
        var sheetId = params["sheetId"] ?: ""
        var pageName = params["pageName"] ?: ""
        var title = params["title"] ?: ""
        var image = params["image"] ?: ""

        if (sheetId.isBlank() && pageName.isBlank() && seriesId.isNotBlank()) {
            val item = loadAllCatalogue().find { it.id == seriesId }
            if (item != null) {
                sheetId = item.sheetId
                pageName = item.pageName
                title = item.title
                image = item.imageUrl
            }
        }

        if (title.isBlank()) title = "WioShort Dizi"

        if (sheetId.isBlank() && pageName.startsWith("http")) {
            return newMovieLoadResponse(title, "wioshort://$seriesId", TvType.Movie, pageName) {
                this.posterUrl = image
            }
        }

        if (sheetId.isBlank() || pageName.isBlank()) return null

        val gvizUrl = "https://docs.google.com/spreadsheets/d/$sheetId/gviz/tq?tqx=out:csv&range=A:B&sheet=${URLEncoder.encode(pageName, "UTF-8")}"
        val csvText = runCatching {
            app.get(gvizUrl, headers = mapOf("User-Agent" to WEB_UA), timeout = 15L).text
        }.getOrNull() ?: return null

        val episodes = mutableListOf<Episode>()
        val lines = csvText.lines()
        var epIndex = 1
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            val parts = parseCsvLine(trimmed)
            if (parts.size >= 2) {
                val epName = parts[0].trim().removeSurrounding("\"")
                val streamUrl = parts[1].trim().removeSurrounding("\"")
                if (streamUrl.startsWith("http")) {
                    episodes.add(
                        newEpisode(streamUrl) {
                            this.name = epName.ifBlank { "Bölüm $epIndex" }
                            this.episode = epIndex
                            this.season = 1
                        }
                    )
                    epIndex++
                }
            }
        }

        if (episodes.isEmpty()) return null

        return newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
            this.posterUrl = image
            this.plot = "$title - WioShort Türkçe Dikey Dizi ($epIndex Bölüm)"
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val isM3u8 = data.contains(".m3u8")
        callback(
            newExtractorLink(
                source = name,
                name = "$name HD",
                url = data,
                type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = "https://movim.pro/"
                this.headers = mapOf(
                    "User-Agent" to MOVIM_UA,
                    "Referer" to "https://movim.pro/"
                )
                this.quality = Qualities.P720.value
            }
        )
        return true
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor {
        return Interceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", MOVIM_UA)
                .header("Referer", "https://movim.pro/")
                .build()
            chain.proceed(req)
        }
    }
}
