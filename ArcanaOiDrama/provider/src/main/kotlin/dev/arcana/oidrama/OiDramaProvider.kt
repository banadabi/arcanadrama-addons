package dev.arcana.oidrama

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class OiDramaProvider : MainAPI() {
    override var name = "(Arcana Drama) OiDrama"
    override var mainUrl = "https://wiojelt.github.io"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val API_BASE = "https://drama-api.thinkyeah.com"
        private const val APP_ID = "A136"
        private const val API_SECRET = "HVzu1P3bZWEvhLzWby3mCdA2Rgjr050-l1kkfMIzaWM"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
    }

    override val mainPage = mainPageOf(
        "tag:129" to "Kurt Adam & Alfa",
        "tag:169" to "Sevimli Çocuklar & Aile",
        "tag:170" to "CEO & Milyarder",
        "tag:174" to "Sözleşmeli Evlilik",
        "tag:177" to "Mirasçı Kadın (Heiress)",
        "tag:178" to "Gizli Kimlik & Varis",
        "tag:181" to "Yeniden Doğuş & Zaman Döngüsü",
        "tag:183" to "Savaş Tanrısı & Asker",
        "tag:185" to "Komedi & Beden Değişimi",
        "block:1" to "Popüler & Trend Dramalar"
    )

    private val dramaCache = ConcurrentHashMap<String, DramaMeta>()

    data class DramaMeta(
        val id: String,
        val name: String,
        val description: String?,
        val cover: String?,
        val episodeCount: Int
    )

    private fun hmacSha256(data: String, key: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val bytes = mac.doFinal(data.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun buildDramaUrl(drama: DramaMeta): String {
        val encName = URLEncoder.encode(drama.name, "UTF-8")
        val encCover = URLEncoder.encode(drama.cover ?: "", "UTF-8")
        val encDesc = URLEncoder.encode(drama.description ?: "", "UTF-8")
        return "oidrama://${drama.id}?name=$encName&ep=${drama.episodeCount}&cover=$encCover&desc=$encDesc"
    }

    private suspend fun fetchBlockDramas(blockId: String): List<DramaMeta> {
        return runCatching {
            val ts = (System.currentTimeMillis() / 1000).toString()
            val nonce = UUID.randomUUID().toString()
            val path = "/api/self/dramas/by_block_type"
            val canonical = "block_type_id=$blockId&language=en&version=3"
            val rawSign = "GET\n$path\n$ts\n$nonce\n$canonical"
            val sign = hmacSha256(rawSign, API_SECRET)

            val url = "$API_BASE$path?app_id=$APP_ID&timestamp=$ts&nonce=$nonce&sign=$sign&$canonical"
            val headers = mapOf(
                "Accept" to "application/json",
                "X-App-Id" to APP_ID,
                "X-Timestamp" to ts,
                "X-Nonce" to nonce,
                "X-Sign" to sign,
                "User-Agent" to USER_AGENT
            )

            val res = app.get(url, headers = headers).text
            val json = JSONObject(res)
            val dataObj = json.optJSONObject("data") ?: return emptyList()
            val dramaList = dataObj.optJSONArray("drama_list") ?: return emptyList()

            val list = mutableListOf<DramaMeta>()
            for (i in 0 until dramaList.length()) {
                val item = dramaList.getJSONObject(i)
                val id = item.optString("id", "")
                if (id.isEmpty()) continue
                val name = item.optString("name", "Bilinmeyen Dizi")
                val desc = item.optString("description", "")
                val cover = item.optString("thumbnail_large_url").ifEmpty {
                    item.optString("thumbnail_url")
                }
                val epCount = item.optInt("episode_count", item.optInt("actual_episode_count", 1)).coerceAtLeast(1)
                val meta = DramaMeta(id, name, desc, cover, epCount)
                dramaCache[id] = meta
                list.add(meta)
            }
            list
        }.getOrDefault(emptyList())
    }

    private suspend fun fetchTagDramas(tagId: String): List<DramaMeta> {
        return runCatching {
            val ts = (System.currentTimeMillis() / 1000).toString()
            val nonce = UUID.randomUUID().toString()
            val path = "/api/self/dramas/by_tag"
            val canonical = "language=en&tag_id=$tagId&version=3"
            val rawSign = "GET\n$path\n$ts\n$nonce\n$canonical"
            val sign = hmacSha256(rawSign, API_SECRET)

            val url = "$API_BASE$path?app_id=$APP_ID&timestamp=$ts&nonce=$nonce&sign=$sign&$canonical"
            val headers = mapOf(
                "Accept" to "application/json",
                "X-App-Id" to APP_ID,
                "X-Timestamp" to ts,
                "X-Nonce" to nonce,
                "X-Sign" to sign,
                "User-Agent" to USER_AGENT
            )

            val res = app.get(url, headers = headers).text
            val json = JSONObject(res)
            val dataObj = json.optJSONObject("data") ?: return emptyList()
            val dramaList = dataObj.optJSONArray("drama_list") ?: return emptyList()

            val list = mutableListOf<DramaMeta>()
            for (i in 0 until dramaList.length()) {
                val item = dramaList.getJSONObject(i)
                val id = item.optString("id", "")
                if (id.isEmpty()) continue
                val name = item.optString("name", "Bilinmeyen Dizi")
                val desc = item.optString("description", "")
                val cover = item.optString("thumbnail_large_url").ifEmpty {
                    item.optString("thumbnail_url")
                }
                val epCount = item.optInt("episode_count", item.optInt("actual_episode_count", 1)).coerceAtLeast(1)
                val meta = DramaMeta(id, name, desc, cover, epCount)
                dramaCache[id] = meta
                list.add(meta)
            }
            list
        }.getOrDefault(emptyList())
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val reqData = request.data
        val dramas = if (reqData.startsWith("tag:")) {
            fetchTagDramas(reqData.removePrefix("tag:"))
        } else {
            fetchBlockDramas(reqData.removePrefix("block:"))
        }
        val limit = 20
        val offset = (page - 1) * limit
        val pagedList = if (offset < dramas.size) {
            dramas.subList(offset, minOf(offset + limit, dramas.size))
        } else emptyList()

        val homeList = pagedList.map { drama ->
            newTvSeriesSearchResponse(drama.name, buildDramaUrl(drama), TvType.TvSeries) {
                this.posterUrl = drama.cover
            }
        }
        return newHomePageResponse(request.name, homeList, hasNext = offset + limit < dramas.size)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val trimmed = query.trim().lowercase()
        if (dramaCache.isEmpty()) {
            fetchBlockDramas("1")
            fetchTagDramas("170")
        }
        return dramaCache.values
            .filter { it.name.lowercase().contains(trimmed) || (it.description?.lowercase()?.contains(trimmed) == true) }
            .map { drama ->
                newTvSeriesSearchResponse(drama.name, buildDramaUrl(drama), TvType.TvSeries) {
                    this.posterUrl = drama.cover
                }
            }
    }

    override suspend fun load(url: String): LoadResponse {
        val dramaId = url.substringAfter("oidrama://").substringBefore("/").substringBefore("?").trim('/')

        val queryParams = runCatching {
            if (url.contains("?")) {
                url.substringAfter("?").split("&").associate {
                    val parts = it.split("=", limit = 2)
                    parts[0] to (parts.getOrNull(1)?.let { v -> URLDecoder.decode(v, "UTF-8") } ?: "")
                }
            } else emptyMap()
        }.getOrDefault(emptyMap())

        var meta = dramaCache[dramaId]
        val nameFromUrl = queryParams["name"]?.takeIf { it.isNotEmpty() }
        val epCountFromUrl = queryParams["ep"]?.toIntOrNull()
        val coverFromUrl = queryParams["cover"]?.takeIf { it.isNotEmpty() }
        val descFromUrl = queryParams["desc"]?.takeIf { it.isNotEmpty() }

        if (meta == null && nameFromUrl != null && epCountFromUrl != null) {
            meta = DramaMeta(dramaId, nameFromUrl, descFromUrl, coverFromUrl, epCountFromUrl)
            dramaCache[dramaId] = meta
        }

        if (meta == null) {
            val tags = listOf("block:1", "tag:170", "tag:167", "tag:174", "tag:173", "tag:172")
            for (t in tags) {
                if (t.startsWith("tag:")) fetchTagDramas(t.removePrefix("tag:"))
                else fetchBlockDramas(t.removePrefix("block:"))
                meta = dramaCache[dramaId]
                if (meta != null) break
            }
        }

        val title = meta?.name ?: nameFromUrl ?: "oiDRAMA Dizi"
        val desc = meta?.description ?: descFromUrl
        val poster = meta?.cover ?: coverFromUrl
        val totalEpisodes = meta?.episodeCount ?: epCountFromUrl ?: 1

        val episodes = (1..totalEpisodes).map { epNum ->
            newEpisode("oidrama://$dramaId/$epNum") {
                this.name = "Bölüm $epNum"
                this.episode = epNum
                this.season = 1
                this.posterUrl = poster
            }
        }

        return newTvSeriesLoadResponse(title, "oidrama://$dramaId", TvType.TvSeries, episodes) {
            this.plot = desc
            this.posterUrl = poster
            this.tags = listOf("Dikey Drama", "Kısa Dizi", "oiDRAMA")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val pathPart = data.substringAfter("oidrama://").substringBefore("?").trim('/')
        val parts = pathPart.split("/")
        val dramaId = parts.getOrNull(0) ?: return false
        val epNum = parts.getOrNull(1)?.toIntOrNull() ?: 1

        val ts = (System.currentTimeMillis() / 1000).toString()
        val nonce = UUID.randomUUID().toString()
        val path = "/api/self/v3/drama/play"
        val canonical = "drama_id=$dramaId&ep_number=$epNum&language=en&version=3"
        val rawSign = "POST\n$path\n$ts\n$nonce\n$canonical"
        val sign = hmacSha256(rawSign, API_SECRET)

        val url = "$API_BASE$path?app_id=$APP_ID&timestamp=$ts&nonce=$nonce&sign=$sign"
        val bodyJson = JSONObject().apply {
            put("drama_id", dramaId)
            put("ep_number", epNum)
            put("language", "en")
            put("version", 3)
        }

        val headers = mapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "X-App-Id" to APP_ID,
            "X-Timestamp" to ts,
            "X-Nonce" to nonce,
            "X-Sign" to sign,
            "User-Agent" to USER_AGENT
        )

        val res = app.post(url, headers = headers, requestBody = bodyJson.toString().toRequestBody(JSON_MEDIA)).text
        val json = JSONObject(res)
        val dataObj = json.optJSONObject("data") ?: return false
        val videoUrl = dataObj.optString("video_url")
        val fallback = dataObj.optString("fallback_video_url")

        var found = false
        if (videoUrl.isNotEmpty()) {
            callback.invoke(
                ExtractorLink(
                    source = name,
                    name = "$name HLS",
                    url = videoUrl,
                    referer = "https://drama-api.thinkyeah.com/",
                    quality = Qualities.P1080.value,
                    type = ExtractorLinkType.M3U8
                )
            )
            found = true
        }

        if (fallback.isNotEmpty()) {
            callback.invoke(
                ExtractorLink(
                    source = name,
                    name = "$name MP4 HD",
                    url = fallback,
                    referer = "",
                    quality = Qualities.P720.value,
                    type = ExtractorLinkType.VIDEO
                )
            )
            found = true
        }

        val videosArr = dataObj.optJSONArray("videos")
        if (videosArr != null) {
            for (v in 0 until videosArr.length()) {
                val vObj = videosArr.optJSONObject(v) ?: continue
                val vUrl = vObj.optString("url")
                val resLabel = vObj.optString("resolution", "720p")
                if (vUrl.isNotEmpty() && vUrl != fallback) {
                    callback.invoke(
                        ExtractorLink(
                            source = name,
                            name = "$name MP4 $resLabel",
                            url = vUrl,
                            referer = "",
                            quality = if (resLabel.contains("1080")) Qualities.P1080.value else Qualities.P720.value,
                            type = ExtractorLinkType.VIDEO
                        )
                    )
                    found = true
                }
            }
        }

        return found
    }
}
