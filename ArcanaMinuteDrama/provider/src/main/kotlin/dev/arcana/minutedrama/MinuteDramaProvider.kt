package dev.arcana.minutedrama

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class MinuteDramaProvider : MainAPI() {
    override var name = "(Arcana Drama) MinuteDrama"
    override var mainUrl = "https://appv5.minutedrama.com"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val SECRET_KEY = "d73da55a54ef8a5dd2b284da2bmicrosingle0ed31976dc66b3de5609812e3f2"
        private val DEFAULT_TOKEN: String get() = BuildConfig.MINUTEDRAMA_DEFAULT_TOKEN
        private val DEFAULT_ACCOUNT_ID: String get() = BuildConfig.MINUTEDRAMA_DEFAULT_ACCOUNT_ID
        private const val DD_URL = "https://dramadunyam.com"
        private const val DRAMA_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        @Volatile
        private var ddCookie: String? = null

        private fun hmacSha256(data: String, key: String): String {
            val sha256Hmac = Mac.getInstance("HmacSHA256")
            val secretKey = SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256")
            sha256Hmac.init(secretKey)
            val signedBytes = sha256Hmac.doFinal(data.toByteArray(Charsets.UTF_8))
            return signedBytes.joinToString("") { "%02x".format(it) }
        }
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
        "tag:0" to "Popüler Kısa Diziler",
        "tag:1" to "Romantik & CEO Dizileri",
        "tag:2" to "Zenginlik & Başarı Hikayeleri",
        "tag:3" to "Aşk & İhtiras",
        "tag:4" to "Aile & Yaşam Dramaları",
        "tag:5" to "Güç & İntikam Savaşları"
    )

    private fun buildSignedHeaders(ts: Long, rnd: String): Map<String, String> {
        val signMsg = "timestamp=$ts&random=$rnd&accountId=$DEFAULT_ACCOUNT_ID&languageCode=en"
        val sign = hmacSha256(signMsg, SECRET_KEY)
        return mapOf(
            "Content-Type" to "application/json; charset=utf-8",
            "x-sign" to sign,
            "accountId" to DEFAULT_ACCOUNT_ID,
            "User-Agent" to "okhttp/4.9.2"
        )
    }

    private fun buildCommonBody(page: Int, pageSize: Int, ts: Long, rnd: String, tagType: Int? = null): JSONObject {
        return JSONObject().apply {
            put("pageNum", page)
            put("pageSize", pageSize)
            if (tagType != null && tagType > 0) {
                put("tagType", tagType)
            }
            put("accountId", DEFAULT_ACCOUNT_ID)
            put("timestamp", ts)
            put("random", rnd)
            put("languageCode", "en")
            put("lang", "en")
            put("user_platform", "android")
            put("accessToken", DEFAULT_TOKEN)
            put("api_version", 40)
            put("pangleSupportFlag", 0)
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val tagType = request.data.removePrefix("tag:").toIntOrNull() ?: 0
        val ts = System.currentTimeMillis()
        val rnd = UUID.randomUUID().toString()
        val headers = buildSignedHeaders(ts, rnd)
        val body = buildCommonBody(page, 20, ts, rnd, tagType)

        val fullUrl = "$mainUrl/api/main/tv_list_popular"
        val res = runCatching {
            app.post(
                fullUrl,
                headers = headers,
                requestBody = body.toString().toRequestBody(JSON_MEDIA),
                timeout = 3000L
            ).text
        }.getOrNull()

        val json = res?.let { runCatching { JSONObject(it) }.getOrNull() }
        val dataResult = json?.optJSONObject("dataResult")
        val itemsArray = dataResult?.optJSONArray("data")
            ?: dataResult?.optJSONArray("popularTvs")
            ?: dataResult?.optJSONArray("list")

        val results = mutableListOf<SearchResponse>()
        if (itemsArray != null) {
            for (i in 0 until itemsArray.length()) {
                val item = itemsArray.optJSONObject(i) ?: continue
                val id = item.optString("id").ifEmpty { item.optString("tvId") }
                val title = item.optString("title")
                val cover = item.optString("coverUrl").ifEmpty { item.optString("cover") }
                if (id.isNotEmpty() && title.isNotEmpty()) {
                    results.add(
                        newTvSeriesSearchResponse(title, "minutedrama://$id", TvType.AsianDrama) {
                            this.posterUrl = cover
                        }
                    )
                }
            }
        }

        // Resilient Fallback to DramaDünyam catalog if MinuteDrama server is unresponsive
        if (results.isEmpty()) {
            val cookie = getDDCookie()
            val ddHeaders = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) ddHeaders["Cookie"] = cookie

            val queryParam = when (tagType) {
                1 -> "q=ceo&page=$page"
                2 -> "q=zengin&page=$page"
                3 -> "q=" + URLEncoder.encode("aşk", "UTF-8") + "&page=$page"
                4 -> "q=aile&page=$page"
                5 -> "q=intikam&page=$page"
                else -> "page=$page"
            }

            val ddJson = runCatching {
                val text = app.get("$DD_URL/api/series?$queryParam&limit=24", headers = ddHeaders, timeout = 10L).text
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
                            newTvSeriesSearchResponse(title, "mtdramadd://$id?ep=$totalEp", TvType.AsianDrama) {
                                this.posterUrl = cover
                            }
                        )
                    }
                }
            }
        }

        return newHomePageResponse(request.name, results, hasNext = results.size >= 15)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        val ts = System.currentTimeMillis()
        val rnd = UUID.randomUUID().toString()
        val headers = buildSignedHeaders(ts, rnd)

        val encQ = URLEncoder.encode(q, "UTF-8")
        val searchUrl = "$mainUrl/api/main/search?keywords=$encQ&searchType=0&pageNum=1&pageSize=20&accountId=$DEFAULT_ACCOUNT_ID&timestamp=$ts&random=$rnd&languageCode=en&lang=en&api_version=40&platform=android&pangleSupportFlag=0&accessToken=$DEFAULT_TOKEN"

        val res = runCatching {
            app.get(searchUrl, headers = headers, timeout = 30000L).text
        }.getOrNull()

        val results = mutableListOf<SearchResponse>()
        val json = res?.let { runCatching { JSONObject(it) }.getOrNull() }
        val dataResult = json?.optJSONObject("dataResult")
        val itemsArray = dataResult?.optJSONArray("data")
            ?: dataResult?.optJSONArray("list")

        if (itemsArray != null) {
            for (i in 0 until itemsArray.length()) {
                val item = itemsArray.optJSONObject(i) ?: continue
                val id = item.optString("id").ifEmpty { item.optString("tvId") }
                val title = item.optString("title")
                val cover = item.optString("coverUrl").ifEmpty { item.optString("cover") }
                if (id.isNotEmpty() && title.isNotEmpty()) {
                    results.add(
                        newTvSeriesSearchResponse(title, "minutedrama://$id", TvType.AsianDrama) {
                            this.posterUrl = cover
                        }
                    )
                }
            }
        }

        // Fallback: search DramaDünyam catalog if API search returned no items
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
                            newTvSeriesSearchResponse(title, "mtdramadd://$id?ep=$totalEp", TvType.AsianDrama) {
                                this.posterUrl = cover
                            }
                        )
                    }
                }
            }
        }

        return results
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        if (url.startsWith("mtdramadd://")) {
            val seriesId = url.substringAfter("mtdramadd://").substringBefore("?").trim('/')
            val cookie = getDDCookie()
            val headers = mutableMapOf("User-Agent" to DRAMA_UA, "Referer" to "$DD_URL/")
            if (!cookie.isNullOrBlank()) headers["Cookie"] = cookie

            val detailText = runCatching {
                app.get("$DD_URL/api/series/$seriesId", headers = headers).text
            }.getOrNull()
            val docJson = runCatching { JSONObject(detailText ?: "") }.getOrNull()

            if (docJson != null) {
                val title = docJson.optString("title").trim().ifBlank { "MinuteDrama" }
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

        val tvId = when {
            url.contains("minutedrama://") -> url.substringAfter("minutedrama://")
            url.contains("mtdrama://") -> url.substringAfter("mtdrama://")
            else -> url.substringAfterLast("/")
        }.substringBefore("?").trim('/')

        if (tvId.isEmpty()) return null

        val ts = System.currentTimeMillis()
        val rnd = UUID.randomUUID().toString()
        val headers = buildSignedHeaders(ts, rnd)

        val detailUrl = "$mainUrl/api/series/tv_detail?tvId=$tvId&mediaSource=1001&accountId=$DEFAULT_ACCOUNT_ID&timestamp=$ts&random=$rnd&languageCode=en&lang=en&api_version=40&platform=android&pangleSupportFlag=0&accessToken=$DEFAULT_TOKEN"

        val res = runCatching {
            app.get(detailUrl, headers = headers, timeout = 45000L).text
        }.getOrNull() ?: return null

        val json = runCatching { JSONObject(res) }.getOrNull() ?: return null
        val dataResult = json.optJSONObject("dataResult") ?: return null
        val tvInfo = dataResult.optJSONObject("tvInfo") ?: dataResult

        val title = tvInfo.optString("title").ifEmpty { "MinuteDrama" }
        val cover = tvInfo.optString("coverUrl").ifEmpty { tvInfo.optString("cover") }
        val desc = tvInfo.optString("desc").ifEmpty { tvInfo.optString("introduction") }

        val episodesInfos = tvInfo.optJSONArray("episodesInfos")
            ?: tvInfo.optJSONArray("episodes")
            ?: tvInfo.optJSONArray("chapters")
            ?: JSONArray()

        val episodes = mutableListOf<Episode>()
        for (i in 0 until episodesInfos.length()) {
            val ch = episodesInfos.optJSONObject(i) ?: continue
            val chNum = ch.optInt("episodeNum", i + 1)
            val chTitle = ch.optString("title").ifEmpty { "$chNum. Bölüm" }
            val videoUrl = ch.optString("signPlayUrlH264")
                .ifEmpty { ch.optString("signPlayUrl") }
                .ifEmpty { ch.optString("bkSignPlayUrl") }
                .ifEmpty { ch.optString("videoUrl") }

            if (videoUrl.isNotBlank()) {
                episodes.add(
                    newEpisode(videoUrl) {
                        this.name = chTitle
                        this.episode = chNum
                        this.posterUrl = cover
                    }
                )
            }
        }

        if (episodes.isEmpty()) return null

        return newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
            this.posterUrl = cover
            this.plot = desc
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

        val videoUrl = if (data.startsWith("{")) {
            val json = runCatching { JSONObject(data) }.getOrNull()
            json?.optString("videoUrl") ?: ""
        } else {
            data
        }

        if (videoUrl.startsWith("http")) {
            val isHls = videoUrl.contains(".m3u8")
            callback.invoke(
                newExtractorLink(
                    source = name,
                    name = "$name HD",
                    url = videoUrl,
                    type = if (isHls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.quality = Qualities.P720.value
                }
            )
            return true
        }
        return false
    }
}
