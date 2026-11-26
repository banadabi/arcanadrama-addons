package dev.arcana.dramabox

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Interceptor
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.regex.Pattern

class DramaBoxProvider : MainAPI() {
    override var name = "(Arcana Drama) DramaBox"
    override var mainUrl = "https://www.dramabox.com"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val BACKEND_URL = "https://www.dramabox.com"
        private const val APISHORT_URL = "https://apishort.com/v1/dramabox"
        private const val DD_URL = "https://dramadunyam.com"
        const val DRAMA_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        private val API_KEY: String get() = BuildConfig.DRAMABOX_APISHORT_KEY

        private fun fixCover(url: String): String {
            val trimmed = url.trim()
            if (trimmed.isBlank()) return ""
            return if (trimmed.startsWith("/")) "$DD_URL$trimmed" else trimmed
        }

        private fun extractNextProps(html: String): JSONObject? {
            return try {
                val pattern = Pattern.compile("<script id=[\"']__NEXT_DATA__[\"'][^>]*>(.*?)</script>")
                val matcher = pattern.matcher(html)
                if (matcher.find()) {
                    val jsonStr = matcher.group(1) ?: return null
                    JSONObject(jsonStr).optJSONObject("props")?.optJSONObject("pageProps")
                } else null
            } catch (_: Exception) {
                null
            }
        }
    }

    @Volatile
    private var biletCookie: String? = null
    @Volatile
    private var biletTimestamp: Long = 0L
    private val biletMutex = Mutex()

    private suspend fun ensureTicket(force: Boolean = false) {
        biletMutex.withLock {
            if (!force && biletCookie != null && (System.currentTimeMillis() - biletTimestamp < 10 * 3600 * 1000L)) {
                return@withLock
            }
            try {
                val res = app.get(
                    "$DD_URL/api/config",
                    headers = mapOf(
                        "User-Agent" to DRAMA_UA,
                        "Referer" to "$DD_URL/"
                    ),
                    timeout = 15L
                )
                val cookieVal = res.cookies["dd_bilet"]?.let { "dd_bilet=$it" }
                    ?: res.headers["Set-Cookie"]?.split(";")?.firstOrNull { it.trim().startsWith("dd_bilet=") }?.trim()
                if (!cookieVal.isNullOrBlank()) {
                    biletCookie = cookieVal
                    biletTimestamp = System.currentTimeMillis()
                }
            } catch (_: Exception) {}
        }
    }

    private suspend fun safeApiCall(path: String, retryOn412: Boolean = true): String? {
        ensureTicket()
        val url = if (path.startsWith("http")) path else "$DD_URL$path"
        val headers = mutableMapOf(
            "User-Agent" to DRAMA_UA,
            "Referer" to "$DD_URL/"
        )
        biletCookie?.let { headers["Cookie"] = it }
        return try {
            val res = app.get(url, headers = headers, timeout = 20L)
            if (res.code == 412 && retryOn412) {
                ensureTicket(force = true)
                val retryHeaders = mutableMapOf(
                    "User-Agent" to DRAMA_UA,
                    "Referer" to "$DD_URL/"
                )
                biletCookie?.let { retryHeaders["Cookie"] = it }
                val retryRes = app.get(url, headers = retryHeaders, timeout = 20L)
                if (retryRes.isSuccessful) retryRes.text else null
            } else if (res.isSuccessful) {
                res.text
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    override val mainPage = mainPageOf(
        "browse:0" to "Sizin İçin Seçilenler ✨",
        "browse:10087" to "CEO & Zengin Patron",
        "browse:10183" to "İntikam & Hesaplaşma",
        "browse:10088" to "Kurtadam & Doğaüstü",
        "browse:10089" to "Mafia & Güç Savaşları",
        "browse:10104" to "Yasak Aşk & Romantik",
        "browse:10068" to "Evlilik & Sahte Aşk",
        "browse:10074" to "Hesaplaşma & Dönüş",
        "browse:10200" to "Süper Güçler & Fantastik",
        "browse:10070" to "Milyarder & Gizli Kimlik",
        "browse:10099" to "Külkedisi Masalları",
        "browse:10182" to "Zaman Yolculuğu",
        "dd_dubbed" to "Türkçe Dublaj Diziler 🇹🇷",
        "dd_latest" to "Yeni Eklenen Diziler 🆕"
    )

    private fun resolveCategoryId(key: String): String {
        return when (key) {
            "tr_foryou", "browse:0", "browse:268" -> "0"
            "browse:269", "browse:10087" -> "10087"
            "browse:260", "browse:10183" -> "10183"
            "browse:534", "browse:10088" -> "10088"
            "browse:563", "browse:10089" -> "10089"
            "browse:161", "browse:10104" -> "10104"
            "browse:250", "browse:10068" -> "10068"
            "browse:271", "browse:10074" -> "10074"
            "browse:286", "browse:10200" -> "10200"
            "browse:258", "browse:10070" -> "10070"
            "browse:566", "browse:10099" -> "10099"
            "browse:278", "browse:10182" -> "10182"
            "browse:248" -> "10105"
            else -> key.removePrefix("browse:")
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = mutableListOf<SearchResponse>()
        var hasNext = false

        if (request.data.startsWith("browse:") || request.data == "tr_foryou" || request.data.startsWith("tr_browse:")) {
            val catId = resolveCategoryId(request.data)
            val targetUrl = if (catId != "0") {
                if (page > 1) "$BACKEND_URL/tr/browse/$catId/$page" else "$BACKEND_URL/tr/browse/$catId"
            } else {
                if (page > 1) "$BACKEND_URL/tr/browse/0/$page" else "$BACKEND_URL/tr/browse"
            }

            val html = runCatching {
                app.get(
                    targetUrl,
                    headers = mapOf(
                        "User-Agent" to DRAMA_UA,
                        "Referer" to "$BACKEND_URL/tr"
                    ),
                    timeout = 15L
                ).text
            }.getOrNull()

            if (!html.isNullOrBlank()) {
                val props = extractNextProps(html)
                val bookList = props?.optJSONArray("bookList")
                if (bookList != null && bookList.length() > 0) {
                    for (i in 0 until bookList.length()) {
                        val it = bookList.optJSONObject(i) ?: continue
                        val bId = it.optString("bookId").ifBlank { it.optString("action") }
                        val bName = it.optString("bookName").ifBlank { it.optString("name") }
                        val cover = it.optString("cover")
                        if (bId.isNotBlank() && bName.isNotBlank()) {
                            val encTitle = URLEncoder.encode(bName, "UTF-8")
                            items.add(
                                newTvSeriesSearchResponse(bName, "dbox://$bId?title=$encTitle", TvType.AsianDrama) {
                                    this.posterUrl = cover
                                }
                            )
                        }
                    }
                    val totalPages = props.optInt("pages", 1)
                    hasNext = page < totalPages
                }
            }
        }

        // Supplementary / Fallback: DramaDünyam
        if (items.size < 6 || request.data.startsWith("dd_")) {
            val queryParam = when (request.data) {
                "dd_dubbed" -> "q=dublaj&page=$page"
                "dd_latest" -> "page=${page + 2}"
                "browse:10087", "browse:269" -> "q=ceo&page=$page"
                "browse:10183", "browse:260" -> "tag=i-ntikam&page=$page"
                "browse:10088", "browse:534" -> "tag=dogaustu&page=$page"
                "browse:10089", "browse:563" -> "q=mafya&page=$page"
                "browse:10104", "browse:161" -> "tag=romantik&page=$page"
                "browse:10068", "browse:250" -> "q=koca&page=$page"
                "browse:10074", "browse:271" -> "tag=karsi-atak&page=$page"
                "browse:10200", "browse:286" -> "tag=fantastik&page=$page"
                "browse:10070", "browse:258" -> "q=varis&page=$page"
                "browse:10099", "browse:566" -> "tag=masum-kiz&page=$page"
                else -> {
                    val offset = (request.data.hashCode().let { if (it < 0) -it else it } % 10) + 1
                    "page=${page + offset}"
                }
            }

            val text = safeApiCall("/api/series?platform=DramaBox&$queryParam&limit=24")
            val ddJson = runCatching { JSONObject(text ?: "") }.getOrNull()
            val ddData = ddJson?.optJSONArray("data")
            if (ddData != null) {
                for (i in 0 until ddData.length()) {
                    val it = ddData.optJSONObject(i) ?: continue
                    val id = it.optString("id")
                    val title = it.optString("title")
                    val cover = fixCover(it.optString("cover_image").ifBlank { it.optString("cover") })
                    val totalEp = it.optInt("total_episodes", it.optInt("available_episodes", 1))
                    if (id.isNotBlank() && title.isNotBlank()) {
                        items.add(
                            newTvSeriesSearchResponse(title, "ddbox://$id?ep=$totalEp", TvType.AsianDrama) {
                                this.posterUrl = cover
                            }
                        )
                    }
                }
            }
        }

        val distinct = items.distinctBy { it.name.trim().lowercase() }
        return newHomePageResponse(request.name, distinct, hasNext && distinct.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        val results = mutableListOf<SearchResponse>()

        // 1. Search via DramaDünyam
        val ddText = safeApiCall("/api/series?platform=DramaBox&q=${URLEncoder.encode(q, "UTF-8")}&limit=30")
            ?: safeApiCall("/api/series?q=${URLEncoder.encode(q, "UTF-8")}&limit=30")

        val ddJson = runCatching { JSONObject(ddText ?: "") }.getOrNull()
        val ddArr = ddJson?.optJSONArray("data") ?: ddJson?.optJSONArray("series")
        if (ddArr != null) {
            for (i in 0 until ddArr.length()) {
                val it = ddArr.optJSONObject(i) ?: continue
                val id = it.optString("id")
                val title = it.optString("title")
                val cover = fixCover(it.optString("cover_image").ifBlank { it.optString("cover") })
                val totalEp = it.optInt("total_episodes", it.optInt("available_episodes", 1))
                if (id.isNotBlank() && title.isNotBlank()) {
                    results.add(
                        newTvSeriesSearchResponse(title, "ddbox://$id?ep=$totalEp", TvType.AsianDrama) {
                            this.posterUrl = cover
                        }
                    )
                }
            }
        }

        // 2. APIShort Search Fallback if DramaDünyam yielded nothing
        if (results.isEmpty()) {
            val searchJsonStr = runCatching {
                app.get(
                    "$APISHORT_URL/api/dramabox/search?query=${URLEncoder.encode(q, "UTF-8")}&lang=tr",
                    headers = mapOf("User-Agent" to DRAMA_UA, "X-API-Key" to API_KEY),
                    timeout = 10L
                ).text
            }.getOrNull()

            if (!searchJsonStr.isNullOrBlank() && !searchJsonStr.contains("Rate limit exceeded")) {
                val root = runCatching { JSONObject(searchJsonStr) }.getOrNull()
                val arr = root?.optJSONArray("items") ?: root?.optJSONArray("data")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val bId = obj.optString("bookId")
                        val bName = obj.optString("bookName")
                        val cover = obj.optString("coverWap").ifBlank { obj.optString("cover") }
                        if (bId.isNotBlank() && bName.isNotBlank()) {
                            results.add(
                                newTvSeriesSearchResponse(bName, "dbox://$bId?title=${URLEncoder.encode(bName, "UTF-8")}", TvType.AsianDrama) {
                                    this.posterUrl = cover
                                }
                            )
                        }
                    }
                }
            }
        }

        return results.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val episodes = mutableListOf<Episode>()
        var title = "DramaBox Dizi"
        var cover = ""
        var plot = ""

        if (url.startsWith("ddbox://")) {
            val seriesId = url.substringAfter("ddbox://").substringBefore("?").trim('/')
            val detailText = safeApiCall("/api/series/$seriesId")
            val docJson = runCatching { JSONObject(detailText ?: "") }.getOrNull()

            if (docJson != null) {
                title = docJson.optString("title").trim().ifBlank { title }
                cover = fixCover(docJson.optString("cover_image").ifBlank { docJson.optString("cover") })
                plot = docJson.optString("description")
                val count = docJson.optInt("available_episodes").takeIf { it > 0 }
                    ?: docJson.optInt("total_episodes").takeIf { it > 0 }
                    ?: 30

                for (epNum in 1..count) {
                    episodes.add(
                        newEpisode("ddplay:$seriesId:$epNum") {
                            this.name = "$epNum. Bölüm"
                            this.episode = epNum
                            this.season = 1
                            this.posterUrl = cover
                        }
                    )
                }
            }
        } else {
            val bookId = when {
                url.contains("dbox://") -> url.substringAfter("dbox://").substringBefore("?").trim('/')
                url.contains("dboxdrama://") -> url.substringAfter("dboxdrama://").substringBefore("?").trim('/')
                url.contains("/video/") -> url.substringAfter("/video/").substringBefore("?").trim('/')
                else -> url.substringAfterLast("/").substringBefore("?").trim('/')
            }
            if (bookId.isBlank()) return null

            val urlTitle = if (url.contains("title=")) {
                runCatching { URLDecoder.decode(url.substringAfter("title=").substringBefore("&"), "UTF-8") }.getOrNull()
            } else null

            // 1. Fetch DramaBox official video metadata
            var matchedDdId: String? = null
            var totalChaptersCount = 0

            val html = runCatching {
                app.get(
                    "$BACKEND_URL/video/$bookId",
                    headers = mapOf(
                        "User-Agent" to DRAMA_UA,
                        "Referer" to "$BACKEND_URL/tr"
                    ),
                    timeout = 15L
                ).text
            }.getOrNull()

            if (!html.isNullOrBlank()) {
                val props = extractNextProps(html)
                if (props != null) {
                    val bookInfo = props.optJSONObject("bookInfo")
                    title = bookInfo?.optString("bookName")?.ifBlank { urlTitle ?: title } ?: (urlTitle ?: title)
                    cover = bookInfo?.optString("cover") ?: ""
                    plot = bookInfo?.optString("introduction") ?: ""

                    val chapterList = props.optJSONArray("chapterList")
                    if (chapterList != null) {
                        totalChaptersCount = chapterList.length()
                    }
                }
            }

            if (title == "DramaBox Dizi" && !urlTitle.isNullOrBlank()) {
                title = urlTitle
            }

            // Clean title for matching (remove (Dublajlı), brackets, etc.)
            val cleanTitle = title.replace(Regex("""\(.*?\)|\[.*?\]"""), "").trim()

            // 2. Cross-reference DramaDünyam for 100% unlocked full episodes
            if (cleanTitle.isNotBlank()) {
                val ddSearchText = safeApiCall("/api/series?q=${URLEncoder.encode(cleanTitle, "UTF-8")}&limit=5")
                val ddSearchJson = runCatching { JSONObject(ddSearchText ?: "") }.getOrNull()
                val ddMatches = ddSearchJson?.optJSONArray("data")
                if (ddMatches != null && ddMatches.length() > 0) {
                    val firstMatch = ddMatches.optJSONObject(0)
                    if (firstMatch != null) {
                        matchedDdId = firstMatch.optString("id")
                        val ddEpCount = firstMatch.optInt("available_episodes").takeIf { it > 0 }
                            ?: firstMatch.optInt("total_episodes").takeIf { it > 0 }
                        if (ddEpCount != null && ddEpCount > totalChaptersCount) {
                            totalChaptersCount = ddEpCount
                        }
                        if (cover.isBlank()) {
                            cover = fixCover(firstMatch.optString("cover_image").ifBlank { firstMatch.optString("cover") })
                        }
                    }
                }
            }

            val finalCount = if (totalChaptersCount > 0) totalChaptersCount else 50

            if (!matchedDdId.isNullOrBlank()) {
                for (epNum in 1..finalCount) {
                    episodes.add(
                        newEpisode("ddplay:$matchedDdId:$epNum") {
                            this.name = "$epNum. Bölüm"
                            this.episode = epNum
                            this.season = 1
                            this.posterUrl = cover
                        }
                    )
                }
            } else {
                // Secondary fallback: Direct MP4 from chapterList if present
                if (!html.isNullOrBlank()) {
                    val props = extractNextProps(html)
                    val chapterList = props?.optJSONArray("chapterList")
                    if (chapterList != null && chapterList.length() > 0) {
                        for (i in 0 until chapterList.length()) {
                            val ch = chapterList.getJSONObject(i)
                            val mp4Url = ch.optString("mp4")
                            if (mp4Url.isNotBlank() && mp4Url.startsWith("http")) {
                                val epName = ch.optString("name").ifBlank { "Bölüm ${i + 1}" }
                                episodes.add(
                                    newEpisode(mp4Url) {
                                        this.name = epName
                                        this.episode = i + 1
                                        this.season = 1
                                        this.posterUrl = ch.optString("cover").ifBlank { cover }
                                    }
                                )
                            }
                        }
                    }
                }

                // If still empty, check APIShort as deep fallback
                if (episodes.isEmpty()) {
                    val episodesJsonStr = runCatching {
                        app.get(
                            "$APISHORT_URL/api/dramabox/allepisode?bookId=$bookId",
                            headers = mapOf("User-Agent" to DRAMA_UA, "X-API-Key" to API_KEY),
                            timeout = 20L
                        ).text
                    }.getOrNull()

                    if (!episodesJsonStr.isNullOrBlank() && !episodesJsonStr.contains("Rate limit exceeded")) {
                        val epArr = runCatching { JSONArray(episodesJsonStr) }.getOrNull()
                        if (epArr != null) {
                            for (i in 0 until epArr.length()) {
                                val epObj = epArr.optJSONObject(i) ?: continue
                                val streamUrl = epObj.optString("videoUrl720").ifBlank {
                                    epObj.optString("videoUrl").ifBlank { epObj.optString("videoUrl1080") }
                                }
                                if (streamUrl.isNotBlank() && streamUrl.startsWith("http")) {
                                    val epName = epObj.optString("chapterName").ifBlank { "Bölüm ${i + 1}" }
                                    val epIdx = epObj.optInt("chapterIndex", i) + 1
                                    episodes.add(
                                        newEpisode(streamUrl) {
                                            this.name = epName
                                            this.episode = epIdx
                                            this.season = 1
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (episodes.isEmpty()) return null

        return newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
            this.posterUrl = cover
            this.plot = plot.ifBlank { "$title - DramaBox Dikey Kısa Dizi (${episodes.size} Bölüm)" }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (data.startsWith("ddplay:")) {
            val parts = data.removePrefix("ddplay:").split(":")
            val seriesId = parts.getOrNull(0) ?: return false
            val epNum = parts.getOrNull(1)?.toIntOrNull() ?: 1

            var playText = safeApiCall("/play/$seriesId/$epNum") ?: return false
            var attempts = 0
            while (attempts < 3 && (playText.contains("retryable") || playText.contains("yenileniyor") || playText.contains("retry_after"))) {
                val retrySec = runCatching { JSONObject(playText).optLong("retry_after", 2L) }.getOrDefault(2L).coerceIn(1L, 5L)
                delay(retrySec * 1000L)
                playText = safeApiCall("/play/$seriesId/$epNum") ?: break
                attempts++
            }

            val playJson = runCatching { JSONObject(playText) }.getOrNull() ?: return false
            var streamUrl = playJson.optString("url")
            if (streamUrl.isBlank()) return false
            if (streamUrl.startsWith("/")) streamUrl = "$DD_URL$streamUrl"

            // Subtitles
            val subsArr = playJson.optJSONArray("altyazilar")
            if (subsArr != null) {
                for (i in 0 until subsArr.length()) {
                    val sObj = subsArr.optJSONObject(i) ?: continue
                    val dil = sObj.optString("dil", "TR")
                    val src = sObj.optString("src")
                    if (src.isNotBlank()) {
                        val label = when (dil.uppercase()) {
                            "TR" -> "Türkçe"
                            "EN" -> "English"
                            else -> dil
                        }
                        subtitleCallback(newSubtitleFile(label, src))
                    }
                }
            }

            val isHls = playJson.optString("type").equals("hls", ignoreCase = true) || streamUrl.contains(".m3u8")
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name HD (TR)",
                    url = streamUrl,
                    type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = "$DD_URL/"
                    this.quality = Qualities.P720.value
                    this.headers = mapOf(
                        "User-Agent" to DRAMA_UA,
                        "Referer" to "$DD_URL/"
                    )
                }
            )
            return true
        }

        if (!data.startsWith("http")) return false
        val isM3u8 = data.contains(".m3u8")
        callback(
            newExtractorLink(
                source = name,
                name = "$name HD",
                url = data,
                type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = "$BACKEND_URL/"
                this.quality = Qualities.P720.value
                this.headers = mapOf(
                    "User-Agent" to DRAMA_UA,
                    "Referer" to "$BACKEND_URL/"
                )
            }
        )
        return true
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor {
        return Interceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", DRAMA_UA)
                .header("Referer", "$DD_URL/")
                .build()
            chain.proceed(req)
        }
    }
}
