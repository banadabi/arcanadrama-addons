package dev.arcana.shotshort

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID

class ShotShortProvider : MainAPI() {
    override var name = "(Arcana Drama) ShotShort"
    override var mainUrl = "https://dramapi.mediaradiance.com"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val SIGN_CODE = "549586425795197647284a19129c8086"
        private const val PACKAGE_ID = "5"
        private const val APP_PKG = "com.mediaradiance.shotshort"
        private const val VERSION = "2.12.4"
        private const val USER_AGENT = "ShotShort/2.12.4(Android;Pixel 6;13)"
        private const val DD_URL = "https://dramadunyam.com"
        private const val DRAMA_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        private var currentToken: String = ""
        private var deviceUuid: String = UUID.randomUUID().toString()

        @Volatile
        private var ddCookie: String? = null
    }

    private suspend fun getDDCookie(): String? {
        if (!ddCookie.isNullOrBlank()) return ddCookie
        return runCatching {
            val res = app.get("$DD_URL/api/config", headers = mapOf("User-Agent" to DRAMA_UA))
            val setCookie = res.headers["Set-Cookie"]
            val cookiePart = setCookie?.split(";")?.firstOrNull { it.trim().startsWith("dd_bilet=") }?.trim()
            if (!cookiePart.isNullOrBlank()) {
                ddCookie = cookiePart
            }
            cookiePart
        }.getOrNull()
    }

    override val mainPage = mainPageOf(
        "rec_184" to "Popüler & Trend Dramalar",
        "rec_209" to "Western Kısa Diziler",
        "rec_197" to "Yeni Eklenen Diziler",
        "rec_211" to "Asya & Kore Dramaları"
    )

    private fun getBaseHeaders(): MutableMap<String, String> {
        val headers = mutableMapOf(
            "app" to APP_PKG,
            "os" to "1",
            "mobileBrand" to "Google",
            "deviceUuid" to deviceUuid,
            "version" to VERSION,
            "lang" to "en",
            "localSystemLang" to "en",
            "region" to "US",
            "osVersion" to "33",
            "signCode" to SIGN_CODE,
            "packageId" to PACKAGE_ID,
            "User-Agent" to USER_AGENT
        )
        if (currentToken.isNotBlank()) {
            headers["Authorization"] = "Bearer $currentToken"
        }
        return headers
    }

    private suspend fun ensureToken() {
        if (currentToken.isNotBlank()) return
        val url = "$mainUrl/app/login"
        val res = runCatching {
            app.get(url, headers = getBaseHeaders(), timeout = 15000L).text
        }.getOrNull() ?: return

        val json = runCatching { JSONObject(res) }.getOrNull() ?: return
        val data = json.optJSONObject("data")
        val token = data?.optString("accessToken")
        if (!token.isNullOrBlank()) {
            currentToken = token
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        ensureToken()
        val items = mutableListOf<SearchResponse>()
        val recId = request.data.removePrefix("rec_")

        val url = "$mainUrl/app/recommend/pagination?recId=$recId&page=$page&limit=20"
        val res = runCatching {
            app.get(url, headers = getBaseHeaders(), timeout = 15000L).text
        }.getOrNull()

        val json = res?.let { runCatching { JSONObject(it) }.getOrNull() }
        val data = json?.optJSONObject("data")
        val bookList = data?.optJSONArray("bookList")

        if (bookList != null) {
            for (i in 0 until bookList.length()) {
                val item = bookList.optJSONObject(i) ?: continue
                val book = item.optJSONObject("book") ?: continue
                val bookId = book.optInt("bookId", 0)
                val title = book.optString("bookName")
                val cover = book.optString("coverUrl")
                if (bookId > 0 && title.isNotBlank()) {
                    items.add(
                        newTvSeriesSearchResponse(title, "$mainUrl/series/$bookId", TvType.AsianDrama) {
                            this.posterUrl = cover
                        }
                    )
                }
            }
        }

        if (items.isEmpty()) {
            val cookie = getDDCookie()
            val ddHeaders = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) ddHeaders["Cookie"] = cookie

            val ddJson = runCatching {
                val text = app.get("$DD_URL/api/series?page=$page&limit=24", headers = ddHeaders, timeout = 10L).text
                JSONObject(text)
            }.getOrNull()

            val ddData = ddJson?.optJSONArray("data")
            if (ddData != null) {
                for (i in 0 until ddData.length()) {
                    val it = ddData.optJSONObject(i) ?: continue
                    val id = it.optString("id")
                    val title = it.optString("title")
                    val cover = it.optString("cover_image").ifBlank { it.optString("cover") }
                    val totalEp = it.optInt("total_episodes", it.optInt("available_episodes", 1))
                    if (id.isNotBlank() && title.isNotBlank()) {
                        items.add(
                            newTvSeriesSearchResponse(title, "sshotdd://$id?ep=$totalEp", TvType.AsianDrama) {
                                this.posterUrl = cover
                            }
                        )
                    }
                }
            }
        }

        return newHomePageResponse(
            listOf(HomePageList(request.name, items)),
            hasNext = items.size >= 10
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        ensureToken()
        val results = mutableListOf<SearchResponse>()
        val url = "$mainUrl/app/recommend/bits/book/search?searchWord=${URLEncoder.encode(q, "UTF-8")}&page=1&limit=20"

        val res = runCatching {
            app.get(url, headers = getBaseHeaders(), timeout = 15000L).text
        }.getOrNull()

        val json = res?.let { runCatching { JSONObject(it) }.getOrNull() }
        val data = json?.optJSONObject("data")
        val list = data?.optJSONArray("list")

        if (list != null) {
            for (i in 0 until list.length()) {
                val book = list.optJSONObject(i) ?: continue
                val bookId = book.optInt("bookId", 0)
                val title = book.optString("bookName")
                val cover = book.optString("coverUrl")
                if (bookId > 0 && title.isNotBlank()) {
                    results.add(
                        newTvSeriesSearchResponse(title, "$mainUrl/series/$bookId", TvType.AsianDrama) {
                            this.posterUrl = cover
                        }
                    )
                }
            }
        }

        if (results.isEmpty()) {
            val cookie = getDDCookie()
            val ddHeaders = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) ddHeaders["Cookie"] = cookie

            val ddJson = runCatching {
                val text = app.get("$DD_URL/api/series?q=${URLEncoder.encode(q, "UTF-8")}&limit=30", headers = ddHeaders, timeout = 10L).text
                JSONObject(text)
            }.getOrNull()

            val ddData = ddJson?.optJSONArray("data")
            if (ddData != null) {
                for (i in 0 until ddData.length()) {
                    val it = ddData.optJSONObject(i) ?: continue
                    val id = it.optString("id")
                    val title = it.optString("title")
                    val cover = it.optString("cover_image").ifBlank { it.optString("cover") }
                    val totalEp = it.optInt("total_episodes", it.optInt("available_episodes", 1))
                    if (id.isNotBlank() && title.isNotBlank()) {
                        results.add(
                            newTvSeriesSearchResponse(title, "sshotdd://$id?ep=$totalEp", TvType.AsianDrama) {
                                this.posterUrl = cover
                            }
                        )
                    }
                }
            }
        }

        return results
    }

    override suspend fun load(url: String): LoadResponse? {
        if (url.startsWith("sshotdd://")) {
            val seriesId = url.substringAfter("sshotdd://").substringBefore("?").trim('/')
            val cookie = getDDCookie()
            val headers = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

            val detailText = runCatching {
                app.get("$DD_URL/api/series/$seriesId", headers = headers).text
            }.getOrNull()
            val docJson = runCatching { JSONObject(detailText ?: "") }.getOrNull()

            if (docJson != null) {
                val title = docJson.optString("title").trim().ifBlank { "Shot Short" }
                val cover = docJson.optString("cover_image").ifBlank { docJson.optString("cover") }
                val plot = docJson.optString("description")
                val count = docJson.optInt("available_episodes").takeIf { it > 0 }
                    ?: docJson.optInt("total_episodes").takeIf { it > 0 }
                    ?: 30

                val episodes = (1..count).map { epNum ->
                    newEpisode("ddplay:$seriesId:$epNum") {
                        this.name = "$epNum. Bölüm"
                        this.episode = epNum
                        this.season = 1
                        this.posterUrl = cover
                    }
                }
                return newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
                    this.posterUrl = cover
                    this.plot = plot
                }
            }
        }
        ensureToken()
        val bookId = if (url.contains("/series/")) {
            url.substringAfter("/series/").trimEnd('/').toIntOrNull() ?: 0
        } else if (url.startsWith("shotshort://")) {
            url.removePrefix("shotshort://").trimEnd('/').toIntOrNull() ?: 0
        } else {
            url.trimEnd('/').substringAfterLast('/').toIntOrNull() ?: 0
        }

        if (bookId <= 0) return null

        val episodes = mutableListOf<Episode>()
        var title = "Shot Short $bookId"
        var cover = ""
        var page = 1
        var hasMore = true

        while (hasMore && page <= 30) {
            val epUrl = "$mainUrl/app/chapter/list?bookId=$bookId&page=$page&pageSize=10"
            val res = runCatching {
                app.get(epUrl, headers = getBaseHeaders(), timeout = 15000L).text
            }.getOrNull()

            val json = res?.let { runCatching { JSONObject(it) }.getOrNull() }
            val chapterArray = json?.optJSONArray("data")

            if (chapterArray == null || chapterArray.length() == 0) {
                hasMore = false
                break
            }

            for (i in 0 until chapterArray.length()) {
                val ch = chapterArray.optJSONObject(i) ?: continue
                val chOrder = ch.optInt("chapterOrder", episodes.size + 1)
                val chName = ch.optString("chapterName").ifEmpty { "Bölüm $chOrder" }
                val sdUrl = ch.optString("sdUrl")
                val fdUrl = ch.optString("fdUrl")
                val ldUrl = ch.optString("ldUrl")

                val payload = JSONObject().apply {
                    put("bookId", bookId)
                    put("chapterOrder", chOrder)
                    put("sdUrl", sdUrl)
                    put("fdUrl", fdUrl)
                    put("ldUrl", ldUrl)
                }.toString()

                episodes.add(
                    newEpisode(payload) {
                        this.name = chName
                        this.episode = chOrder
                    }
                )
            }

            page++
        }

        return newTvSeriesLoadResponse(
            title,
            "$mainUrl/series/$bookId",
            TvType.AsianDrama,
            episodes
        ) {
            this.posterUrl = cover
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

            val cookie = getDDCookie()
            val headers = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

            val playText = runCatching {
                app.get("$DD_URL/play/$seriesId/$epNum", headers = headers, timeout = 15L).text
            }.getOrNull() ?: return false

            val playJson = runCatching { JSONObject(playText) }.getOrNull() ?: return false
            var streamUrl = playJson.optString("url")
            if (streamUrl.isBlank()) return false
            if (streamUrl.startsWith("/")) streamUrl = "$DD_URL$streamUrl"

            val isHls = playJson.optString("type").equals("hls", ignoreCase = true) || streamUrl.contains(".m3u8")
            callback(
                newExtractorLink(
                    source = name,
                    name = "$name HD",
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

        ensureToken()
        val json = runCatching { JSONObject(data) }.getOrNull() ?: return false
        val bookId = json.optInt("bookId", 0)
        val chapterOrder = json.optInt("chapterOrder", 1)

        var sdUrl = json.optString("sdUrl")
        var fdUrl = json.optString("fdUrl")
        var ldUrl = json.optString("ldUrl")

        // If direct links are missing, fetch preload for this chapter
        if (sdUrl.isBlank() && fdUrl.isBlank() && ldUrl.isBlank()) {
            val preloadUrl = "$mainUrl/app/chapter/preload?bookId=$bookId&chapterOrder=$chapterOrder&limit=1"
            val res = runCatching {
                app.get(preloadUrl, headers = getBaseHeaders(), timeout = 15000L).text
            }.getOrNull()

            val presJson = res?.let { runCatching { JSONObject(it) }.getOrNull() }
            val eps = presJson?.optJSONArray("data")
            if (eps != null && eps.length() > 0) {
                val e0 = eps.optJSONObject(0)
                if (e0 != null) {
                    sdUrl = e0.optString("sdUrl")
                    fdUrl = e0.optString("fdUrl")
                    ldUrl = e0.optString("ldUrl")
                }
            }
        }

        var found = false
        if (sdUrl.isNotBlank() && sdUrl.startsWith("http")) {
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name HD",
                    url = sdUrl,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.P720.value
                    this.headers = mapOf("User-Agent" to USER_AGENT)
                }
            )
            found = true
        }

        if (fdUrl.isNotBlank() && fdUrl.startsWith("http")) {
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name FHD",
                    url = fdUrl,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.P1080.value
                    this.headers = mapOf("User-Agent" to USER_AGENT)
                }
            )
            found = true
        }

        if (ldUrl.isNotBlank() && ldUrl.startsWith("http") && !found) {
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name SD",
                    url = ldUrl,
                    type = ExtractorLinkType.M3U8
                ) {
                    this.quality = Qualities.P480.value
                    this.headers = mapOf("User-Agent" to USER_AGENT)
                }
            )
            found = true
        }

        return found
    }
}
