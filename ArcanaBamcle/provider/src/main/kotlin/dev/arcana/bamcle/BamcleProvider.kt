package dev.arcana.bamcle

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class BamcleProvider : MainAPI() {
    override var name = "(Arcana Drama) Bamcle"
    override var mainUrl = "https://bamcle.com"
    override var lang = "tr"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val API_BASE = "https://api.bamcle.com"
        private const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
    }

    override val mainPage = mainPageOf(
        "home:top10" to "Bugünün Top 10’u",
        "sort:popular" to "Popüler İçerikler",
        "col:yukselenler" to "Bu Hafta Yükselenler",
        "col:yeni-eklenenler" to "Yeni Eklenenler",
        "col:pes-pese-izlenenler" to "Peş Peşe İzlenenler",
        "col:evlilik-sozlesmeli-ask" to "Evlilik ve Sözleşmeli Aşk",
        "col:aile-bebek" to "Aile ve Bebek",
        "col:fantastik-dogaustu" to "Fantastik ve Doğaüstü",
        "col:ceo-milyarder-mafya" to "CEO, Milyarder ve Mafya",
        "col:gizli-kimlik-varis" to "Gizli Kimlik ve Varis",
        "col:intikam-hesaplasma" to "İntikam ve Hesaplaşma",
        "col:kurtadam-vampir" to "Kurtadam ve Vampir",
        "col:bosanma-pismanlik" to "Boşanma ve Pişmanlık",
        "col:tarihi-saray" to "Tarihi ve Saray",
        "col:gerilim-aksiyon" to "Gerilim ve Aksiyon",
        "col:yeniden-dogus-ikinci-sans" to "Yeniden Doğuş ve İkinci Şans",
        "col:yukselis-guclu-donus" to "Yükseliş ve Güçlü Dönüş",
        "col:genclik-kampus" to "Gençlik ve Kampüs",
        "col:romantik-ask" to "Romantik Aşk",
        "col:guclu-kadin" to "Güçlü Kadın",
        "col:komedi-tatli" to "Komedi ve Tatlı"
    )

    @Volatile
    private var homeCache: Pair<Long, JSONObject>? = null

    private fun apiHeaders(): Map<String, String> = mapOf(
        "User-Agent" to USER_AGENT,
        "Origin" to mainUrl,
        "Referer" to "$mainUrl/",
        "Accept" to "application/json"
    )

    private fun mediaHeaders(): Map<String, String> = mapOf(
        "User-Agent" to USER_AGENT,
        "Origin" to mainUrl,
        "Referer" to "$mainUrl/"
    )

    private fun encode(v: String): String = URLEncoder.encode(v, "UTF-8")

    private suspend fun getJson(path: String): JSONObject? {
        val url = if (path.startsWith("http")) path else "$API_BASE$path"
        return runCatching {
            val res = app.get(url, headers = apiHeaders(), timeout = 20L)
            if (res.isSuccessful) JSONObject(res.text) else null
        }.getOrNull()
    }

    private suspend fun getCachedHome(): JSONObject? {
        homeCache?.takeIf { System.currentTimeMillis() - it.first < 120_000L }?.let { return it.second }
        return getJson("/home")?.also { homeCache = System.currentTimeMillis() to it }
    }

    private fun parseCard(obj: JSONObject): SearchResponse? {
        val slug = obj.optString("slug").trim()
        val title = obj.optString("title").trim()
        if (slug.isBlank() || title.isBlank()) return null
        val poster = obj.optString("poster_vertical").takeIf { it.isNotBlank() && it != "null" }
            ?: obj.optString("poster_horizontal").takeIf { it.isNotBlank() && it != "null" }
        val url = "$mainUrl/dizi/$slug"
        return newTvSeriesSearchResponse(title, url, TvType.AsianDrama) {
            this.posterUrl = poster
        }
    }

    private fun parseItemsArray(arr: JSONArray?): List<SearchResponse> {
        if (arr == null) return emptyList()
        val list = mutableListOf<SearchResponse>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val card = parseCard(obj) ?: continue
            if (seen.add(card.url)) list.add(card)
        }
        return list
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        val key = request.data
        return when {
            key.startsWith("home:") -> {
                if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val home = getCachedHome() ?: return null
                val field = key.removePrefix("home:")
                val items = parseItemsArray(home.optJSONArray(field))
                newHomePageResponse(request.name, items, hasNext = false)
            }
            key.startsWith("sort:") -> {
                val sort = key.removePrefix("sort:")
                val json = getJson("/content?sort=${encode(sort)}&page=$page") ?: return null
                val items = parseItemsArray(json.optJSONArray("items"))
                val totalPages = json.optInt("pages", 1)
                newHomePageResponse(request.name, items, hasNext = page < totalPages && items.isNotEmpty())
            }
            key.startsWith("col:") -> {
                if (page > 1) return newHomePageResponse(request.name, emptyList(), hasNext = false)
                val slug = key.removePrefix("col:")
                val json = getJson("/collections/${encode(slug)}") ?: return null
                val items = parseItemsArray(json.optJSONArray("items"))
                newHomePageResponse(request.name, items, hasNext = false)
            }
            key.startsWith("genre:") -> {
                val genreId = key.removePrefix("genre:")
                val json = getJson("/content?genre=${encode(genreId)}&sort=popular&page=$page") ?: return null
                val items = parseItemsArray(json.optJSONArray("items"))
                val totalPages = json.optInt("pages", 1)
                newHomePageResponse(request.name, items, hasNext = page < totalPages && items.isNotEmpty())
            }
            else -> null
        }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val json = getJson("/search?q=${encode(q)}&page=1") ?: return emptyList()
        return parseItemsArray(json.optJSONArray("items"))
    }

    private fun extractSlug(url: String): String {
        val cleaned = url.trim().substringBefore("?").substringBefore("#").trimEnd('/')
        return when {
            cleaned.startsWith("bamcle://") -> cleaned.removePrefix("bamcle://").trim('/')
            cleaned.contains("/dizi/") -> cleaned.substringAfter("/dizi/").substringBefore("/")
            else -> cleaned.substringAfterLast("/")
        }
    }

    private fun buildEpisodePayload(
        slug: String,
        episodeId: Long,
        streamUrl: String,
        subtitles: JSONArray?
    ): String {
        val subArr = JSONArray()
        if (subtitles != null) {
            for (i in 0 until subtitles.length()) {
                val s = subtitles.optJSONObject(i) ?: continue
                val sUrl = s.optString("url").trim()
                if (sUrl.isBlank()) continue
                val langCode = s.optString("language").trim().ifBlank { "tr" }
                subArr.put(JSONObject().apply {
                    put("lang", langCode)
                    put("url", sUrl)
                })
            }
        }
        return JSONObject().apply {
            put("slug", slug)
            put("episodeId", episodeId)
            put("streamUrl", streamUrl)
            put("subtitles", subArr)
        }.toString()
    }

    override suspend fun load(url: String): LoadResponse? {
        val slug = extractSlug(url)
        if (slug.isBlank()) return null
        val json = getJson("/content/slug/${encode(slug)}") ?: return null
        val content = json.optJSONObject("content") ?: return null

        val title = content.optString("title").trim().ifBlank { slug }
        val plot = content.optString("description").takeIf { it.isNotBlank() && it != "null" }
        val poster = content.optString("poster_vertical").takeIf { it.isNotBlank() && it != "null" }
            ?: content.optString("poster_horizontal").takeIf { it.isNotBlank() && it != "null" }
        val bgPoster = content.optString("poster_horizontal").takeIf { it.isNotBlank() && it != "null" }
            ?: poster
        val year = content.optInt("year", 0).takeIf { it > 1900 }

        val tags = mutableListOf<String>()
        val genresArr = content.optJSONArray("genres")
        if (genresArr != null) {
            for (i in 0 until genresArr.length()) {
                val g = genresArr.optJSONObject(i)?.optString("name")?.trim()
                if (!g.isNullOrBlank()) tags.add(g)
            }
        }

        val episodes = mutableListOf<Episode>()
        val seasonsArr = content.optJSONArray("seasons")
        if (seasonsArr != null && seasonsArr.length() > 0) {
            val seasonList = (0 until seasonsArr.length())
                .mapNotNull { seasonsArr.optJSONObject(it) }
                .sortedBy { it.optInt("number", 1) }

            for (seasonObj in seasonList) {
                val seasonNum = seasonObj.optInt("number", 1).coerceAtLeast(1)
                val epsArr = seasonObj.optJSONArray("episodes") ?: continue
                val epList = (0 until epsArr.length())
                    .mapNotNull { epsArr.optJSONObject(it) }
                    .sortedBy { it.optInt("number", 0) }

                for (epObj in epList) {
                    val epNum = epObj.optInt("number", episodes.size + 1)
                    val epId = epObj.optLong("id", epNum.toLong())
                    val epTitle = epObj.optString("title").trim().ifBlank { "Bölüm $epNum" }
                    val streamUrl = epObj.optString("stream_url").trim()
                    if (streamUrl.isBlank() || streamUrl == "null") continue
                    val thumb = epObj.optString("thumbnail_url").takeIf { it.isNotBlank() && it != "null" }
                    val payload = buildEpisodePayload(slug, epId, streamUrl, epObj.optJSONArray("subtitles"))
                    episodes.add(
                        newEpisode(payload) {
                            this.name = epTitle
                            this.season = seasonNum
                            this.episode = epNum
                            this.posterUrl = thumb
                        }
                    )
                }
            }
        } else {
            val directStream = content.optString("stream_url").trim()
            if (directStream.isNotBlank() && directStream != "null") {
                val payload = buildEpisodePayload(slug, 1L, directStream, content.optJSONArray("subtitles"))
                episodes.add(
                    newEpisode(payload) {
                        this.name = title
                        this.season = 1
                        this.episode = 1
                        this.posterUrl = poster
                    }
                )
            }
        }

        return newTvSeriesLoadResponse(title, "$mainUrl/dizi/$slug", TvType.AsianDrama, episodes) {
            this.posterUrl = poster
            this.backgroundPosterUrl = bgPoster
            this.plot = plot
            this.year = year
            this.tags = tags
        }
    }

    private suspend fun resolveFinalUrl(url: String): String {
        if (!url.contains("api.bamcle.com/stream/")) return url
        return runCatching {
            val res = app.head(url, headers = mediaHeaders(), allowRedirects = false, timeout = 12L)
            val loc = res.headers["Location"] ?: res.headers["location"]
            if (!loc.isNullOrBlank() && loc.startsWith("http")) loc else url
        }.getOrDefault(url)
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val obj = runCatching { JSONObject(data) }.getOrNull()
        var streamUrl = obj?.optString("streamUrl")?.trim().orEmpty()
        val subsArr = obj?.optJSONArray("subtitles")

        if (streamUrl.isBlank() && data.startsWith("http")) {
            streamUrl = data.trim()
        }
        if (streamUrl.isBlank()) return false

        if (subsArr != null) {
            val subs = mutableListOf<Pair<String, String>>()
            for (i in 0 until subsArr.length()) {
                val s = subsArr.optJSONObject(i) ?: continue
                val sUrl = s.optString("url").trim()
                val langCode = s.optString("lang").trim().ifBlank { "tr" }
                if (sUrl.isNotBlank()) subs.add(langCode to sUrl)
            }
            subs.sortedByDescending { it.first.equals("tr", ignoreCase = true) }
                .forEach { (langCode, subUrl) ->
                    val finalSub = resolveFinalUrl(subUrl)
                    subtitleCallback.invoke(
                        newSubtitleFile(langCode, finalSub) {
                            this.headers = mediaHeaders()
                        }
                    )
                }
        }

        val finalVideo = resolveFinalUrl(streamUrl)
        val linkType = if (finalVideo.contains(".m3u8", ignoreCase = true)) {
            ExtractorLinkType.M3U8
        } else {
            ExtractorLinkType.VIDEO
        }

        callback.invoke(
            newExtractorLink(
                source = name,
                name = name,
                url = finalVideo,
                type = linkType
            ) {
                this.referer = "$mainUrl/"
                this.quality = Qualities.Unknown.value
                this.headers = mediaHeaders()
            }
        )
        return true
    }
}
