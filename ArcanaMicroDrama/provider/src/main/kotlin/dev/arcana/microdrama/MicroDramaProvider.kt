package dev.arcana.microdrama

import android.util.Base64
import com.lagradost.cloudstream3.*
import android.os.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import org.json.JSONObject
import java.util.UUID

class MicroDramaProvider : MainAPI() {
    override var mainUrl = "https://microdrama.app"
    override var name = "(Arcana Drama) MicroDrama"
    override val hasMainPage = true
    override var lang = "tr"
    override val hasQuickSearch = true
    override var supportedTypes = setOf(TvType.AsianDrama, TvType.TvSeries)

    companion object {
        private const val API_HOST = "https://etuq.janzhoutec.com"
        private const val SALT = "F2aJuVaOEHemRsav35QJ21LJWEKyy0PpWnE1SIF4NejyBgFoZC"

        private fun getHeaders(): Map<String, String> {
            val nowStr = System.currentTimeMillis().toString()
            return mapOf(
                "User-Agent" to "okhttp/4.12.0",
                "X-Aretur-Vprinc" to "3.8.1",
                "X-Ppro" to "com.shortbox.drama",
                "X-Dcash-Iclo" to UUID.randomUUID().toString(),
                "X-Rbee-Iclo" to nowStr,
                "X-Dbake-Iclo" to nowStr,
                "X-Phigh" to "PANGLE",
                "X-Dcash-Tdia" to "ANDROID",
                "X-Cmount-Vprinc" to "V2",
                "X-Twel" to nowStr
            )
        }

        fun deriveKey(headerSafe: String): ByteArray {
            val concat = headerSafe + SALT
            var r2 = -2128831035
            for (ch in concat) {
                r2 = ((r2 xor ch.code) * 16777619)
            }
            val r22 = r2 + (r2 shl 13)
            val r72 = (r22 shr 7) xor r22
            val r73 = r72 + (r72 shl 3)
            val r74 = r73 xor (r73 shr 17)
            val v = r74 + (r74 shl 5)
            val absVal = if (v < 0) {
                if (v == Int.MIN_VALUE) 2147483648L else (-v).toLong()
            } else {
                v.toLong()
            }
            var curr = absVal
            val bArr = ByteArray(8)
            for (i in 0 until 8) {
                bArr[i] = (curr and 0xFF).toByte()
                curr = curr ushr 8
            }
            return bArr
        }

        fun decryptBody(headerSafe: String?, bodyB64: String): String {
            if (headerSafe.isNullOrEmpty()) return bodyB64
            val key = deriveKey(headerSafe)
            val raw = runCatching { Base64.decode(bodyB64.trim(), Base64.DEFAULT) }.getOrNull() ?: return bodyB64
            val plain = ByteArray(raw.size)
            for (i in raw.indices) {
                plain[i] = (raw[i].toInt() xor key[i % 8].toInt()).toByte()
            }
            val dec = String(plain, Charsets.UTF_8)
            return if (dec.startsWith("{") || dec.startsWith("[")) dec else bodyB64
        }
    }

    override val mainPage = mainPageOf(
        "1" to "Popüler Diziler",
        "2" to "Editörün Seçtikleri",
        "3" to "Yeni Çıkanlar"
    )

    private val homeLock = Mutex()
    private var cachedHome: Pair<Long, List<SearchResponse>>? = null

    private suspend fun home(): List<SearchResponse>? = homeLock.withLock {
        cachedHome?.takeIf { SystemClock.elapsedRealtime() - it.first < 120_000L }
            ?.let { return@withLock it.second }
        val url = "$API_HOST/api/sbrow/pjoi?lcon=en&preso=1&pcra=50&gsal=true"
        val resp = app.get(url, headers = getHeaders(), timeout = 15L)
        val hSafe = resp.headers["X-Eanyth-Ksafe"] ?: resp.headers["x-eanyth-ksafe"]
        val dec = decryptBody(hSafe, resp.text)

        val root = runCatching { JSONObject(dec) }.getOrNull() ?: return@withLock null
        val dassi = root.optJSONObject("dassi") ?: return@withLock null
        val lspee = dassi.optJSONArray("lspee") ?: return@withLock null

        val allList = mutableListOf<SearchResponse>()
        for (i in 0 until lspee.length()) {
            val item = lspee.optJSONObject(i) ?: continue
            val dope = item.optString("dope")
            if (dope.isNullOrEmpty()) continue
            val title = item.optString("ngrand", "Micro Drama")
            val poster = item.optString("pcoa").takeIf { it.isNotEmpty() }
            allList.add(
                newTvSeriesSearchResponse(title, "microdrama://$dope", TvType.AsianDrama) {
                    this.posterUrl = poster
                }
            )
        }

        if (allList.isEmpty()) return@withLock null

        cachedHome = SystemClock.elapsedRealtime() to allList
        allList
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
        val allList = home() ?: return null
        val list = when (request.data) {
            "1" -> allList.take(20)
            "2" -> allList.drop(20).take(20)
            else -> allList.drop(40)
        }

        return newHomePageResponse(request.name, list, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val url = "$API_HOST/api/sbrow/pjoi?lcon=en&preso=1&pcra=100&gsal=true"
        val resp = app.get(url, headers = getHeaders())
        val hSafe = resp.headers["X-Eanyth-Ksafe"] ?: resp.headers["x-eanyth-ksafe"]
        val dec = decryptBody(hSafe, resp.text)

        val root = runCatching { JSONObject(dec) }.getOrNull() ?: return emptyList()
        val dassi = root.optJSONObject("dassi") ?: return emptyList()
        val lspee = dassi.optJSONArray("lspee") ?: return emptyList()

        val results = mutableListOf<SearchResponse>()
        val qLower = query.lowercase().trim()

        for (i in 0 until lspee.length()) {
            val item = lspee.optJSONObject(i) ?: continue
            val dope = item.optString("dope")
            if (dope.isNullOrEmpty()) continue
            val title = item.optString("ngrand", "Micro Drama")
            val desc = item.optString("dfill", "")
            if (qLower.isNotEmpty() && !title.lowercase().contains(qLower) && !desc.lowercase().contains(qLower)) {
                continue
            }
            val poster = item.optString("pcoa").takeIf { it.isNotEmpty() }
            results.add(
                newTvSeriesSearchResponse(title, "microdrama://$dope", TvType.AsianDrama) {
                    this.posterUrl = poster
                }
            )
        }

        return results
    }

    override suspend fun load(url: String): LoadResponse? {
        val dope = when {
            url.contains("microdrama://") -> url.substringAfter("microdrama://")
            url.contains("mcdrama://") -> url.substringAfter("mcdrama://")
            else -> url.substringAfterLast("/")
        }.substringBefore("/").substringBefore("?").trim('/')
        if (dope.isEmpty()) return null

        val detailUrl = "$API_HOST/api/sbrow/gcode?dope=$dope&gbro=true"
        val resp = app.get(detailUrl, headers = getHeaders())
        val hSafe = resp.headers["X-Eanyth-Ksafe"] ?: resp.headers["x-eanyth-ksafe"]
        val dec = decryptBody(hSafe, resp.text)

        val root = runCatching { JSONObject(dec) }.getOrNull() ?: return null
        val dassi = root.optJSONObject("dassi") ?: return null
        val erev = dassi.optJSONArray("erev") ?: return null

        val bsex = dassi.optJSONObject("bsex")
        val dramaTitle = bsex?.optString("ngrand")?.takeIf { it.isNotEmpty() } ?: "Micro Drama $dope"
        val dramaPoster = bsex?.optString("pcoa")?.takeIf { it.isNotEmpty() }
        val dramaPlot = bsex?.optString("dfill")?.takeIf { it.isNotEmpty() }

        val episodes = mutableListOf<Episode>()
        for (i in 0 until erev.length()) {
            val epObj = erev.optJSONObject(i) ?: continue
            val epNum = epObj.optInt("echa", i + 1)
            val pjoint = epObj.optJSONArray("pjoint") ?: continue
            if (pjoint.length() == 0) continue

            // Pick highest quality stream link
            var chosenUrl = ""
            for (p in 0 until pjoint.length()) {
                val sObj = pjoint.optJSONObject(p) ?: continue
                val mUrl = sObj.optString("Mknee").takeIf { it.isNotEmpty() }
                    ?: sObj.optString("Bpromp").takeIf { it.isNotEmpty() }
                    ?: sObj.optString("mknee")
                if (!mUrl.isNullOrEmpty()) {
                    chosenUrl = mUrl
                    if (sObj.optString("Dpri").contains("720") || sObj.optString("Dpri").contains("1080")) {
                        break
                    }
                }
            }

            if (chosenUrl.isEmpty()) continue
            episodes.add(
                newEpisode(chosenUrl) {
                    this.name = "$epNum. Bölüm"
                    this.episode = epNum
                    this.posterUrl = dramaPoster
                }
            )
        }

        if (episodes.isEmpty()) return null

        return newTvSeriesLoadResponse(dramaTitle, url, TvType.AsianDrama, episodes) {
            this.posterUrl = dramaPoster
            this.plot = dramaPlot
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val streamUrl = if (data.startsWith("http")) {
            data
        } else if (data.contains("://play/")) {
            val raw = data.substringAfter("://play/")
            val lastPart = raw.substringAfterLast("/")
            runCatching { String(Base64.decode(lastPart, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull() ?: ""
        } else ""

        if (streamUrl.startsWith("http")) {
            val headers = mapOf("User-Agent" to "okhttp/4.12.0")
            callback.invoke(
                ExtractorLink(
                    source = name,
                    name = "$name Direct HD",
                    url = streamUrl,
                    referer = "",
                    quality = Qualities.P720.value,
                    type = ExtractorLinkType.VIDEO,
                    headers = headers
                )
            )
            return true
        }
        return false
    }
}
