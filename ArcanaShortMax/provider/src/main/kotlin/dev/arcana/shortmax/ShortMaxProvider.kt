package dev.arcana.shortmax

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.net.URLEncoder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class ShortMaxProvider : MainAPI() {
    override var name = "(Arcana Drama) ShortMax"
    override var mainUrl = "https://www.shorttv.live"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val API_BASE = "https://shortweb.shorttv.live/app-api/app"
        private const val AES_KEY_STR = "shortwebapiaesen"
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

        fun aesEncrypt(data: String): String {
            val keyBytes = AES_KEY_STR.toByteArray(Charsets.UTF_8)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val ivSpec = IvParameterSpec(keyBytes)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
            val encrypted = cipher.doFinal(data.toByteArray(Charsets.UTF_8))
            return Base64.encodeToString(encrypted, Base64.NO_WRAP)
        }

        fun aesDecrypt(base64Str: String): String {
            val data = Base64.decode(base64Str.trim().trim('"'), Base64.DEFAULT)
            val keyBytes = AES_KEY_STR.toByteArray(Charsets.UTF_8)
            val keySpec = SecretKeySpec(keyBytes, "AES")
            val ivSpec = IvParameterSpec(keyBytes)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
            val pt = cipher.doFinal(data)
            return String(pt, Charsets.UTF_8)
        }
    }

    override val mainPage = mainPageOf(
        "dramas" to "Tüm Türkçe Diziler 🇹🇷",
        "dramas/romantik-200067" to "Romantik Dramalar 💖",
        "genres/ceo-200064" to "CEO & Patron 🏛️",
        "genres/yeniden-kavusma-200105" to "Yeniden Kavuşma ✨",
        "genres/yeniden-dogus-200063" to "Yeniden Doğuş 🔥",
        "genres/intikam-200065" to "İntikam & Hesaplaşma ⚔️"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val path = request.data
        val pageUrl = if (page <= 1) {
            "$mainUrl/tr/$path"
        } else {
            if (path.contains("genres/")) {
                "$mainUrl/tr/$path?page=$page"
            } else {
                "$mainUrl/tr/$path/$page"
            }
        }

        val html = runCatching {
            app.get(
                pageUrl,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Origin" to mainUrl,
                    "Referer" to "$mainUrl/"
                ),
                timeout = 15L
            ).text
        }.getOrNull() ?: return null

        val doc = Jsoup.parse(html)
        val items = mutableListOf<SearchResponse>()

        doc.select(".drama-card, a[href*='/tr/drama/'], a[href*='/tr/episode/']").forEach { elem ->
            val link = if (elem.tagName() == "a") elem else elem.selectFirst("a")
            val href = link?.attr("href") ?: return@forEach
            val img = elem.selectFirst("img")
            val title = img?.attr("alt")?.trim() ?: link.text().trim()
            if (title.isBlank()) return@forEach

            val poster = img?.attr("src") ?: img?.attr("data-src")

            val idMatch = Regex("""-(\d+)(?:-\d+)?$""").find(href)
                ?: Regex("""/(\d+)""").find(href)
            val dramaId = idMatch?.groupValues?.get(1) ?: return@forEach

            val itemUrl = "shortmax://$dramaId"
            if (!items.any { it.url == itemUrl }) {
                items.add(
                    newTvSeriesSearchResponse(title, itemUrl, TvType.AsianDrama) {
                        this.posterUrl = poster
                    }
                )
            }
        }

        return newHomePageResponse(request.name, items, hasNext = items.size >= 20)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        val searchUrl = "$mainUrl/tr/search/${URLEncoder.encode(q, "UTF-8")}"
        val html = runCatching {
            app.get(
                searchUrl,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Origin" to mainUrl,
                    "Referer" to "$mainUrl/"
                ),
                timeout = 15L
            ).text
        }.getOrNull() ?: return emptyList()

        val doc = Jsoup.parse(html)
        val items = mutableListOf<SearchResponse>()

        doc.select(".drama-card, a[href*='/tr/drama/'], a[href*='/tr/episode/']").forEach { elem ->
            val link = if (elem.tagName() == "a") elem else elem.selectFirst("a")
            val href = link?.attr("href") ?: return@forEach
            val img = elem.selectFirst("img")
            val title = img?.attr("alt")?.trim() ?: link.text().trim()
            if (title.isBlank()) return@forEach

            val poster = img?.attr("src") ?: img?.attr("data-src")

            val idMatch = Regex("""-(\d+)(?:-\d+)?$""").find(href)
                ?: Regex("""/(\d+)""").find(href)
            val dramaId = idMatch?.groupValues?.get(1) ?: return@forEach

            val itemUrl = "shortmax://$dramaId"
            if (!items.any { it.url == itemUrl }) {
                items.add(
                    newTvSeriesSearchResponse(title, itemUrl, TvType.AsianDrama) {
                        this.posterUrl = poster
                    }
                )
            }
        }

        return items
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val dramaIdStr = when {
            url.contains("shortmax://") -> url.substringAfter("shortmax://").substringBefore("?").trim('/')
            url.contains("/drama/") -> {
                Regex("""-(\d+)$""").find(url.substringBefore("?"))?.groupValues?.get(1)
                    ?: url.substringAfterLast("/").substringBefore("?")
            }
            url.contains("/episode/") -> {
                Regex("""-(\d+)(?:-\d+)?$""").find(url.substringBefore("?"))?.groupValues?.get(1)
                    ?: url.substringAfterLast("/").substringBefore("?")
            }
            else -> url.substringAfterLast("/").substringBefore("?")
        }
        val dramaId = dramaIdStr.toIntOrNull() ?: return null

        val payload = aesEncrypt(JSONObject().put("shortPlayId", dramaId).toString())
        val body = payload.toRequestBody("application/json".toMediaTypeOrNull())

        val res = runCatching {
            app.post(
                "$API_BASE/cmsShortPlay/queryDetail",
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "X-Encrypted" to "true",
                    "Language-Code" to "tr",
                    "Origin" to mainUrl,
                    "Referer" to "$mainUrl/",
                    "User-Agent" to USER_AGENT
                ),
                requestBody = body,
                timeout = 20L
            ).text
        }.getOrNull() ?: return null

        val dec = runCatching { aesDecrypt(res) }.getOrNull() ?: return null
        val root = runCatching { JSONObject(dec) }.getOrNull() ?: return null
        val dataObj = root.optJSONObject("data") ?: return null

        val title = dataObj.optString("shortPlayName").trim().ifBlank { "ShortMax Dizi $dramaId" }
        val poster = dataObj.optString("coverUrl")
            .ifBlank { dataObj.optString("frameExtractionCover") }
            .ifBlank { dataObj.optString("coverId") }
        val desc = dataObj.optString("shortPlayDesc").ifBlank { dataObj.optString("desc") }

        val episodeList = dataObj.optJSONArray("episodeList") ?: JSONArray()
        val episodes = mutableListOf<Episode>()

        for (i in 0 until episodeList.length()) {
            val epObj = episodeList.optJSONObject(i) ?: continue
            val epNum = epObj.optInt("episodeNum", i + 1)
            val epCover = epObj.optString("frameExtractionCover")
                .ifBlank { epObj.optString("coverId") }
                .ifBlank { poster }

            val rawUrls = epObj.optString("encryptedVideoUrl")
            var streamUrl = ""
            if (rawUrls.startsWith("{")) {
                val urlObj = runCatching { JSONObject(rawUrls) }.getOrNull()
                streamUrl = urlObj?.optString("video_1080")
                    ?.ifBlank { urlObj.optString("video_720") }
                    ?.ifBlank { urlObj.optString("video_480") }
                    ?: ""
            } else if (rawUrls.startsWith("http")) {
                streamUrl = rawUrls
            }

            if (streamUrl.isNotBlank()) {
                episodes.add(
                    newEpisode(streamUrl) {
                        this.name = "Bölüm $epNum"
                        this.episode = epNum
                        this.season = 1
                        this.posterUrl = epCover
                    }
                )
            }
        }

        if (episodes.isEmpty()) return null

        return newTvSeriesLoadResponse(
            name = title,
            url = "shortmax://$dramaId",
            type = TvType.AsianDrama,
            episodes = episodes
        ) {
            this.posterUrl = poster
            this.plot = desc.ifBlank { "$title - ShortMax Dikey Kısa Dizi (${episodes.size} Bölüm)" }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        if (!data.startsWith("http")) return false
        val isM3u8 = data.contains(".m3u8")
        callback(
            newExtractorLink(
                source = name,
                name = "$name HD",
                url = data,
                type = if (isM3u8) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = "$mainUrl/"
                this.quality = Qualities.P1080.value
                this.headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Referer" to "$mainUrl/"
                )
            }
        )
        return true
    }
}
