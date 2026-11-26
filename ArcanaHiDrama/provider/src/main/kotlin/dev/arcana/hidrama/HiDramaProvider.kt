package dev.arcana.hidrama

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.sync.withLock

class HiDramaProvider : MainAPI() {
    override var name = "(Arcana Drama) HiDrama"
    override var mainUrl = "https://wiojelt.github.io"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val BASE_URL = "https://shortserverpro.hishort.tv/shortserver"
        private const val AES_KEY = "youhewenhua!2022"
        private const val AES_IV = "2022!youhewenhua"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 10; Mobile)"
    }

    override val mainPage = mainPageOf(
        "2" to "Yeni Eklenen Diziler",
        "5" to "Öne Çıkan Popüler Diziler",
        "1" to "Trend Dikey Dramalar",
        "3" to "En Çok İzlenenler",
        "4" to "Editörün Seçtikleri"
    )

    @Volatile
    private var sessionToken: String? = null
    @Volatile
    private var sessionUserId: String? = null
    @Volatile
    private var deviceId: String = UUID.randomUUID().toString()

    private val authMutex = kotlinx.coroutines.sync.Mutex()

    private fun decryptSource(b64Str: String): String? {
        return runCatching {
            val keySpec = SecretKeySpec(AES_KEY.toByteArray(Charsets.UTF_8), "AES")
            val ivSpec = IvParameterSpec(AES_IV.toByteArray(Charsets.UTF_8))
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
            val decoded = Base64.decode(b64Str, Base64.DEFAULT)
            val decrypted = cipher.doFinal(decoded)
            String(decrypted, Charsets.UTF_8).filter { it.code in 32..126 || it.code >= 160 }
        }.getOrNull()
    }

    private suspend fun ensureAuth(): Pair<String, String>? {
        sessionToken?.let { token ->
            sessionUserId?.let { uid ->
                return token to uid
            }
        }

        return authMutex.withLock {
            sessionToken?.let { token ->
                sessionUserId?.let { uid ->
                    return@withLock token to uid
                }
            }

            val payload = JSONObject().apply {
                put("appVer", "1.0.0")
                put("channelId", "30000001")
                put("deviId", deviceId)
                put("userId", "")
                put("language", "2")
                put("requestTime", System.currentTimeMillis())
                put("timeZone", "Europe/Istanbul")
                put("userPort", "2")
                put("isStartCheck", 1)
                put("isUpdUserPort", "1")
                put("fbc", "")
                put("fbp", "")
            }

            val resp = runCatching {
                app.post(
                    "$BASE_URL/login/v1/check",
                    requestBody = payload.toString().toRequestBody(JSON_MEDIA),
                    headers = mapOf("User-Agent" to USER_AGENT)
                ).text
            }.getOrNull() ?: return@withLock null

            val root = runCatching { JSONObject(resp) }.getOrNull() ?: return@withLock null
            val sourceB64 = root.optString("source")
            val decryptedJson = decryptSource(sourceB64) ?: return@withLock null
            val dataObj = runCatching { JSONObject(decryptedJson) }.getOrNull() ?: return@withLock null

            val token = dataObj.optString("bearerToken")
            val uid = dataObj.optString("userId")
            if (token.isBlank() || uid.isBlank()) return@withLock null

            sessionToken = token
            sessionUserId = uid
            token to uid
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) {
            return newHomePageResponse(request.name, emptyList(), false)
        }

        val (token, uid) = ensureAuth() ?: return newHomePageResponse(request.name, emptyList(), false)
        val rType = request.data.toIntOrNull() ?: 5

        val payload = JSONObject().apply {
            put("appSource", 0)
            put("appVer", "1.0.0")
            put("channelId", "30000001")
            put("deviId", deviceId)
            put("language", "2")
            put("isLogin", 2)
            put("requestTime", System.currentTimeMillis())
            put("timeZone", "Europe/Istanbul")
            put("userId", uid)
            put("userPort", "2")
            put("recommendType", rType)
        }

        val resp = runCatching {
            app.post(
                "$BASE_URL/recommend/boutiqueRecommended",
                requestBody = payload.toString().toRequestBody(JSON_MEDIA),
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "BearerToken" to token
                )
            ).text
        }.getOrNull() ?: return newHomePageResponse(request.name, emptyList(), false)

        val root = runCatching { JSONObject(resp) }.getOrNull() ?: return newHomePageResponse(request.name, emptyList(), false)
        val sourceB64 = root.optString("source")
        val decryptedJson = decryptSource(sourceB64) ?: return newHomePageResponse(request.name, emptyList(), false)
        val arr = runCatching { JSONArray(decryptedJson) }.getOrNull() ?: return newHomePageResponse(request.name, emptyList(), false)

        val items = mutableListOf<SearchResponse>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val vidId = item.optInt("vidId", 0)
            val name = item.optString("vidName")
            val cover = item.optString("coverUrl")
            if (vidId > 0 && name.isNotBlank()) {
                // hidrama:// dahili şeması ile web tarayıcı ikonu gizlenir
                items.add(
                    newTvSeriesSearchResponse(name, "hidrama://$vidId", TvType.AsianDrama) {
                        this.posterUrl = cover
                    }
                )
            }
        }

        return newHomePageResponse(request.name, items, false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        val (token, uid) = ensureAuth() ?: return emptyList()
        val payload = JSONObject().apply {
            put("appSource", 0)
            put("appVer", "1.0.0")
            put("channelId", "30000001")
            put("deviId", deviceId)
            put("language", "2")
            put("isLogin", 2)
            put("requestTime", System.currentTimeMillis())
            put("timeZone", "Europe/Istanbul")
            put("userId", uid)
            put("userPort", "2")
            put("recommendType", 2)
        }

        val resp = runCatching {
            app.post(
                "$BASE_URL/recommend/boutiqueRecommended",
                requestBody = payload.toString().toRequestBody(JSON_MEDIA),
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "BearerToken" to token
                )
            ).text
        }.getOrNull() ?: return emptyList()

        val root = runCatching { JSONObject(resp) }.getOrNull() ?: return emptyList()
        val sourceB64 = root.optString("source")
        val decryptedJson = decryptSource(sourceB64) ?: return emptyList()
        val arr = runCatching { JSONArray(decryptedJson) }.getOrNull() ?: return emptyList()

        val results = mutableListOf<SearchResponse>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val vidId = item.optInt("vidId", 0)
            val name = item.optString("vidName")
            val cover = item.optString("coverUrl")
            if (vidId > 0 && name.contains(q, ignoreCase = true)) {
                results.add(
                    newTvSeriesSearchResponse(name, "hidrama://$vidId", TvType.AsianDrama) {
                        this.posterUrl = cover
                    }
                )
            }
        }

        return results
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val vidIdStr = url.substringAfter("hidrama://").substringAfterLast("/").substringBefore("?").trim('/')
        val vidId = vidIdStr.toIntOrNull() ?: return null

        val (token, uid) = ensureAuth() ?: return null

        val payload = JSONObject().apply {
            put("appSource", 0)
            put("appVer", "1.0.0")
            put("channelId", "30000001")
            put("deviId", deviceId)
            put("language", "2")
            put("isLogin", 2)
            put("requestTime", System.currentTimeMillis())
            put("timeZone", "Europe/Istanbul")
            put("userId", uid)
            put("userPort", "2")
            put("videoId", vidId)
        }

        val resp = runCatching {
            app.post(
                "$BASE_URL/videoInfo/getPlayList",
                requestBody = payload.toString().toRequestBody(JSON_MEDIA),
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "BearerToken" to token
                )
            ).text
        }.getOrNull() ?: return null

        val root = runCatching { JSONObject(resp) }.getOrNull() ?: return null
        val sourceB64 = root.optString("source")
        val decryptedJson = decryptSource(sourceB64) ?: return null
        val info = runCatching { JSONObject(decryptedJson) }.getOrNull() ?: return null

        val title = info.optString("vidName").ifBlank { "hiDRAMA Dizi" }
        val cover = info.optString("coverUrl")
        val plot = info.optString("vidDescribe")
        val totalNum = info.optInt("totalNum", 1).coerceAtLeast(1)

        val episodes = mutableListOf<Episode>()
        for (epNum in 1..totalNum) {
            episodes.add(
                newEpisode("hidrama://$vidId:$epNum") {
                    this.name = "Bölüm $epNum"
                    this.episode = epNum
                    this.season = 1
                    this.posterUrl = cover
                }
            )
        }

        return newTvSeriesLoadResponse(title, "hidrama://$vidId", TvType.AsianDrama, episodes) {
            this.posterUrl = cover
            this.plot = plot.ifBlank { "$title - hiDRAMA Dikey Kısa Dizi" }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val cleanData = data.substringAfter("hidrama://").substringAfterLast("/").substringBefore("?")
        val parts = cleanData.split(":")
        val vidId = parts.getOrNull(0)?.toIntOrNull() ?: return false
        val epNum = parts.getOrNull(1)?.toIntOrNull() ?: 1

        suspend fun fetchStream(token: String, uid: String): String? {
            val payload = JSONObject().apply {
                put("appSource", 0)
                put("appVer", "1.0.0")
                put("channelId", "30000001")
                put("deviId", deviceId)
                put("language", "2")
                put("isLogin", 2)
                put("requestTime", System.currentTimeMillis())
                put("timeZone", "Europe/Istanbul")
                put("userId", uid)
                put("userPort", "2")
                put("vidId", vidId)
                put("nepisodes", epNum)
            }

            val resp = runCatching {
                app.post(
                    "$BASE_URL/videoInfo/adUnlockPlay",
                    requestBody = payload.toString().toRequestBody(JSON_MEDIA),
                    headers = mapOf(
                        "User-Agent" to USER_AGENT,
                        "BearerToken" to token
                    )
                ).text
            }.getOrNull() ?: return null

            val root = runCatching { JSONObject(resp) }.getOrNull() ?: return null
            val sourceB64 = root.optString("source")
            val decryptedJson = decryptSource(sourceB64) ?: return null
            val unData = runCatching { JSONObject(decryptedJson) }.getOrNull() ?: return null
            val urlArr = unData.optJSONArray("url") ?: return null
            return urlArr.optString(0).takeIf { it.isNotBlank() }
        }

        var auth = ensureAuth() ?: return false
        var streamUrl = fetchStream(auth.first, auth.second)

        if (streamUrl == null) {
            // Token might be expired, force refresh
            sessionToken = null
            sessionUserId = null
            auth = ensureAuth() ?: return false
            streamUrl = fetchStream(auth.first, auth.second)
        }

        if (streamUrl.isNullOrBlank()) return false

        callback(
            ExtractorLink(
                source = name,
                name = "$name HLS",
                url = streamUrl,
                referer = "https://m.hishort.tv/",
                quality = Qualities.P720.value,
                type = ExtractorLinkType.M3U8,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Referer" to "https://m.hishort.tv/"
                )
            )
        )
        return true
    }
}
