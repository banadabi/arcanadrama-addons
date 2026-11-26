package dev.arcana.dmaxdrama

import android.util.Base64
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DmaxDramaProvider : MainAPI() {
    override var mainUrl = "https://openapi.jowo.tv"
    override var name = "(Arcana Drama) DmaxDrama"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)

    companion object {
        private const val APP_ID = "jowo_54661cd50d2ef8c5"
        private const val APP_SECRET = "XUCAtFhZ1Ef"
        private val AES_KEY = "3AaSlqfT3CVxFks1".toByteArray(Charsets.UTF_8)
        private val AES_IV = "4qcb3lLGbc1XzhDc".toByteArray(Charsets.UTF_8)
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        private var cachedToken: String? = null

        private fun md5(input: String): String {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        private fun decryptAes(hexStr: String): String {
            val rawBytes = ByteArray(hexStr.length / 2) { i ->
                hexStr.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            val keySpec = SecretKeySpec(AES_KEY, "AES")
            val ivSpec = IvParameterSpec(AES_IV)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
            val decrypted = cipher.doFinal(rawBytes)
            return String(decrypted, Charsets.UTF_8).trimEnd('\u0000', ' ', '\n', '\r')
        }
    }

    override val mainPage = mainPageOf(
        "5" to "Popüler Kısa Diziler",
        "6" to "Yeni Eklenen Diziler",
        "7" to "Erkek Odaklı Diziler",
        "8" to "Kadın Odaklı Diziler",
        "10" to "Dublajlı Kısa Diziler"
    )

    private suspend fun ensureToken(): String {
        cachedToken?.takeIf { it.isNotEmpty() }?.let { return it }
        val body = mapOf(
            "uuid" to UUID.randomUUID().toString(),
            "appUserId" to APP_ID
        )
        val res = callJowo("SdkUser/init", body, null, isInit = true)
        val token = res?.optJSONObject("data")?.optString("token")
            ?: res?.optJSONObject("data")?.optString("userToken")
            ?: ""
        cachedToken = token
        return token
    }

    private suspend fun callJowo(
        endpoint: String,
        bodyParams: Map<String, Any>,
        token: String?,
        isInit: Boolean = false
    ): JSONObject? {
        var currentToken = token
        for (attempt in 0..1) {
            val params = HashMap<String, Any>(bodyParams)
            params["appId"] = APP_ID

            val sortedKeys = params.keys.sorted()
            val rawStr = sortedKeys.joinToString("&") { "$it=${params[it]}" } + APP_SECRET
            val sign = md5(rawStr)
            params["sign"] = sign

            val jsonBody = JSONObject()
            params.forEach { (k, v) -> jsonBody.put(k, v) }

            val headers = mutableMapOf(
                "Content-Type" to "application/json; charset=utf-8",
                "appid" to APP_ID,
                "language" to "en",
                "version" to "1.0.11",
                "package" to "com.codejoy.drama.max.aos",
                "User-Agent" to "okhttp/4.9.2"
            )
            if (!currentToken.isNullOrEmpty()) {
                headers["Authorization"] = "Bearer $currentToken"
                headers["token"] = currentToken
            }

            val res = app.post(
                "$mainUrl/$endpoint",
                headers = headers,
                requestBody = jsonBody.toString().toRequestBody(JSON_MEDIA)
            ).text
            val json = runCatching { JSONObject(res) }.getOrNull()
            val code = json?.optString("code")
            if (code == "0" || code == "200") {
                return json
            } else if (!isInit && (code == "1207" || code == "1001" || json?.optJSONObject("data") == null)) {
                cachedToken = null
                currentToken = ensureToken()
            } else {
                return json
            }
        }
        return null
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val blockId = request.data.toIntOrNull() ?: 5
        val token = ensureToken()
        val res = callJowo("SdkVideoCenter/getVideoList", mapOf("blockId" to blockId, "page" to page, "pageSize" to 20), token)
        val list = res?.optJSONObject("data")?.optJSONArray("list")

        val results = mutableListOf<SearchResponse>()
        if (list != null) {
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val vid = item.optString("vid")
                val name = item.optString("name")
                val cover = item.optString("cover")
                if (vid.isNotEmpty() && name.isNotEmpty()) {
                    results.add(
                        newTvSeriesSearchResponse(name, "dmaxdrama://$vid", TvType.AsianDrama) {
                            this.posterUrl = cover
                        }
                    )
                }
            }
        }
        return newHomePageResponse(request.name, results, hasNext = results.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim().lowercase()
        val token = ensureToken()
        val pool = mutableListOf<SearchResponse>()
        listOf(5, 6, 7).forEach { bId ->
            val res = callJowo("SdkVideoCenter/getVideoList", mapOf("blockId" to bId, "page" to 1, "pageSize" to 30), token)
            val list = res?.optJSONObject("data")?.optJSONArray("list")
            if (list != null) {
                for (i in 0 until list.length()) {
                    val item = list.optJSONObject(i) ?: continue
                    val vid = item.optString("vid")
                    val name = item.optString("name")
                    val cover = item.optString("cover")
                    if (vid.isNotEmpty() && name.isNotEmpty()) {
                        if (trimmed.isEmpty() || name.lowercase().contains(trimmed)) {
                            pool.add(
                                newTvSeriesSearchResponse(name, "dmaxdrama://$vid", TvType.AsianDrama) {
                                    this.posterUrl = cover
                                }
                            )
                        }
                    }
                }
            }
        }
        return pool.distinctBy { it.url }
    }

    override suspend fun load(url: String): LoadResponse {
        val vid = url.substringAfter("dmaxdrama://").substringBefore("/").substringBefore("?").trim('/')
        val token = ensureToken()
        val res = callJowo("SdkVideoCenter/getVideoDramaList", mapOf("vid" to (vid.toIntOrNull() ?: vid)), token)
        val dataObj = res?.optJSONObject("data")

        var title = "dmaxDRAMA Dizi"
        var cover: String? = null
        var totalEpisodes = 1

        val encInfo = dataObj?.optString("videoInfo")
        if (!encInfo.isNullOrEmpty()) {
            val dec = decryptAes(encInfo)
            val lastBrace = dec.lastIndexOf('}')
            if (lastBrace != -1) {
                val infoJson = runCatching { JSONObject(dec.substring(0, lastBrace + 1)) }.getOrNull()
                title = infoJson?.optString("name") ?: title
                cover = infoJson?.optString("cover")
                totalEpisodes = infoJson?.optInt("dramaCount") ?: 1
            }
        }

        val episodes = mutableListOf<Episode>()
        val encList = dataObj?.optString("list")
        if (!encList.isNullOrEmpty()) {
            val dec = decryptAes(encList)
            val lastBracket = dec.lastIndexOf(']')
            if (lastBracket != -1) {
                val epsArray = runCatching { JSONArray(dec.substring(0, lastBracket + 1)) }.getOrNull()
                if (epsArray != null) {
                    for (i in 0 until epsArray.length()) {
                        val epObj = epsArray.optJSONObject(i) ?: continue
                        val epNum = epObj.optInt("dramaNum", i + 1)
                        episodes.add(
                            newEpisode("dmaxdrama://$vid/$epNum") {
                                this.name = "Bölüm $epNum"
                                this.episode = epNum
                                this.season = 1
                                this.posterUrl = cover
                            }
                        )
                    }
                }
            }
        }

        if (episodes.isEmpty()) {
            for (epNum in 1..totalEpisodes) {
                episodes.add(
                    newEpisode("dmaxdrama://$vid/$epNum") {
                        this.name = "Bölüm $epNum"
                        this.episode = epNum
                        this.season = 1
                        this.posterUrl = cover
                    }
                )
            }
        }

        return newTvSeriesLoadResponse(title, "dmaxdrama://$vid", TvType.AsianDrama, episodes) {
            this.posterUrl = cover
            this.tags = listOf("Dikey Drama", "Kısa Dizi", "dmaxDRAMA")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pathPart = data.substringAfter("dmaxdrama://").substringBefore("?").trim('/')
        val parts = pathPart.split("/")
        val vid = parts.getOrNull(0) ?: return false
        val epNum = parts.getOrNull(1)?.toIntOrNull() ?: 1

        val token = ensureToken()
        val res = callJowo("SdkVideoCenter/getVideoDramaList", mapOf("vid" to (vid.toIntOrNull() ?: vid)), token)
        val encList = res?.optJSONObject("data")?.optString("list") ?: return false

        val dec = decryptAes(encList)
        val lastBracket = dec.lastIndexOf(']')
        if (lastBracket == -1) return false
        val epsArray = runCatching { JSONArray(dec.substring(0, lastBracket + 1)) }.getOrNull() ?: return false

        var targetEp: JSONObject? = null
        for (i in 0 until epsArray.length()) {
            val epObj = epsArray.optJSONObject(i) ?: continue
            if (epObj.optInt("dramaNum") == epNum) {
                targetEp = epObj
                break
            }
        }
        if (targetEp == null && epsArray.length() > 0) {
            targetEp = epsArray.optJSONObject(epNum - 1)
        }
        if (targetEp == null) return false

        val fileId = targetEp.optString("fileId")
        val playerSign = targetEp.optString("playerSign")
        if (fileId.isEmpty() || playerSign.isEmpty()) return false

        val playInfoUrl = "https://playvideo.qcloud.com/getplayinfo/v4/1500039468/$fileId?psign=$playerSign"
        val playInfoRes = app.get(playInfoUrl, headers = mapOf("User-Agent" to "okhttp/4.9.2")).text
        val playJson = JSONObject(playInfoRes)
        val streamingInfo = playJson.optJSONObject("media")?.optJSONObject("streamingInfo") ?: return false
        val drmToken = streamingInfo.optString("drmToken")
        val drmOutputs = streamingInfo.optJSONArray("drmOutput")
        val hlsUrl = drmOutputs?.optJSONObject(0)?.optString("url") ?: return false

        val path = hlsUrl.substringBefore("?")
        val query = hlsUrl.substringAfter("?", "")
        val basePath = path.substringBeforeLast("/")
        val fname = path.substringAfterLast("/")
        val voddrmUrl = if (drmToken.isNotEmpty()) {
            "$basePath/voddrm.token.$drmToken.$fname" + (if (query.isNotEmpty()) "?$query" else "")
        } else {
            hlsUrl
        }

        callback.invoke(
            ExtractorLink(
                source = name,
                name = "$name HD (HLS)",
                url = voddrmUrl,
                referer = "https://openapi.jowo.tv/",
                quality = Qualities.P1080.value,
                type = ExtractorLinkType.M3U8
            )
        )

        return true
    }
}
