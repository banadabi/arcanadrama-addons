package dev.arcana.dramabox

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URLEncoder
import org.json.JSONObject

class DramaBoxProvider : MainAPI() {
    override var name = "(Arcana Drama) DramaBox"
    override var mainUrl = "https://www.dramabox.com"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val mainPage = mainPageOf(
        "0" to "Yeni Eklenenler", "10087" to "CEO", "10183" to "İntikam",
        "10088" to "Kurtadam", "10089" to "Çete Lideri", "10104" to "Yasak Aşk",
        "10068" to "Evlilik Aşkı", "10074" to "Karşı Atak", "10200" to "Fantastik",
        "10070" to "Gizli Kimlik", "10099" to "Masum Kız", "10182" to "Zamanda Yolculuk"
    )

    private val idPattern = Regex("[0-9]{8,16}")
    private val webHeaders = mapOf("User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36")
    private suspend fun props(path: String): JSONObject {
        val response = app.get("$mainUrl/tr/$path", headers = webHeaders, referer = "$mainUrl/tr", timeout = 12L)
        val html = response.text
        val marker = html.indexOf("id=\"__NEXT_DATA__\"")
        val start = if (marker >= 0) html.indexOf('>', marker) else -1
        val end = if (start >= 0) html.indexOf("</script>", start) else -1
        if (end <= start) throw ErrorLoadingException("DramaBox sayfa verisi alınamadı (HTTP ${response.code}).")
        return JSONObject(html.substring(start + 1, end)).getJSONObject("props").getJSONObject("pageProps")
    }

    private fun cards(page: JSONObject?): List<SearchResponse> {
        val list = page?.optJSONArray("bookList") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val b = list.optJSONObject(i) ?: return@mapNotNull null
            val id = b.optString("bookId")
            val title = b.optString("bookName").trim()
            if (!idPattern.matches(id) || title.isBlank()) return@mapNotNull null
            newTvSeriesSearchResponse(title, "$mainUrl/tr/drama/$id", TvType.TvSeries) {
                posterUrl = b.optString("cover").ifBlank { b.optString("coverWap") }
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val category = request.data.removePrefix("browse:").toIntOrNull() ?: 0
        val path = when {
            page > 1 -> "browse/$category/$page"
            category > 0 -> "browse/$category"
            else -> "browse"
        }
        val data = props(path).takeIf { it.optInt("pageNo", 1) == page }
        val items = cards(data)
        return newHomePageResponse(request.name, items, items.isNotEmpty() && page < (data?.optInt("pages") ?: 0))
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        return cards(props("search?searchValue=" + URLEncoder.encode(query.trim(), "UTF-8")))
    }
    override suspend fun quickSearch(query: String) = search(query)

    private suspend fun details(id: String): JSONObject? {
        if (!idPattern.matches(id)) return null
        val data = props("drama/$id")
        val book = data.optJSONObject("bookInfo") ?: return null
        return data.takeIf { book.optString("bookId") == id && book.optString("simpleLanguage") == "tr" }
    }

    private fun freeEpisodes(data: JSONObject): Map<Int,String> {
        val list = data.optJSONArray("chapterList") ?: return emptyMap()
        val result = sortedMapOf<Int,String>()
        for (i in 0 until list.length()) {
            val c = list.optJSONObject(i) ?: continue
            val index = c.optInt("index", -1)
            val media = c.optString("mp4")
            if (index < 0 || !c.optBoolean("unlock") || c.optInt("chapterPrice", -1) != 0 ||
                c.optBoolean("m3u8Flag", true) || !media.startsWith("https://hwvideoseo.dramaboxdb.com/")) continue
            result[index + 1] = media
        }
        return result
    }

    override suspend fun load(url: String): LoadResponse? {
        val id = when {
            url.startsWith("$mainUrl/tr/drama/") -> url.substringAfter("/tr/drama/").substringBefore("/")
            url.startsWith("dbox://") -> url.removePrefix("dbox://").substringBefore("?").trim('/')
            else -> return null
        }
        val data = details(id) ?: return null
        val book = data.getJSONObject("bookInfo")
        val eps = freeEpisodes(data).keys.map { number ->
            newEpisode(JSONObject().put("bookId", id).put("number", number).toString()) {
                name = "$number. Bölüm"
                episode = number
                season = 1
            }
        }
        if (eps.isEmpty()) return null
        return newTvSeriesLoadResponse(book.getString("bookName"), url, TvType.TvSeries, eps) {
            posterUrl = book.optString("cover")
            plot = book.optString("introduction")
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
                                   callback: (ExtractorLink) -> Unit): Boolean {
        val payload = runCatching { JSONObject(data) }.getOrNull() ?: return false
        val id = payload.optString("bookId")
        val number = payload.optInt("number")
        if (!idPattern.matches(id) || number <= 0) return false
        val media = freeEpisodes(details(id) ?: return false)[number] ?: return false
        callback(newExtractorLink(source = name, name = name, url = media, type = ExtractorLinkType.VIDEO) {
            referer = "$mainUrl/"
            headers = mapOf("Referer" to "$mainUrl/")
            quality = Qualities.Unknown.value
        })
        return true
    }
}
