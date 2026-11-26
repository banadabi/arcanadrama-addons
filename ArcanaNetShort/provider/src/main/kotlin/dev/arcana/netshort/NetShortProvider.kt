package dev.arcana.netshort



import android.util.Base64

import com.fasterxml.jackson.annotation.JsonProperty

import com.lagradost.cloudstream3.*

import com.lagradost.cloudstream3.utils.AppUtils

import com.lagradost.cloudstream3.utils.AppUtils.toJson

import com.lagradost.cloudstream3.utils.ExtractorLink

import com.lagradost.cloudstream3.utils.ExtractorLinkType

import com.lagradost.cloudstream3.utils.Qualities

import com.lagradost.cloudstream3.utils.newExtractorLink

import okhttp3.MediaType.Companion.toMediaType

import okhttp3.RequestBody.Companion.toRequestBody

import java.net.URLEncoder

import java.security.KeyFactory

import java.security.spec.PKCS8EncodedKeySpec

import java.security.spec.X509EncodedKeySpec

import javax.crypto.Cipher

import javax.crypto.spec.SecretKeySpec



class NetShortProvider : MainAPI() {

    override var mainUrl = "https://netshort.com"

    override var name = "(Arcana Drama) NetShort"

    override val supportedTypes = setOf(TvType.TvSeries, TvType.AsianDrama)

    override var lang = "tr"

    override val hasMainPage = true

    override val mainPage = mainPageOf(
        "all-plots" to "Tüm NetShort Dizileri",
        "Antik-1983832090802905099" to "Antik & Tarihi",
        "Kurtadam-1983832092153470991" to "Kurt Adam & Doğaüstü",
        "Fantastik-1983832175478128643" to "Fantastik & Büyülü",
        "Gerilim-1983832092497403918" to "Gerilim & Gizem",
        "Gizli Kimlik-1983832092082167822" to "Gizli Kimlik & Varis",
        "Gizli Kimlik-1999056777400172553" to "Milyarder & Gizli Kimlik",
        "Hesap Sorma-1983832036294344717" to "Hesap Sorma & İntikam",
        "Korku-1983832036986404879" to "Korku & Paranormal",
        "Sahte Gelin-1983832092044419086" to "Sahte Gelin & Evlilik",
        "Sistem-1983832036319510543" to "Sistem & Seviye Atlama",
        "Zorunlu Evlilik-1983832091767595022" to "Zorunlu Evlilik"
    )



    companion object {

        private const val API_BASE = "https://netshort.com/prod-web-api"

        private const val APP_API_BASE = "https://api.netshort.com/prod-app-api"

        private const val STATIC_AES_KEY = "5k3KYTOO9jnO0CeyGhdHc3pIjGnVgrMN"



        private const val RSA_PUBLIC_KEY_PEM =

            "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA2poXMstZ8NCWE7915MXz" +

            "DWC5/t+oB2waGfskPqSZwLqxd4ZBR0H1cb1tAZRZcV7P+LmOd6SYNxhnELaWuKTD" +

            "+D3xkz8Tt1L5j/ynGqVt1MDbiQIEzXQKUkNDSH6T0A+Xzo/67/8QOQXlVJfW06res" +

            "baeNvibfx6Qc78j96bCIPlxPrtieilVTBHUFOXjirxK/ki/mO8P2smRbpt73fsQW" +

            "dGmTGMfYGvfPApGyxbxLkL/qrBjU25XpM8a0MBqzFWUAchHmqSBJ6Mbfam1SSgf3" +

            "b2U28s67nOW+JiOrhd6iVLcsLFxXA54HX+Zbej3AbOB6jKaEmp/bz1amneE1NYXw" +

            "wIDAQAB"



        private const val RSA_PRIVATE_KEY_PEM =

            "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQCK0Tl1pd7bjTRU" +

            "93bWoHW1hLCDj2+9bg1MgY8j5C7xXaw6bJfToXhWbH1fXNbnFFVqxyYNErcuOUwJ" +

            "ZxyDgcxUXM4yWnRseb2GF97GOicAQ2keDzVYmwky4lrSRwvcXutJRLPUCRQNfc6u" +

            "pfk2G5TKh6/CcP4TV1eXTF7+vdEw2SHxAOITKbSfcaZXr/hVs6a1aRHsBF+7RG99" +

            "ebwZIP6/AgIyqX9RbDVN6ixi1v2G3/bwAULHLSqGdSaqij/ca17fbFGITaeCeEaZ" +

            "6d/P4ZuOK+PEPdbPQt6SbY4lZaYwRvdrpH73kigPITgDzIDONFybJ1m7wRKlq1wx" +

            "WHwbimptAgMBAAECggEAPz3cYJXFtt5YphDrahJGLgEabYVOUc2ub1li/eX54Opd" +

            "CWzpqneYnD7myyg/m5zu4SuDUVdibsOZuXrpSZw7m3+ATP5apgS8bDe5vTNHC16q" +

            "qBAjrI9NHIp09/F4HNh9dq6/Am10XkUfgP+KTrU4DyDL2NijV+pltD8N1B5kDE1i" +

            "gokVcsavhnu2INoMRXYE78Wq6urNECuFWw9hldv81M9m2w56t1CQOUukpo4mfmLj" +

            "ZRe2s+kwtcBVefGHP8Cj0OeH2dGltjl2YSQMRBFUCVoixYpOrcjIHoqzWri8IfUZ" +

            "2tW+nUvHl5IZ9RVxefnFaLGnxiXd2sk6Sn4aD/l9YQKBgQDVv3HaOZxHRqlNSPrN" +

            "GqplGhE066HnDsq6MlPukiovxE43CRBmpTnk9zDCqrDh9t2HbJuao7nSq5WlBERW" +

            "gwqXU/qDpH43W7Y/lJfHkDv6A2m0viJa0a9x8+CJpNnCDu1ATo4/IQKwoXYice6J" +

            "KnUyXgkGKn+HipiN6tO0EtWHlQKBgQCmQfklKFtXtm/FZ6NIMs+d+EyvaE5xNLKG" +

            "YQxmiCR10WGYd8ZV+K0Q6qXHS+a32TirWB9F3TqPOklTytMrfPZB3BCXj4weEldb" +

            "8W716G8FYf7LLhaT+MdpF7KDcruObwoQAvKV3N4eX6tUEMmdrx9hpCmmIU5EeXUk" +

            "hGdmwk7BeQKBgAIXMkThJV8pGMTRvuo8pYgBnkN3PoklAuSZU2rU8Sawc9dj9k4a" +

            "tZtAs7BjvQEoyffmHwt/KHUgCoGnrgdulq7uOlgJRtbBxeGPUYC5L2z9lY4YAfwD" +

            "awThTsPp4dtdDAMCAbAqYX1axu4FUUD0MltAwjPWPJMVzvIsZs+vE3mVAoGAJPja" +

            "3OaCmZjadj2709xoyypic0dw2j/ry3JdfZec9A5h87P/CTNJ2U81GoLIhe3qakAo" +

            "hDLUSPGfSOD74NnjMXYswmeLs0xE3Q9tq4XK2pmWPby8DJ/wSHCapByplN0gkbr2" +

            "E1mQk5SW1xT8oPJGukH1eRpC+3s/D6XaEMH5HZECgYEAigoX5l39LDsCgeaUcI4S" +

            "9grkaas/WsKv37eqo3oD9Qk6VFiMM5L5Zig6aXJxuAPLVjb38caJRPmPmOXLT2kE" +

            "P1E1h6OJOhEhETwVIUtcBzsK25ju9LqL89bC+W0uS7BPvk6Tcws/tXHCkQCTgb9j" +

            "VXceZ2ox+6axvlW/5WgHt5Q="



        @Volatile

        private var cachedToken: String? = null



        private fun rsaEncrypt(data: ByteArray): String {

            val keyBytes = Base64.decode(RSA_PUBLIC_KEY_PEM, Base64.DEFAULT)

            val spec = X509EncodedKeySpec(keyBytes)

            val kf = KeyFactory.getInstance("RSA")

            val pubKey = kf.generatePublic(spec)

            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")

            cipher.init(Cipher.ENCRYPT_MODE, pubKey)

            return Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP)

        }



        private fun rsaDecrypt(b64Str: String): ByteArray {

            val keyBytes = Base64.decode(RSA_PRIVATE_KEY_PEM, Base64.DEFAULT)

            val spec = PKCS8EncodedKeySpec(keyBytes)

            val kf = KeyFactory.getInstance("RSA")

            val privKey = kf.generatePrivate(spec)

            val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")

            cipher.init(Cipher.DECRYPT_MODE, privKey)

            return cipher.doFinal(Base64.decode(b64Str, Base64.DEFAULT))

        }



        private fun aesEncrypt(plaintext: String, key: ByteArray): String {

            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")

            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))

            return Base64.encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)

        }



        private fun aesDecrypt(ciphertextB64: String, key: ByteArray): String {

            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")

            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))

            val decryptedBytes = cipher.doFinal(Base64.decode(ciphertextB64, Base64.DEFAULT))

            return String(decryptedBytes, Charsets.UTF_8)

        }

    }



    private suspend fun getAuthToken(): String {

        cachedToken?.let { return it }

        try {

            val res = callEncryptedApi("/web/auth/visitor_login", "{\"deviceCode\":\"a969af4fbba04e43\",\"os\":4}", token = null)

            val token = AppUtils.parseJson<ApiResponse<VisitorData>>(res).data?.token

            if (!token.isNullOrBlank()) {

                cachedToken = token

                return token

            }

        } catch (e: Exception) {

            e.printStackTrace()

        }

        return ""

    }



    private suspend fun callEncryptedApi(

        path: String,

        jsonBody: String,

        token: String? = null,

        baseUrl: String = API_BASE,

        os: String = "4"

    ): String {

        val aesKeyBytes = STATIC_AES_KEY.toByteArray(Charsets.UTF_8)

        val aesKeyB64 = Base64.encodeToString(aesKeyBytes, Base64.NO_WRAP).toByteArray(Charsets.UTF_8)

        val encryptedKey = rsaEncrypt(aesKeyB64)

        val encryptedBody = aesEncrypt(jsonBody, aesKeyBytes)



        val headers = mutableMapOf(

            "Content-Type" to "application/json;charset=utf-8",

            "Content-Language" to "tr",

            "encrypt-key" to encryptedKey,

            "OS" to os,

            "canary" to "v1",

            "version" to "1.2.0",

            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        )

        if (!token.isNullOrBlank()) {

            headers["Authorization"] = "Bearer $token"

        }



        val requestBody = encryptedBody.toRequestBody("application/json;charset=utf-8".toMediaType())

        val response = app.post(

            "$baseUrl$path",

            headers = headers,

            requestBody = requestBody

        )



        val respText = response.text

        val respKey = response.headers["encrypt-key"] ?: response.headers["Encrypt-Key"]

        return if (!respKey.isNullOrBlank()) {

            val decryptedAesKey = rsaDecrypt(respKey)

            val actualKey = Base64.decode(decryptedAesKey, Base64.DEFAULT)

            aesDecrypt(respText, actualKey)

        } else {

            respText

        }

    }



    private fun extractPayload(html: String): String {

        val matches = Regex("self\\.__next_f\\.push\\(\\[1,\"(.*?)\"]\\)", RegexOption.DOT_MATCHES_ALL).findAll(html)

        val sb = StringBuilder()

        for (m in matches) {

            val raw = m.groupValues[1]

            try {

                val unescaped = raw.replace("\\\"", "\"").replace("\\\\", "\\").replace("\\n", "\n")

                sb.append(unescaped)

            } catch (_: Exception) {

                sb.append(raw)

            }

        }

        return sb.toString()

    }



    private fun slugify(title: String): String {

        val lower = title.lowercase()

            .replace('ı', 'i').replace('ğ', 'g').replace('ü', 'u')

            .replace('ş', 's').replace('ö', 'o').replace('ç', 'c')

        val clean = Regex("[^a-z0-9]+").replace(lower, "-").trim('-')

        return if (clean.isBlank()) "drama" else clean

    }



    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val target = request.data
        val encodedSlug = URLEncoder.encode(target, "UTF-8").replace("+", "%20")
        val targetUrl = if (page <= 1) {
            "$mainUrl/tr/drama/$encodedSlug"
        } else {
            "$mainUrl/tr/drama/$encodedSlug/page/$page"
        }
        val html = runCatching { app.get(targetUrl).text }.getOrNull() ?: ""

        val htmlPattern = Regex(
            """<a\s+href="(/tr/episode/[^"]+)"[^>]*>\s*<img\s+alt="([^"]*)"[^>]+?src="([^"]+)""""
        )
        val htmlMatches = htmlPattern.findAll(html).toList()

        val results = if (htmlMatches.isNotEmpty()) {
            val seen = mutableSetOf<String>()
            val list = mutableListOf<SearchResponse>()
            for (m in htmlMatches) {
                val href = m.groupValues[1]
                if (!seen.add(href)) continue
                val rawTitle = m.groupValues[2]
                val title = if (rawTitle.isNotBlank()) {
                    rawTitle.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
                } else {
                    href.substringAfter("/tr/episode/").substringBeforeLast("-").replace("-", " ")
                }
                val poster = m.groupValues[3]
                val itemUrl = if (href.startsWith("http")) href else "$mainUrl$href"
                list.add(
                    newTvSeriesSearchResponse(title, itemUrl, TvType.AsianDrama) {
                        this.posterUrl = poster
                    }
                )
            }
            list
        } else {
            val fullText = extractPayload(html)
            val dramaRegex = Regex(
                "\"shortPlayId\"\\s*:\\s*\"(\\d+)\"[^}]+?\"shortPlayName\"\\s*:\\s*\"([^\"]+)\"[^}]+?\"shortPlayCover\"\\s*:\\s*\"([^\"]+)\""
            )
            dramaRegex.findAll(fullText).mapNotNull { m ->
                val id = m.groupValues[1]
                val title = m.groupValues[2].replace("\\u0026", "&")
                val poster = m.groupValues[3]
                val slug = slugify(title)
                val url = "$mainUrl/tr/episode/$slug-$id"
                newTvSeriesSearchResponse(title, url, TvType.AsianDrama) {
                    this.posterUrl = poster
                }
            }.distinctBy { it.url }.toList()
        }

        return newHomePageResponse(
            name = request.name,
            list = results,
            hasNext = results.size >= 24
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {

        val encoded = URLEncoder.encode(query, "UTF-8")

        val html = app.get("$mainUrl/tr/search?keyword=$encoded").text

        val fullText = extractPayload(html)



        val dramaRegex = Regex(

            "\"shortPlayId\"\\s*:\\s*\"(\\d+)\"[^}]+?\"shortPlayName\"\\s*:\\s*\"([^\"]+)\"[^}]+?\"shortPlayCover\"\\s*:\\s*\"([^\"]+)\""

        )

        return dramaRegex.findAll(fullText).mapNotNull { m ->

            val id = m.groupValues[1]

            val title = m.groupValues[2].replace("\\u0026", "&")

            val poster = m.groupValues[3]

            val slug = slugify(title)

            val url = "$mainUrl/tr/episode/$slug-$id"

            newTvSeriesSearchResponse(title, url, TvType.AsianDrama) {

                this.posterUrl = poster

            }

        }.distinctBy { it.url }.toList()

    }



    override suspend fun load(url: String): LoadResponse {

        val html = app.get(url).text

        val fullText = extractPayload(html)



        val targetId = url.substringAfterLast("-", "").substringBefore("?").ifBlank {

            url.substringAfterLast("/").substringBefore("?")

        }

        val shortPlayId = targetId



        var title = "NetShort Dizi"

        var poster: String? = null

        var plot: String? = null



        val pos = fullText.indexOf("videoEpisodeInfos")

        if (pos != -1) {

            val sub = fullText.substring(maxOf(0, pos - 3000), pos)

            title = Regex(""""shortPlayName"\s*:\s*"([^"]+)"""").findAll(sub).lastOrNull()?.groupValues?.get(1)?.replace("\\u0026", "&")

                ?: Regex(""""shortPlayName"\s*:\s*"([^"]+)"""").find(fullText)?.groupValues?.get(1)?.replace("\\u0026", "&") ?: "NetShort Dizi"

            poster = Regex(""""shortPlayCover"\s*:\s*"([^"]+)"""").findAll(sub).lastOrNull()?.groupValues?.get(1)

                ?: Regex(""""shortPlayCover"\s*:\s*"([^"]+)"""").find(fullText)?.groupValues?.get(1)

            plot = Regex(""""shortPlayIntroduce"\s*:\s*"([^"]+)"""").findAll(sub).lastOrNull()?.groupValues?.get(1)

                ?: Regex(""""shortPlayIntroduce"\s*:\s*"([^"]+)"""").find(fullText)?.groupValues?.get(1)

        }



        val episodes = mutableListOf<Episode>()

        if (pos != -1) {

            val arrStart = fullText.indexOf('[', pos)

            if (arrStart != -1) {

                var depth = 0

                var arrEnd = -1

                for (i in arrStart until fullText.length) {

                    if (fullText[i] == '[') depth++

                    else if (fullText[i] == ']') {

                        depth--

                        if (depth == 0) {

                            arrEnd = i + 1

                            break

                        }

                    }

                }

                if (arrEnd != -1) {

                    val arrStr = fullText.substring(arrStart, arrEnd)

                    val rawEpisodes = AppUtils.parseJson<List<NetShortRawEpisode>>(arrStr)

                    rawEpisodes.forEach { ep ->

                        val epPayload = EpisodePayload(

                            shortPlayId = shortPlayId,

                            episodeId = ep.episodeId ?: "",

                            episodeNo = ep.episodeNo ?: 1,

                            isLock = ep.isLock ?: false

                        ).toJson()

                        episodes.add(

                            newEpisode(epPayload) {

                                this.name = "Bölüm ${ep.episodeNo}"

                                this.episode = ep.episodeNo

                                this.posterUrl = ep.episodeCover

                            }

                        )

                    }

                }

            }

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

        val payload = AppUtils.parseJson<EpisodePayload>(data)

        val token = getAuthToken()



        var playVoucher: String? = null

        var subtitles: List<NetShortSubtitle>? = null



        try {

            val epInfoJson = callEncryptedApi(

                "/web/v4/short_play/episode_info",

                "{\"shortPlayId\":\"${payload.shortPlayId}\",\"episodeNo\":${payload.episodeNo}}",

                token = token

            )

            val resp = AppUtils.parseJson<ApiResponse<NetShortEpisodeDetail>>(epInfoJson)

            playVoucher = resp.data?.playVoucher

            subtitles = resp.data?.subtitleList

        } catch (e: Exception) {

            e.printStackTrace()

        }



        if (playVoucher.isNullOrBlank()) {

            try {

                callEncryptedApi(

                    "/user/shortPlay/userBase/unlock_free_ad_episode",

                    "{\"shortPlayId\":\"${payload.shortPlayId}\",\"shortPlayEpisodeId\":\"${payload.episodeId}\",\"shortPlayEpisodeNo\":${payload.episodeNo}}",

                    token = token

                )

            } catch (e: Exception) {

                e.printStackTrace()

            }



            try {

                val appDetailJson = callEncryptedApi(

                    "/video/shortPlay/base/episode/detail_info",

                    "{\"shortPlayId\":\"${payload.shortPlayId}\",\"episodeId\":\"${payload.episodeId}\",\"episodeNo\":${payload.episodeNo},\"episodeType\":1}",

                    token = token,

                    baseUrl = APP_API_BASE,

                    os = "1"

                )

                val appResp = AppUtils.parseJson<ApiResponse<AppEpisodeDetailData>>(appDetailJson)

                val matchingEp = appResp.data?.episodeList?.find { it.episodeNo == payload.episodeNo }

                    ?: appResp.data?.episodeList?.firstOrNull()

                playVoucher = matchingEp?.playVoucher

                if (subtitles.isNullOrEmpty()) {

                    subtitles = matchingEp?.subtitleList

                }

            } catch (e: Exception) {

                e.printStackTrace()

            }

        }



        if (!playVoucher.isNullOrBlank()) {

            callback.invoke(

                newExtractorLink(

                    source = name,

                    name = "NetShort CDN",

                    url = playVoucher,

                    type = ExtractorLinkType.VIDEO

                ) {

                    this.referer = "$mainUrl/"

                    this.quality = Qualities.P720.value

                }

            )



            subtitles?.forEach { sub ->

                if (!sub.url.isNullOrBlank()) {

                    subtitleCallback.invoke(

                        SubtitleFile(

                            lang = sub.subtitleLanguage ?: "tr",

                            url = sub.url

                        )

                    )

                }

            }

            return true

        }



        return false

    }



    data class EpisodePayload(

        val shortPlayId: String,

        val episodeId: String,

        val episodeNo: Int,

        val isLock: Boolean

    )



    data class NetShortRawEpisode(

        @JsonProperty("episodeId") val episodeId: String? = null,

        @JsonProperty("episodeNo") val episodeNo: Int? = null,

        @JsonProperty("episodeCover") val episodeCover: String? = null,

        @JsonProperty("isLock") val isLock: Boolean? = null

    )



    data class NetShortEpisodeDetail(

        @JsonProperty("episodeId") val episodeId: String? = null,

        @JsonProperty("episodeNo") val episodeNo: Int? = null,

        @JsonProperty("playVoucher") val playVoucher: String? = null,

        @JsonProperty("isLock") val isLock: Boolean? = null,

        @JsonProperty("subtitleList") val subtitleList: List<NetShortSubtitle>? = null

    )



    data class NetShortSubtitle(

        @JsonProperty("format") val format: String? = null,

        @JsonProperty("subtitleLanguage") val subtitleLanguage: String? = null,

        @JsonProperty("url") val url: String? = null

    )



    data class ApiResponse<T>(

        @JsonProperty("code") val code: Int? = null,

        @JsonProperty("msg") val msg: String? = null,

        @JsonProperty("data") val data: T? = null

    )



    data class VisitorData(

        @JsonProperty("token") val token: String? = null

    )



    data class AppEpisodeDetailData(

        @JsonProperty("episodeList") val episodeList: List<AppEpisodeItem>? = null

    )



    data class AppEpisodeItem(

        @JsonProperty("episodeId") val episodeId: String? = null,

        @JsonProperty("episodeNo") val episodeNo: Int? = null,

        @JsonProperty("playVoucher") val playVoucher: String? = null,

        @JsonProperty("subtitleList") val subtitleList: List<NetShortSubtitle>? = null

    )

}

