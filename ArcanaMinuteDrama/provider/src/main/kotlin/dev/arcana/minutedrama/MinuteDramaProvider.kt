package dev.arcana.minutedrama

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.jsoup.Jsoup

class MinuteDramaProvider : MainAPI() {
    override var name = "(Arcana Drama) MinuteDrama"
    override var mainUrl = "https://minutedrama.com"
    override var lang = "en"
    override var supportedTypes = setOf(TvType.TvSeries)
    override val hasMainPage = true
    override val mainPage = mainPageOf(
        "multi" to "Multi Lang · İlk bölüm önizlemeleri",
        "en" to "Eng Lang · İlk bölüm önizlemeleri"
    )
    // Known editions from the publisher index. Recheck subtitle options whenever playback starts.
    private val multiIds = setOf("100", "101", "102", "104", "105", "106", "108", "109", "110", "111", "112", "113", "115", "117", "119", "121", "122", "123", "124", "125", "127", "128", "129", "130", "131", "132", "133", "134", "135", "137", "138", "139", "142", "143", "144", "145", "146", "147", "148", "149", "632", "633", "634", "635", "636", "70", "71", "72", "73", "74", "76", "77", "78", "79", "80", "81", "82", "83", "84", "85", "87", "88", "89", "90", "91", "92", "93", "94", "95", "96", "97", "98", "99")
    private val slugPattern = Regex("[a-z0-9-]+/[1-9][0-9]*")
    private val gate = Mutex()
    private var updated = 0L
    private var cached = emptyList<Card>()
    private data class Card(val slug:String, val title:String, val image:String)

    private suspend fun cards():List<Card> = gate.withLock {
        val now = android.os.SystemClock.elapsedRealtime()
        if (cached.isNotEmpty() && now - updated < 180000L) return@withLock cached
        val page = Jsoup.parse(app.get("$mainUrl/en/", timeout=12L).text)
        val fresh = page.select("a[href^=/en/tv-desc/]").mapNotNull { link ->
            val slug = link.attr("href").removePrefix("/en/tv-desc/")
            val image = link.selectFirst("img[alt]") ?: return@mapNotNull null
            val poster = image.attr("data-src").ifBlank { image.attr("src") }
            val title = image.attr("alt").trim()
            if (!slugPattern.matches(slug) || title.isBlank()) return@mapNotNull null
            Card(slug,title,poster.takeIf { it.startsWith("$mainUrl/cover/") }.orEmpty())
        }.distinctBy { it.slug }
        if (fresh.isNotEmpty()) { cached=fresh; updated=now }
        fresh
    }

    private fun results(list:List<Card>) = list.map { c ->
        newTvSeriesSearchResponse(c.title, "$mainUrl/en/tv-desc/${c.slug}", TvType.TvSeries) {
            posterUrl = c.image
        }
    }

    override suspend fun getMainPage(page:Int, request:MainPageRequest):HomePageResponse {
        val all=if(request.data=="multi") cards().filter { it.slug.substringAfter('/') in multiIds } else cards()
        val offset=(page.coerceAtLeast(1)-1).toLong()*24L
        val slice=if (offset>=all.size) emptyList() else all.drop(offset.toInt()).take(24)
        return newHomePageResponse(request.name,results(slice),offset+slice.size<all.size)
    }
    override suspend fun search(query:String):List<SearchResponse> =
        results(cards().filter { it.title.contains(query.trim(),ignoreCase=true) })

    private data class Preview(val video:String, val tracks:Map<String,String>)
    private suspend fun preview(slug:String):Preview? {
        if (!slugPattern.matches(slug)) return null
        val html=app.get("$mainUrl/en/tv-detail/$slug",referer="$mainUrl/en/tv-desc/$slug",timeout=12L).text
        if (!html.contains("let tvId = \""+slug.substringAfter('/')+"\";") ||
            !html.contains("data-lang=\"en\"")) return null
        val first=html.substringAfter("window.videoData = [","").substringBefore("},")
        if (!Regex("""episodeNumber:\s*1\s*,""").containsMatchIn(first) ||
            !Regex("""index:\s*0\s*,""").containsMatchIn(first)) return null
        val video=Regex("""videoUrl:\s*"(https://cdn3\.minutedrama\.com/[^"\\\s]+)" """.trim()).find(first)?.groupValues?.get(1) ?: return null
        val tracks=linkedMapOf<String,String>()
        if (first.contains("videoId: \"1\"") && first.contains("textTrackUrl: \"https://sf.minutedrama.com/vtt/")) {
            val id=slug.substringAfter('/')
            val doc=Jsoup.parse(html)
            for (option in doc.select(".subtitle-option[data-lang][data-version]")) {
                val lang=option.attr("data-lang")
                val version=option.attr("data-version")
                if (Regex("[a-z]{2,3}(-[a-z]{2})?").matches(lang) && Regex("[0-9]{1,3}").matches(version)) {
                    tracks[lang]="https://sf.minutedrama.com/vtt/$lang/version-$version/${id}_1_$lang.vtt"
                }
            }
        }
        return Preview(video,tracks)
    }

    override suspend fun load(url:String):LoadResponse? {
        val prefix="$mainUrl/en/tv-desc/"
        if (!url.startsWith(prefix)) return null
        val slug=url.removePrefix(prefix)
        val c=cards().firstOrNull { it.slug==slug } ?: return null
        val edition=preview(slug) ?: return null
        val ep=newEpisode(JSONObject().put("preview",slug).toString()) {
            season=1; episode=1; name="Eng Lang · İlk bölüm önizlemesi"
        }
        return newTvSeriesLoadResponse(c.title,url,TvType.TvSeries,listOf(ep)) {
            posterUrl=c.image
            plot="Eng Lang · Yalnız ilk bölüm. Devamı yayıncının kendi oynatıcısında."
            tags=if (edition.tracks.size>1) listOf("Eng Lang","Multi Lang") else listOf("Eng Lang")
        }
    }

    override suspend fun loadLinks(data:String,isCasting:Boolean,subtitleCallback:(SubtitleFile)->Unit,callback:(ExtractorLink)->Unit):Boolean {
        val slug=runCatching { JSONObject(data).getString("preview") }.getOrNull() ?: return false
        val link=preview(slug) ?: return false
        for ((lang,track) in link.tracks) subtitleCallback(newSubtitleFile(lang,track) {})
        val badge=if(link.tracks.size>1) "Multi Lang" else "Eng Lang"
        callback(newExtractorLink(source=name,name="MinuteDrama · $badge",url=link.video,type=ExtractorLinkType.VIDEO) {
            referer="$mainUrl/"
            headers=mapOf("Referer" to "$mainUrl/")
            quality=Qualities.Unknown.value
        })
        return true
    }
}
