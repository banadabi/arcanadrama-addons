package dev.arcana.trydrama

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.CloudflareKiller
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class TryDramaProvider : MainAPI() {
    override var name = "(Arcana Drama) TryDrama"
    override var mainUrl = "https://trydrama.net"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val SITE_URL = "https://trydrama.net"
        private const val DD_URL = "https://dramadunyam.com"
        const val DRAMA_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private val DEFAULT_SESSION: String get() = BuildConfig.TRYDRAMA_DEFAULT_SESSION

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

    private var cachedCsrfToken: String? = null
    private val cloudflareKiller by lazy { CloudflareKiller() }
    private val sessionCookies: MutableMap<String, String> = mutableMapOf(
        "trydrama_session" to DEFAULT_SESSION
    )

    private fun getActiveSessionCookie(): String {
        return DEFAULT_SESSION
    }

    private suspend fun getCsrfToken(): String? {
        cachedCsrfToken?.let { return it }
        sessionCookies["trydrama_session"] = getActiveSessionCookie()
        return runCatching {
            val res = app.get(
                "$SITE_URL/api/auth/session",
                headers = mapOf(
                    "User-Agent" to DRAMA_UA,
                    "Origin" to SITE_URL,
                    "Referer" to "$SITE_URL/"
                ),
                cookies = sessionCookies,
                interceptor = cloudflareKiller
            )
            val json = JSONObject(res.text)
            val token = json.optString("csrfToken")
            sessionCookies.putAll(res.cookies)
            if (token.isNotBlank()) {
                cachedCsrfToken = token
                token
            } else null
        }.getOrNull()
    }

    private suspend fun queryApi(name: String, args: JSONArray): JSONObject? {
        val token = getCsrfToken() ?: return null
        sessionCookies["trydrama_session"] = getActiveSessionCookie()
        val body = JSONObject().apply {
            put("name", name)
            put("args", args)
        }.toString()

        val mediaType = "application/json; charset=utf-8".toMediaTypeOrNull()
        val reqBody = okhttp3.RequestBody.create(mediaType, body)

        return runCatching {
            val res = app.post(
                "$SITE_URL/api/query",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "X-CSRF-Token" to token,
                    "User-Agent" to DRAMA_UA,
                    "Origin" to SITE_URL,
                    "Referer" to "$SITE_URL/"
                ),
                cookies = sessionCookies,
                requestBody = reqBody,
                interceptor = cloudflareKiller
            )
            sessionCookies.putAll(res.cookies)
            JSONObject(res.text)
        }.getOrNull()
    }

    override val mainPage = mainPageOf(
        "new" to "Yeni Çıkanlar",
        "popular" to "Popüler Diziler",
        "dubbed" to "Türkçe Dublajlı Diziler",
        "subtitled" to "Türkçe Altyazılı Diziler",
        "shortmax" to "ShortMax Dizileri",
        "dramabox" to "DramaBox Dizileri",
        "netshort" to "NetShort Dizileri",
        "dramabite" to "DramaBite Dizileri",
        "goodshort" to "GoodShort Dizileri",
        "topdrama" to "TopDrama Dizileri",
        "dramawave" to "DramaWave Dizileri",
        "shortbox" to "ShortBox Dizileri"
    )

    private fun fixPosterUrl(url: String?, slug: String): String {
        if (url.isNullOrBlank()) {
            return "$SITE_URL/images/posters/$slug.jpg"
        }
        return if (url.startsWith("http")) url else "$SITE_URL${if (url.startsWith("/")) "" else "/"}$url"
    }

    private fun parseDramaArray(arr: JSONArray, outList: MutableList<SearchResponse>) {
        for (i in 0 until arr.length()) {
            val it = arr.optJSONObject(i) ?: continue
            val slug = it.optString("slug")
            val title = it.optString("title").ifBlank { slug.replace("-", " ") }
            val rawPoster = it.optString("posterUrl")
            val poster = fixPosterUrl(rawPoster, slug)
            val isDubbed = it.optBoolean("isDubbed", false)

            if (slug.isNotBlank()) {
                outList.add(
                    newTvSeriesSearchResponse(
                        if (isDubbed) "$title (Dublaj)" else title,
                        "trdrama://$slug",
                        TvType.AsianDrama
                    ) {
                        this.posterUrl = poster
                    }
                )
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = request.data
        val items = mutableListOf<SearchResponse>()
        var hasNext = false

        when (target) {
            "new" -> {
                if (page == 1) {
                    val res = queryApi("getNewReleases", JSONArray())
                    val arr = res?.optJSONArray("value")
                    arr?.let { parseDramaArray(it, items) }
                }
            }
            "popular" -> {
                if (page == 1) {
                    val res = queryApi("getPopularDramas", JSONArray())
                    val arr = res?.optJSONArray("value")
                    arr?.let { parseDramaArray(it, items) }
                }
            }
            "dubbed" -> {
                val filterObj = JSONObject().put("isDubbed", true)
                val args = JSONArray().put(filterObj).put(page)
                val res = queryApi("getCatalogPage", args)
                val valueObj = res?.optJSONObject("value")
                val arr = valueObj?.optJSONArray("items")
                arr?.let { parseDramaArray(it, items) }
                hasNext = valueObj?.optBoolean("hasMore", false) ?: false
            }
            "subtitled" -> {
                val filterObj = JSONObject().put("isDubbed", false)
                val args = JSONArray().put(filterObj).put(page)
                val res = queryApi("getCatalogPage", args)
                val valueObj = res?.optJSONObject("value")
                val arr = valueObj?.optJSONArray("items")
                arr?.let { parseDramaArray(it, items) }
                hasNext = valueObj?.optBoolean("hasMore", false) ?: false
            }
            else -> {
                val filterObj = JSONObject().put("platform", target)
                val args = JSONArray().put(filterObj).put(page)
                val res = queryApi("getCatalogPage", args)
                val valueObj = res?.optJSONObject("value")
                val arr = valueObj?.optJSONArray("items")
                arr?.let { parseDramaArray(it, items) }
                hasNext = valueObj?.optBoolean("hasMore", false) ?: false
            }
        }

        // Resilient fallback to DramaDünyam catalog when Cloudflare blocks trydrama.net
        if (items.isEmpty()) {
            val cookie = getDDCookie()
            val headers = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

            val queryParam = when (target) {
                "dubbed" -> "q=dublaj"
                "shortmax" -> "platform=ShortMax"
                "dramabox" -> "platform=DramaBox"
                "netshort" -> "platform=NetShort"
                "dramawave" -> "platform=DramaWave"
                "dramabite" -> "platform=DramaBite"
                "goodshort" -> "platform=GoodShort"
                "new" -> "page=$page"
                "popular" -> "page=${page + 1}"
                else -> "page=$page"
            }

            val ddText = runCatching {
                app.get("$DD_URL/api/series?$queryParam&page=$page&limit=24", headers = headers).text
            }.getOrNull()

            val ddJson = runCatching { JSONObject(ddText ?: "") }.getOrNull()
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
                            newTvSeriesSearchResponse(title, "trdramadd://$id?ep=$totalEp", TvType.AsianDrama) {
                                this.posterUrl = cover
                            }
                        )
                    }
                }
                hasNext = items.size >= 24
            }
        }

        return newHomePageResponse(request.name, items, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        val filterObj = JSONObject().put("q", q)
        val args = JSONArray().put(filterObj).put(1)
        val res = queryApi("getCatalogPage", args)
        val valueObj = res?.optJSONObject("value")
        val arr = valueObj?.optJSONArray("items")

        val list = mutableListOf<SearchResponse>()
        arr?.let { parseDramaArray(it, list) }

        if (list.isEmpty()) {
            val cookie = getDDCookie()
            val headers = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

            val ddText = runCatching {
                app.get("$DD_URL/api/series?q=${URLEncoder.encode(q, "UTF-8")}&limit=30", headers = headers).text
            }.getOrNull()

            val ddJson = runCatching { JSONObject(ddText ?: "") }.getOrNull()
            val ddArr = ddJson?.optJSONArray("data") ?: ddJson?.optJSONArray("series")
            if (ddArr != null) {
                for (i in 0 until ddArr.length()) {
                    val it = ddArr.optJSONObject(i) ?: continue
                    val id = it.optString("id")
                    val title = it.optString("title")
                    val cover = it.optString("cover_image").ifBlank { it.optString("cover") }
                    val totalEp = it.optInt("total_episodes", it.optInt("available_episodes", 1))
                    if (id.isNotBlank() && title.isNotBlank()) {
                        list.add(
                            newTvSeriesSearchResponse(title, "trdramadd://$id?ep=$totalEp", TvType.AsianDrama) {
                                this.posterUrl = cover
                            }
                        )
                    }
                }
            }
        }

        return list.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        if (url.startsWith("trdramadd://")) {
            val seriesId = url.substringAfter("trdramadd://").substringBefore("?").trim('/')
            val cookie = getDDCookie()
            val headers = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

            val detailText = runCatching {
                app.get("$DD_URL/api/series/$seriesId", headers = headers).text
            }.getOrNull()
            val docJson = runCatching { JSONObject(detailText ?: "") }.getOrNull() ?: return null

            val title = docJson.optString("title").trim().ifBlank { "TryDrama Dizi" }
            val cover = docJson.optString("cover_image").ifBlank { docJson.optString("cover") }
            val plot = docJson.optString("description")
            val count = docJson.optInt("available_episodes").takeIf { it > 0 }
                ?: docJson.optInt("total_episodes").takeIf { it > 0 }
                ?: 30

            val episodes = (1..count).map { epNum ->
                newEpisode("trplaydd:$seriesId:$epNum") {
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

        val slug = when {
            url.contains("trdrama://") -> url.substringAfter("trdrama://").substringBefore("?").substringBefore("#").trim('/')
            url.contains("trydrama://") -> url.substringAfter("trydrama://").substringBefore("?").substringBefore("#").trim('/')
            url.contains("/drama/") -> url.substringAfter("/drama/").substringBefore("?").substringBefore("#").trim('/')
            else -> url.substringAfterLast("/").substringBefore("?").substringBefore("#").trim('/')
        }
        if (slug.isBlank()) return null

        val dramaRes = queryApi("getDramaBySlug", JSONArray().put(slug))
        val dramaObj = dramaRes?.optJSONObject("value") ?: return null

        val title = dramaObj.optString("title").ifBlank { slug.replace("-", " ") }
        val plot = dramaObj.optString("description")
        val rawPoster = dramaObj.optString("posterUrl")
        val poster = fixPosterUrl(rawPoster, slug)
        val year = dramaObj.optInt("year").takeIf { it > 1900 }

        val epRes = queryApi("getEpisodes", JSONArray().put(slug))
        val epArr = epRes?.optJSONArray("value") ?: return null
        if (epArr.length() == 0) return null

        val episodes = mutableListOf<Episode>()
        for (i in 0 until epArr.length()) {
            val epObj = epArr.optJSONObject(i) ?: continue
            val videoUrl = epObj.optString("videoUrl")
            val isLocked = videoUrl.isBlank() || epObj.optString("access") == "login_required"

            val epNum = epObj.optInt("number", i + 1)
            val seasonNum = epObj.optInt("seasonNumber", 1)
            val epTitle = epObj.optString("title").takeIf { it.isNotBlank() }
                ?: if (isLocked) "Bölüm $epNum (Üyelik Gerekli)" else "Bölüm $epNum"
            val rawThumb = epObj.optString("thumbnailUrl")
            val thumb = fixPosterUrl(rawThumb, slug)

            val subArr = epObj.optJSONArray("subtitles")
            val payload = JSONObject().apply {
                put("url", videoUrl)
                put("slug", slug)
                put("number", epNum)
                put("locked", isLocked)
                if (subArr != null && subArr.length() > 0) {
                    put("subs", subArr)
                }
            }.toString()

            episodes.add(
                newEpisode(payload) {
                    this.name = epTitle
                    this.episode = epNum
                    this.season = seasonNum
                    this.posterUrl = thumb
                }
            )
        }

        return newTvSeriesLoadResponse(
            title,
            "$SITE_URL/drama/$slug",
            TvType.AsianDrama,
            episodes
        ) {
            this.posterUrl = poster
            this.plot = plot
            this.year = year
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (data.startsWith("trplaydd:")) {
            val parts = data.removePrefix("trplaydd:").split(":")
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

        val streamUrl: String
        if (data.startsWith("{")) {
            val json = JSONObject(data)
            streamUrl = json.optString("url")
            val subs = json.optJSONArray("subs")
            if (subs != null) {
                for (i in 0 until subs.length()) {
                    val s = subs.optJSONObject(i) ?: continue
                    val lang = s.optString("label").ifBlank { s.optString("lang", "tr") }
                    val src = s.optString("src")
                    if (src.isNotBlank()) {
                        val subUrl = if (src.startsWith("http")) src else "$SITE_URL${if (src.startsWith("/")) "" else "/"}$src"
                        subtitleCallback(SubtitleFile(lang, subUrl))
                    }
                }
            }
        } else {
            streamUrl = data
        }

        if (streamUrl.isBlank()) return false

        val isTwimg = streamUrl.contains("twimg.com")
        val streamHeaders = if (isTwimg) {
            mapOf(
                "User-Agent" to DRAMA_UA,
                "Referer" to "https://twitter.com/"
            )
        } else {
            mapOf("User-Agent" to DRAMA_UA)
        }
        val streamReferer = if (isTwimg) "https://twitter.com/" else ""

        callback(
            newExtractorLink(
                source = name,
                name = "$name 720p",
                url = streamUrl,
                type = if (streamUrl.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.quality = Qualities.P720.value
                this.referer = streamReferer
                this.headers = streamHeaders
            }
        )
        return true
    }
}
