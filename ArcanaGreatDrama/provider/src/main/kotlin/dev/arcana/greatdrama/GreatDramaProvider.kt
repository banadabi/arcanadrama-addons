package dev.arcana.greatdrama

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

class GreatDramaProvider : MainAPI() {
    override var name = "(Arcana Drama) GreatDrama"
    override var mainUrl = "https://wiojelt.github.io"
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)
    override var lang = "tr"
    override val hasMainPage = true
    override val hasQuickSearch = true

    companion object {
        private const val SITE_URL = "https://www.goodshort.com"
        const val DRAMA_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }

    override val mainPage = mainPageOf(
        "playlets" to "Öne Çıkan Popüler Diziler",
        "romance-137-playlets" to "Romantik & Aşk Dramaları",
        "urban-136-playlets" to "Şehir & Modern Dramalar",
        "fantasy-135-playlets" to "Fantastik & Büyülü",
        "superpower-140-playlets" to "Süper Güç & Alfa",
        "action-142-playlets" to "Aksiyon & Dövüş",
        "thriller-139-playlets" to "Gerilim & Heyecan",
        "suspense-149-playlets" to "Gizem & Dedektif",
        "myth-144-playlets" to "Mitoloji & Kurtadam",
        "ancient-141-playlets" to "Tarihi & Antik Dönem",
        "sci-fi-146-playlets" to "Bilim Kurgu Dramaları"
    )

    private fun extractInitialState(html: String): JSONObject? {
        val marker = "window.__INITIAL_STATE__="
        val idx = html.indexOf(marker)
        if (idx == -1) return null
        val start = idx + marker.length
        var end = html.indexOf(";(function()", start)
        if (end == -1) {
            end = html.indexOf("</script>", start)
        }
        if (end == -1) return null
        val jsonStr = html.substring(start, end).trim().trimEnd(';')
        return runCatching { JSONObject(jsonStr) }.getOrNull()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val targetUrl = if (page > 1) "$SITE_URL/dramas/${request.data}?page=$page" else "$SITE_URL/dramas/${request.data}"
        val html = runCatching {
            app.get(
                targetUrl,
                headers = mapOf(
                    "User-Agent" to DRAMA_UA,
                    "Accept-Language" to "tr-TR,tr;q=0.9,en-US;q=0.8,en;q=0.7"
                ),
                timeout = 15000L
            ).text
        }.getOrNull() ?: return newHomePageResponse(request.name, emptyList(), false)

        val state = extractInitialState(html) ?: return newHomePageResponse(request.name, emptyList(), false)
        val browse = state.optJSONObject("Browse") ?: JSONObject()
        val bookList = browse.optJSONArray("bookList") ?: JSONArray()
        val totalPage = browse.optInt("totalPage", 1)

        val items = mutableListOf<SearchResponse>()
        for (i in 0 until bookList.length()) {
            val book = bookList.optJSONObject(i) ?: continue
            val bookName = book.optString("bookName")
            val bookResourceUrl = book.optString("bookResourceUrl")
            val cover = book.optString("cover")

            if (bookName.isNotBlank() && bookResourceUrl.isNotBlank()) {
                // greatdrama:// dahili şeması ile harici web ikonu CloudStream'de gizlenir
                items.add(
                    newTvSeriesSearchResponse(bookName, "greatdrama://$bookResourceUrl", TvType.AsianDrama) {
                        this.posterUrl = cover
                    }
                )
            }
        }

        return newHomePageResponse(request.name, items, page < totalPage)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()

        val results = mutableListOf<SearchResponse>()
        val categories = listOf("playlets", "romance-137-playlets", "urban-136-playlets", "fantasy-135-playlets")

        for (cat in categories) {
            val html = runCatching {
                app.get(
                    "$SITE_URL/dramas/$cat",
                    headers = mapOf("User-Agent" to DRAMA_UA),
                    timeout = 10000L
                ).text
            }.getOrNull() ?: continue

            val state = extractInitialState(html) ?: continue
            val bookList = state.optJSONObject("Browse")?.optJSONArray("bookList") ?: continue

            for (i in 0 until bookList.length()) {
                val book = bookList.optJSONObject(i) ?: continue
                val bookName = book.optString("bookName")
                val bookResourceUrl = book.optString("bookResourceUrl")
                val cover = book.optString("cover")

                if (bookName.contains(q, ignoreCase = true) && bookResourceUrl.isNotBlank()) {
                    results.add(
                        newTvSeriesSearchResponse(bookName, "greatdrama://$bookResourceUrl", TvType.AsianDrama) {
                            this.posterUrl = cover
                        }
                    )
                }
            }
            if (results.size >= 10) break
        }

        return results.distinctBy { it.url }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse? {
        val slug = when {
            url.contains("greatdrama://") -> url.substringAfter("greatdrama://").substringBefore("?").trim('/')
            url.contains("/drama/") -> url.substringAfter("/drama/").substringBefore("?").trim('/')
            else -> url.substringAfterLast("/").substringBefore("?").trim('/')
        }
        if (slug.isBlank()) return null

        val dramaUrl = "$SITE_URL/drama/$slug"
        val html = runCatching {
            app.get(
                dramaUrl,
                headers = mapOf(
                    "User-Agent" to DRAMA_UA,
                    "Referer" to "$SITE_URL/"
                ),
                timeout = 15000L
            ).text
        }.getOrNull() ?: return null

        val state = extractInitialState(html) ?: return null
        val bookInfoModule = state.optJSONObject("BookInfoModule") ?: JSONObject()
        val book = bookInfoModule.optJSONObject("book") ?: JSONObject()
        val title = book.optString("bookName").ifBlank { "greatDRAMA Dizi" }
        val cover = book.optString("cover")
        val plot = book.optString("introduction")

        val chapterVoList = bookInfoModule.optJSONArray("chapterVoList") ?: JSONArray()
        val episodes = mutableListOf<Episode>()

        for (i in 0 until chapterVoList.length()) {
            val ch = chapterVoList.optJSONObject(i) ?: continue
            val m3u8 = ch.optString("m3u8Path")
            if (m3u8.isNotBlank() && m3u8.startsWith("http")) {
                val chName = ch.optString("chapterName").ifBlank { ch.optString("seoChapterName") }
                val index = ch.optInt("index", i) + 1
                val chCover = ch.optString("image").ifBlank { cover }
                episodes.add(
                    newEpisode(m3u8) {
                        this.name = if (chName.isNotBlank()) "Bölüm $chName" else "Bölüm $index"
                        this.episode = index
                        this.season = 1
                        this.posterUrl = chCover
                    }
                )
            }
        }

        if (episodes.isEmpty()) return null

        // greatdrama:// dahili şeması ile detay sayfasında web ikonu gizlenir
        return newTvSeriesLoadResponse(title, "greatdrama://$slug", TvType.AsianDrama, episodes) {
            this.posterUrl = cover
            this.plot = plot.ifBlank { "$title - greatDRAMA Dikey Kısa Dizi" }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        callback(
            ExtractorLink(
                source = name,
                name = "$name HLS",
                url = data,
                referer = "$SITE_URL/",
                quality = Qualities.P720.value,
                type = ExtractorLinkType.M3U8,
                headers = mapOf(
                    "User-Agent" to DRAMA_UA,
                    "Referer" to "$SITE_URL/"
                )
            )
        )
        return true
    }
}
