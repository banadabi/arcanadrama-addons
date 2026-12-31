package dev.arcana.lovedrama

import com.lagradost.cloudstream3.*
import android.os.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

class LoveDramaProvider : MainAPI() {
    override var mainUrl = "https://loveshots.fun"
    override var name = "(Arcana Drama) LoveDrama"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)

    companion object {
        private const val RTDB_BASE = "https://loveshots-148dc-default-rtdb.firebaseio.com/app/v2"
        private const val SEARCH_BASE = "https://web.itranscribe.co/interdrama/api/recommend"
        private const val STREAM_SIGN_SECRET = "28a08a378cb34a2294eefb5ea8788c61"
        private const val STREAM_HOST = "https://inter-itranscribe.ydstatic.com"

        private fun md5(input: String): String {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }

    override val mainPage = mainPageOf(
        "trending" to "Günün Trendleri",
        "rankings:hot" to "En Çok İzlenenler",
        "rankings:romance" to "Romantik & Aşk Dizileri",
        "rankings:original" to "Orijinal Başyapıtlar",
        "newRelease" to "Yeni Çıkan Diziler",
        "originals" to "Özel Yapımlar",
        "banner" to "Editörün Seçtikleri",
        "feed" to "Tüm Popüler Diziler"
    )

    private val homeLock = Mutex()
    private var cachedHome: Pair<Long, JSONObject>? = null

    private suspend fun home(): JSONObject = homeLock.withLock {
        cachedHome?.takeIf { SystemClock.elapsedRealtime() - it.first < 120_000L }
            ?.let { return@withLock it.second }
        val text = app.get(
            "$RTDB_BASE/home_v2.json",
            headers = mapOf("User-Agent" to "Mozilla/5.0"),
            timeout = 15L
        ).text
        val root = JSONObject(text)
        if ((root.optJSONObject("dramaSummary")?.length() ?: 0) > 0) {
            cachedHome = SystemClock.elapsedRealtime() to root
        }
        root
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
        val root = home()
        val summaryMap = root.optJSONObject("dramaSummary") ?: JSONObject()
        val keysArray = if (request.data.startsWith("rankings:")) {
            val subKey = request.data.removePrefix("rankings:")
            root.optJSONObject("rankings")?.optJSONArray(subKey)
        } else {
            root.optJSONArray(request.data)
        } ?: return null

        val searchResponses = mutableListOf<SearchResponse>()
        for (i in 0 until keysArray.length()) {
            val dramaId = if (keysArray.optJSONObject(i) != null) {
                keysArray.optJSONObject(i)?.optString("id") ?: continue
            } else {
                keysArray.optString(i)
            }
            if (dramaId.isNullOrEmpty()) continue
            val dramaObj = summaryMap.optJSONObject(dramaId)
            val titleName = dramaObj?.optString("name")?.takeIf { it.isNotEmpty() } ?: dramaId
            val poster = dramaObj?.optString("coverUrl")?.takeIf { it.isNotEmpty() }
            searchResponses.add(
                newTvSeriesSearchResponse(titleName, "lovedrama://$dramaId", TvType.AsianDrama) {
                    this.posterUrl = poster
                }
            )
        }

        return newHomePageResponse(request.name, searchResponses, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val searchUrl = "$SEARCH_BASE/search?keyword=$query"
        val resp = app.get(
            searchUrl,
            headers = mapOf("User-Agent" to "Mozilla/5.0")
        ).text

        val root = JSONObject(resp)
        val dataArr = root.optJSONArray("data") ?: return emptyList()
        val covers = homeLock.withLock { cachedHome?.second?.optJSONObject("dramaSummary") }
        val results = mutableListOf<SearchResponse>()

        for (i in 0 until dataArr.length()) {
            val item = dataArr.optJSONObject(i) ?: continue
            val dramaId = item.optString("dramaId")
            if (dramaId.isNullOrEmpty()) continue
            val dramaName = item.optString("dramaName", "Dizi")

            val coverUrl = item.optString("coverUrl").takeIf { it.isNotBlank() }
                ?: covers?.optJSONObject(dramaId)?.optString("coverUrl")?.takeIf { it.isNotBlank() }

            results.add(
                newTvSeriesSearchResponse(dramaName, "lovedrama://$dramaId", TvType.AsianDrama) {
                    this.posterUrl = coverUrl
                }
            )
        }

        return results
    }

    override suspend fun load(url: String): LoadResponse? {
        val dramaId = url.substringAfter("lovedrama://").substringAfterLast("/").substringBefore("?").trim('/')
        if (dramaId.isEmpty()) return null

        val detailUrl = "$RTDB_BASE/dramas/$dramaId.json"
        val dResp = app.get(detailUrl, headers = mapOf("User-Agent" to "Mozilla/5.0")).text
        val dJson = JSONObject(dResp)
        val title = dJson.optString("name", "loveDRAMA")
        val plot = dJson.optString("description")
        val poster = dJson.optString("coverUrl").takeIf { it.isNotEmpty() }

        val videosUrl = "$RTDB_BASE/dramas/$dramaId/videos.json"
        val vResp = app.get(videosUrl, headers = mapOf("User-Agent" to "Mozilla/5.0")).text
        val vObj = JSONObject(vResp)

        val episodes = mutableListOf<Episode>()
        val keys = vObj.keys()
        val vidList = mutableListOf<JSONObject>()
        while (keys.hasNext()) {
            val k = keys.next()
            val epObj = vObj.optJSONObject(k) ?: continue
            vidList.add(epObj)
        }

        vidList.sortBy { it.optInt("serialNo", 0) }

        for (ep in vidList) {
            val sNo = ep.optInt("serialNo", 0)
            val epNumber = sNo + 1
            val epPoster = ep.optString("coverUrl").takeIf { it.isNotEmpty() } ?: poster
            val h264 = ep.optString("h264Uri")
            val store = ep.optString("storeUri")
            val targetUri = if (h264.isNotEmpty()) h264 else store
            if (targetUri.isEmpty()) continue

            val playPayload = "lovedrama://play/$dramaId/$epNumber/$targetUri"

            episodes.add(
                newEpisode(playPayload) {
                    this.name = "$epNumber. Bölüm"
                    this.episode = epNumber
                    this.posterUrl = epPoster
                }
            )
        }

        return newTvSeriesLoadResponse(title, url, TvType.AsianDrama, episodes) {
            this.posterUrl = poster
            this.plot = plot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val uri = data.substringAfter("lovedrama://play/").substringAfterLast("/").substringBefore("?").trim()
        if (uri.isEmpty()) return false

        val nowSec = System.currentTimeMillis() / 1000
        val expiry = nowSec + 3600
        val rand = UUID.randomUUID().toString().replace("-", "0")
        val signStr = "/$uri-$expiry-$rand-0-$STREAM_SIGN_SECRET"
        val hash = md5(signStr).lowercase()
        val streamUrl = "$STREAM_HOST/$uri?auth_key=$expiry-$rand-0-$hash"

        callback.invoke(
            ExtractorLink(
                source = "loveDRAMA",
                name = "loveDRAMA 1080p VIP",
                url = streamUrl,
                referer = "https://www.loveshots.fun/",
                quality = Qualities.P1080.value,
                type = ExtractorLinkType.VIDEO
            )
        )

        return true
    }
}
