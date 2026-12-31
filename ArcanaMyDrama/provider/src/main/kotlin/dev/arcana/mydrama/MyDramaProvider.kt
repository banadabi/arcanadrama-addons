package dev.arcana.mydrama

import com.lagradost.cloudstream3.*
import android.os.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class MyDramaProvider : MainAPI() {
    override var name = "(Arcana Drama) MyDrama"
    override var mainUrl = "https://my-drama.com"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val PROJECT_ID = "dashdramas"
        private const val API_KEY = "AIzaSyD6NuUmm4FAQRxMf8wXQckaj2Z7FW91pXQ"
        private const val BASE_URL = "https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents"
        private const val QUERY_URL = "https://firestore.googleapis.com/v1/projects/$PROJECT_ID/databases/(default)/documents:runQuery?key=$API_KEY"
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }

    private val catalogueLock = Mutex()
    private var allSeriesCache: List<SearchResponse> = emptyList()
    private var allSeriesCacheTime = 0L

    override val mainPage = mainPageOf(
        "recent" to "Yeni Eklenen Diziler",
        "popular" to "Popüler Trend Diziler",
        "likes" to "En Çok Beğenilenler",
        "romance" to "Romantik & Aşk Dizileri",
        "werewolf" to "Kurt Adam & Doğaüstü",
        "billionaire" to "Milyarder & CEO / Mafya",
        "action" to "Aksiyon & Gerilim",
        "all" to "Tüm Kısa Diziler"
    )

    private fun parseDocToSearchResponse(doc: JSONObject): SearchResponse? {
        val namePath = doc.optString("name")
        val seriesId = namePath.substringAfterLast("/").trim()
        if (seriesId.isBlank()) return null

        val fields = doc.optJSONObject("fields") ?: return null
        val title = fields.optJSONObject("name")?.optString("stringValue")?.trim() ?: return null
        if (title.isBlank()) return null

        val cover = fields.optJSONObject("coverUrl")?.optString("stringValue")
            ?: fields.optJSONObject("clearCover")?.optString("stringValue")
            ?: ""

        val totalEpisodes = fields.optJSONObject("totalEpisodes")?.optString("integerValue")?.toIntOrNull()

        return newTvSeriesSearchResponse(
            name = title,
            url = "$mainUrl/series/$seriesId",
            type = TvType.AsianDrama
        ) {
            this.posterUrl = cover
            totalEpisodes?.let { this.episodes = it }
        }
    }

    private suspend fun queryFirestore(orderByField: String, limit: Int, offset: Int): List<SearchResponse> {
        val queryJson = JSONObject().apply {
            put("structuredQuery", JSONObject().apply {
                put("from", JSONArray().put(JSONObject().put("collectionId", "series")))
                put("orderBy", JSONArray().put(JSONObject().apply {
                    put("field", JSONObject().put("fieldPath", orderByField))
                    put("direction", "DESCENDING")
                }))
                put("limit", limit)
                put("offset", offset)
            })
        }

        val body = queryJson.toString().toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
        val response = runCatching {
            app.post(
                QUERY_URL,
                headers = mapOf(
                    "Content-Type" to "application/json",
                    "User-Agent" to USER_AGENT
                ),
                requestBody = body,
                timeout = 15L
            ).text
        }.getOrNull() ?: return emptyList()

        val jsonArray = runCatching { JSONArray(response) }.getOrNull() ?: return emptyList()
        val results = mutableListOf<SearchResponse>()
        for (i in 0 until jsonArray.length()) {
            val item = jsonArray.optJSONObject(i) ?: continue
            val doc = item.optJSONObject("document") ?: continue
            parseDocToSearchResponse(doc)?.let { results.add(it) }
        }
        return results
    }

    private suspend fun getAllSeriesCached(): List<SearchResponse> = catalogueLock.withLock {
        val now = SystemClock.elapsedRealtime()
        if (allSeriesCache.isNotEmpty() && (now - allSeriesCacheTime) < 15 * 60 * 1000L) {
            return@withLock allSeriesCache
        }

        val list = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()
        var pageToken: String? = null
        do {
            if (pageToken != null && !seen.add(pageToken)) return@withLock list
            val pageParam = if (pageToken != null) "&pageToken=$pageToken" else ""
            val url = "$BASE_URL/series?key=$API_KEY&pageSize=100$pageParam"
            val text = runCatching {
                app.get(url, headers = mapOf("User-Agent" to USER_AGENT), timeout = 15L).text
            }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                return@withLock list
            }

            val json = runCatching { JSONObject(text) }.getOrNull() ?: return@withLock list
            val docs = json.optJSONArray("documents")
            if (docs == null) return@withLock list
            for (i in 0 until docs.length()) {
                val doc = docs.optJSONObject(i) ?: continue
                parseDocToSearchResponse(doc)?.let { list.add(it) }
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)

        if (list.isNotEmpty()) {
            allSeriesCache = list
            allSeriesCacheTime = SystemClock.elapsedRealtime()
        }
        list
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = request.data
        val limit = 40
        val offset = (page - 1) * limit

        val items = when (target) {
            "recent" -> queryFirestore("updatedAt", limit, offset)
            "popular" -> queryFirestore("view", limit, offset)
            "likes" -> queryFirestore("likes", limit, offset)
            "romance" -> {
                val all = getAllSeriesCached()
                val filtered = all.filter {
                    val n = it.name.lowercase()
                    n.contains("love") || n.contains("marriage") || n.contains("bride") ||
                    n.contains("boss") || n.contains("romance") || n.contains("baby") || n.contains("kiss")
                }
                val start = minOf(offset, filtered.size)
                val end = minOf(start + limit, filtered.size)
                filtered.subList(start, end)
            }
            "werewolf" -> {
                val all = getAllSeriesCached()
                val filtered = all.filter {
                    val n = it.name.lowercase()
                    n.contains("werewolf") || n.contains("luna") || n.contains("alpha") ||
                    n.contains("mate") || n.contains("lycan") || n.contains("vampire") || n.contains("dragon")
                }
                val start = minOf(offset, filtered.size)
                val end = minOf(start + limit, filtered.size)
                filtered.subList(start, end)
            }
            "billionaire" -> {
                val all = getAllSeriesCached()
                val filtered = all.filter {
                    val n = it.name.lowercase()
                    n.contains("billionaire") || n.contains("ceo") || n.contains("mafia") ||
                    n.contains("heir") || n.contains("boss") || n.contains("rich")
                }
                val start = minOf(offset, filtered.size)
                val end = minOf(start + limit, filtered.size)
                filtered.subList(start, end)
            }
            "action" -> {
                val all = getAllSeriesCached()
                val filtered = all.filter {
                    val n = it.name.lowercase()
                    n.contains("game") || n.contains("kill") || n.contains("secret") ||
                    n.contains("spy") || n.contains("danger") || n.contains("death") || n.contains("revenge")
                }
                val start = minOf(offset, filtered.size)
                val end = minOf(start + limit, filtered.size)
                filtered.subList(start, end)
            }
            else -> {
                val all = getAllSeriesCached()
                val start = minOf(offset, all.size)
                val end = minOf(start + limit, all.size)
                all.subList(start, end)
            }
        }

        return newHomePageResponse(
            name = request.name,
            list = items,
            hasNext = items.size == limit
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim().lowercase()
        if (q.isBlank()) return emptyList()

        val all = getAllSeriesCached()
        return all.filter { it.name.lowercase().contains(q) }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val seriesId = when {
            url.contains("mydrama://") -> url.substringAfter("mydrama://").substringBefore("?").substringBefore("#").trim('/')
            url.contains("/series/") -> url.substringAfter("/series/").substringBefore("?").substringBefore("#").trim('/')
            else -> url.substringAfterLast("/").substringBefore("?").substringBefore("#").trim('/')
        }
        if (seriesId.isBlank()) return null

        val seriesDocUrl = "$BASE_URL/series/$seriesId?key=$API_KEY"
        val docText = runCatching {
            app.get(seriesDocUrl, headers = mapOf("User-Agent" to USER_AGENT), timeout = 15L).text
        }.getOrNull() ?: return null

        val docJson = runCatching { JSONObject(docText) }.getOrNull() ?: return null
        val fields = docJson.optJSONObject("fields") ?: return null

        val title = fields.optJSONObject("name")?.optString("stringValue")?.trim() ?: "My Drama"
        val poster = fields.optJSONObject("coverUrl")?.optString("stringValue")
            ?: fields.optJSONObject("clearCover")?.optString("stringValue")
            ?: ""

        val tagsArr = fields.optJSONObject("tags")?.optJSONObject("arrayValue")?.optJSONArray("values")
            ?: fields.optJSONObject("tagsSelector")?.optJSONObject("arrayValue")?.optJSONArray("values")
        val tagsList = mutableListOf<String>()
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val tObj = tagsArr.optJSONObject(i)?.optJSONObject("mapValue")?.optJSONObject("fields")
                val tName = tObj?.optJSONObject("name")?.optString("stringValue")
                    ?: tagsArr.optJSONObject(i)?.optString("stringValue")
                if (!tName.isNullOrBlank()) tagsList.add(tName)
            }
        }

        val totalEpisodes = fields.optJSONObject("totalEpisodes")?.optString("integerValue")?.toIntOrNull()
        val likes = fields.optJSONObject("likes")?.optString("integerValue")
        val views = fields.optJSONObject("view")?.optString("integerValue")

        val plotBuilder = StringBuilder()
        if (tagsList.isNotEmpty()) {
            plotBuilder.append("Kategoriler: ").append(tagsList.joinToString(", ")).append("\n")
        }
        if (!views.isNullOrBlank()) {
            plotBuilder.append("Görüntülenme: ").append(views).append(" | ")
        }
        if (!likes.isNullOrBlank()) {
            plotBuilder.append("Beğeni: ").append(likes).append("\n")
        }
        if (totalEpisodes != null && totalEpisodes > 0) {
            plotBuilder.append("Toplam Bölüm: ").append(totalEpisodes)
        }
        val plot = plotBuilder.toString().trim()

        // Fetch episodes
        val episodesUrl = "$BASE_URL/series/$seriesId/episodes?key=$API_KEY&pageSize=300"
        val epText = runCatching {
            app.get(episodesUrl, headers = mapOf("User-Agent" to USER_AGENT), timeout = 20L).text
        }.getOrNull()

        val epJson = epText?.let { runCatching { JSONObject(it) }.getOrNull() }
        val docs = epJson?.optJSONArray("documents")

        data class RawEp(
            val pos: Int,
            val title: String,
            val poster: String?,
            val payload: String
        )

        val rawEps = mutableListOf<RawEp>()
        if (docs != null) {
            for (i in 0 until docs.length()) {
                val epDoc = docs.optJSONObject(i) ?: continue
                val epFields = epDoc.optJSONObject("fields") ?: continue

            val pos = epFields.optJSONObject("position")?.optString("integerValue")?.toIntOrNull() ?: (i + 1)
            val epTitle = epFields.optJSONObject("title")?.optString("stringValue")?.takeIf { it.isNotBlank() } ?: "Bölüm $pos"
            val epPoster = epFields.optJSONObject("posterUrl")?.optString("stringValue")?.takeIf { it.isNotBlank() } ?: poster

            var videoUrl = epFields.optJSONObject("videoUrl")?.optString("stringValue") ?: ""
            if (videoUrl.isBlank()) {
                val vUrls = epFields.optJSONObject("videoUrls")?.optJSONObject("mapValue")?.optJSONObject("fields")
                if (vUrls != null && vUrls.length() > 0) {
                    val key = if (vUrls.has("en")) "en" else vUrls.keys().next()
                    videoUrl = vUrls.optJSONObject(key)?.optString("stringValue") ?: ""
                }
            }

            if (videoUrl.isBlank()) continue

            // Subtitles map
            val subsObj = epFields.optJSONObject("subs")?.optJSONObject("mapValue")?.optJSONObject("fields")
            val subsPayload = JSONObject()
            if (subsObj != null) {
                for (langKey in subsObj.keys()) {
                    val subUrl = subsObj.optJSONObject(langKey)?.optString("stringValue")
                    if (!subUrl.isNullOrBlank()) {
                        subsPayload.put(langKey, subUrl)
                    }
                }
            }

            val payload = JSONObject().apply {
                put("url", videoUrl)
                put("subs", subsPayload)
            }.toString()

            rawEps.add(RawEp(pos, epTitle, epPoster, payload))
        }
        }

        rawEps.sortBy { it.pos }

        val episodes = rawEps.map { ep ->
            newEpisode(ep.payload) {
                this.name = ep.title
                this.episode = ep.pos
                this.season = 1
                this.posterUrl = ep.poster
            }
        }

        return newTvSeriesLoadResponse(
            name = title,
            url = url,
            type = TvType.AsianDrama,
            episodes = episodes
        ) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tagsList
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        var streamUrl = ""
        if (data.startsWith("{")) {
            val json = JSONObject(data)
            streamUrl = json.optString("url")
            val subsObj = json.optJSONObject("subs")
            if (subsObj != null) {
                val langNames = mapOf(
                    "tr" to "Türkçe",
                    "en" to "English",
                    "de" to "Deutsch",
                    "fr" to "Français",
                    "es" to "Español",
                    "it" to "Italiano",
                    "pt" to "Português",
                    "pl" to "Polski",
                    "id" to "Bahasa Indonesia",
                    "cs" to "Čeština",
                    "ro" to "Română"
                )

                // Push Turkish first if present
                if (subsObj.has("tr")) {
                    val trUrl = subsObj.optString("tr")
                    if (trUrl.isNotBlank()) {
                        subtitleCallback(newSubtitleFile("Türkçe", trUrl))
                    }
                }

                for (key in subsObj.keys()) {
                    if (key == "tr") continue
                    val subUrl = subsObj.optString(key)
                    if (subUrl.isNotBlank()) {
                        val label = langNames[key] ?: key.uppercase()
                        subtitleCallback(newSubtitleFile(label, subUrl))
                    }
                }
            }
        } else {
            streamUrl = data
        }

        if (streamUrl.isBlank()) return false

        callback(
            newExtractorLink(
                source = name,
                name = "$name HD",
                url = streamUrl,
                type = ExtractorLinkType.M3U8
            ) {
                this.quality = Qualities.P720.value
                this.referer = ""
            }
        )
        return true
    }

    override fun getVideoInterceptor(extractorLink: ExtractorLink): Interceptor {
        return Interceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .build()
            chain.proceed(req)
        }
    }
}
