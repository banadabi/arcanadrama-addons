package dev.arcana.freedrama

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

class FreeDramaProvider : MainAPI() {
    override var mainUrl = "https://apiv2.free-reels.com"
    override var name = "(Arcana Drama) FreeDrama"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)

    companion object {
        private const val API_BASE = "https://apiv2.free-reels.com/frv2-api"
        private const val APP_SECRET_SALT = "8IAcbWyCsVhYv82S2eofRqK1DF3nNDAv"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private val authMutex = Mutex()
        private var cachedAuthKey: String? = null
        private var cachedAuthSecret: String? = null
        private var cachedDeviceId: String = UUID.randomUUID().toString()

        private fun md5(input: String): String {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun baseHeaders(deviceId: String): Map<String, String> {
            return mapOf(
                "Accept" to "application/json",
                "Content-Type" to "application/json",
                "app-name" to "com.freereels.app",
                "app-version" to "1.0.0",
                "x-decry" to "0",
                "device" to "android",
                "device-id" to deviceId,
                "device-model" to "Pixel 7",
                "device-brand" to "Google",
                "language" to "tr",
                "country" to "TR",
                "timezone" to "3",
                "User-Agent" to "okhttp/4.11.0"
            )
        }
    }

    private suspend fun ensureAuth(): Pair<String, String> {
        val existingKey = cachedAuthKey
        val existingSecret = cachedAuthSecret
        if (!existingKey.isNullOrEmpty() && !existingSecret.isNullOrEmpty()) {
            return Pair(existingKey, existingSecret)
        }

        return authMutex.withLock {
            val keyAgain = cachedAuthKey
            val secAgain = cachedAuthSecret
            if (!keyAgain.isNullOrEmpty() && !secAgain.isNullOrEmpty()) {
                return@withLock Pair(keyAgain, secAgain)
            }

            val devId = cachedDeviceId
            val sign = md5(APP_SECRET_SALT + devId)
            val loginPayload = JSONObject().apply {
                put("device_id", devId)
                put("device_name", "Google Pixel 7")
                put("sign", sign)
            }.toString()

            val resp = app.post(
                "$API_BASE/anonymous/login",
                headers = baseHeaders(devId),
                requestBody = loginPayload.toRequestBody(JSON_MEDIA),
                timeout = 30L
            ).text

            val json = JSONObject(resp)
            val data = json.optJSONObject("data")
            val authKey = data?.optString("auth_key")
            val authSecret = data?.optString("auth_secret")

            if (!authKey.isNullOrEmpty() && !authSecret.isNullOrEmpty()) {
                cachedAuthKey = authKey
                cachedAuthSecret = authSecret
                Pair(authKey, authSecret)
            } else {
                throw ErrorLoadingException("freeDRAMA oturumu başlatılamadı")
            }
        }
    }


    private suspend fun makeAuthHeader(): String {
        val (authKey, authSecret) = ensureAuth()
        val oauthSig = md5("$APP_SECRET_SALT&$authSecret")
        val ts = System.currentTimeMillis()
        return "oauth_signature=$oauthSig,oauth_token=$authKey,ts=$ts"
    }

    private suspend fun authGet(path: String): String {
        val authHeader = makeAuthHeader()
        val headers = baseHeaders(cachedDeviceId).toMutableMap().apply {
            put("Authorization", authHeader)
        }
        val resp = app.get("$API_BASE$path", headers = headers)
        if (resp.code == 401) {
            cachedAuthKey = null
            cachedAuthSecret = null
            val newHeader = makeAuthHeader()
            headers["Authorization"] = newHeader
            return app.get("$API_BASE$path", headers = headers).text
        }
        return resp.text
    }

    private suspend fun authPost(path: String, bodyJson: String): String {
        val authHeader = makeAuthHeader()
        val headers = baseHeaders(cachedDeviceId).toMutableMap().apply {
            put("Authorization", authHeader)
        }
        val resp = app.post(
            "$API_BASE$path",
            headers = headers,
            requestBody = bodyJson.toRequestBody(JSON_MEDIA)
        )
        if (resp.code == 401) {
            cachedAuthKey = null
            cachedAuthSecret = null
            val newHeader = makeAuthHeader()
            headers["Authorization"] = newHeader
            return app.post(
                "$API_BASE$path",
                headers = headers,
                requestBody = bodyJson.toRequestBody(JSON_MEDIA)
            ).text
        }
        return resp.text
    }

    override val mainPage = mainPageOf(
        "rank" to "Günün En Çok İzlenenleri",
        "search:love" to "Romantik & Aşk Dizileri",
        "search:ceo" to "Milyarder & CEO Dizileri",
        "search:revenge" to "İntikam & Hesaplaşma",
        "search:marriage" to "Evlilik & Aile Dramaları",
        "search:boss" to "Patron & Sekreter"
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = mutableListOf<SearchResponse>()
        try {
            if (request.data == "rank") {
                val resp = authPost("/homepage/v2/rank", "{}")
                val json = JSONObject(resp)
                val data = json.optJSONObject("data")
                val arr = data?.optJSONArray("items") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("key").ifEmpty { item.optString("id") }
                    val title = item.optString("title").ifEmpty { item.optString("name") }
                    val cover = item.optString("cover")
                    if (id.isNotEmpty() && title.isNotEmpty()) {
                        items.add(newTvSeriesSearchResponse(title, "freedrama://$id", TvType.AsianDrama) {
                            this.posterUrl = cover
                        })
                    }
                }
            } else {
                val keyword = request.data.removePrefix("search:")
                val payload = JSONObject().apply {
                    put("keyword", keyword)
                }.toString()
                val resp = authPost("/search/drama", payload)
                val json = JSONObject(resp)
                val data = json.optJSONObject("data")
                val arr = data?.optJSONArray("items") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id").ifEmpty { item.optString("key") }
                    val title = item.optString("name").ifEmpty { item.optString("title") }
                    val cover = item.optString("cover")
                    if (id.isNotEmpty() && title.isNotEmpty()) {
                        items.add(newTvSeriesSearchResponse(title, "freedrama://$id", TvType.AsianDrama) {
                            this.posterUrl = cover
                        })
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val items = mutableListOf<SearchResponse>()
        try {
            val payload = JSONObject().apply {
                put("keyword", query)
            }.toString()
            val resp = authPost("/search/drama", payload)
            val json = JSONObject(resp)
            val data = json.optJSONObject("data")
            val arr = data?.optJSONArray("items") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optString("id").ifEmpty { item.optString("key") }
                val title = item.optString("name").ifEmpty { item.optString("title") }
                val cover = item.optString("cover")
                if (id.isNotEmpty() && title.isNotEmpty()) {
                    items.add(newTvSeriesSearchResponse(title, "freedrama://$id", TvType.AsianDrama) {
                        this.posterUrl = cover
                    })
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        return items
    }

    override suspend fun load(url: String): LoadResponse {
        val seriesId = url.substringAfter("freedrama://").substringBefore("/").substringBefore("?").trim('/')
        val resp = authGet("/drama/info_v2?series_id=$seriesId")
        val json = try { JSONObject(resp) } catch (e: Exception) { JSONObject() }
        val data = json.optJSONObject("data") ?: JSONObject()
        val info = data.optJSONObject("info") ?: data

        val title = info.optString("name").ifEmpty { info.optString("title") }
        val desc = info.optString("desc").ifEmpty { info.optString("description") }
        val poster = info.optString("cover")

        val episodes = mutableListOf<Episode>()
        val episodeArr = info.optJSONArray("episode_list") ?: info.optJSONArray("episodes") ?: JSONArray()

        for (i in 0 until episodeArr.length()) {
            val epObj = episodeArr.optJSONObject(i) ?: continue
            val epNum = i + 1
            val epId = epObj.optString("id").ifEmpty { epObj.optString("key", "$epNum") }
            val epCover = epObj.optString("cover").ifEmpty { poster }
            val epName = epObj.optString("name", "Bölüm $epNum")

            val m3u8 = epObj.optString("external_audio_h264_m3u8")
                .ifEmpty { epObj.optString("external_audio_h265_m3u8") }
                .ifEmpty { epObj.optString("video_url") }
                .ifEmpty { epObj.optString("m3u8_url") }

            val epData = JSONObject().apply {
                put("seriesId", seriesId)
                put("episodeId", epId)
                put("streamUrl", m3u8)
                val subs = epObj.optJSONArray("subtitle_list")
                if (subs != null) put("subtitles", subs)
            }.toString()

            episodes.add(
                newEpisode(epData) {
                    this.name = if (epName.contains(title)) "Bölüm $epNum" else epName
                    this.episode = epNum
                    this.posterUrl = epCover
                }
            )
        }

        return newTvSeriesLoadResponse(title, "freedrama://$seriesId", TvType.AsianDrama, episodes) {
            this.posterUrl = poster
            this.plot = desc
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val epObj = JSONObject(data)
            val streamUrl = epObj.optString("streamUrl")
            val subs = epObj.optJSONArray("subtitles")
            if (subs != null) {
                val subList = mutableListOf<SubtitleFile>()
                for (s in 0 until subs.length()) {
                    val sub = subs.optJSONObject(s) ?: continue
                    val subUrl = sub.optString("subtitle")
                    val subLang = sub.optString("display_name").ifEmpty { sub.optString("language") }
                    if (subUrl.isNotEmpty()) {
                        subList.add(SubtitleFile(subLang, subUrl))
                    }
                }
                val sortedSubs = subList.sortedWith(compareByDescending {
                    val l = it.lang.lowercase()
                    l.contains("tr") || l.contains("türk") || l.contains("turk")
                }).map { sub ->
                    val l = sub.lang.lowercase()
                    if (l.contains("tr") || l.contains("türk") || l.contains("turk")) {
                        SubtitleFile("Türkçe", sub.url)
                    } else {
                        sub
                    }
                }
                sortedSubs.forEach { subtitleCallback(it) }
            }
            if (streamUrl.isNotEmpty()) {
                callback(
                    ExtractorLink(
                        source = name,
                        name = "$name 1080p FHD",
                        url = streamUrl,
                        referer = "",
                        quality = Qualities.P1080.value,
                        type = ExtractorLinkType.M3U8
                    )
                )
                true
            } else {
                false
            }
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}
