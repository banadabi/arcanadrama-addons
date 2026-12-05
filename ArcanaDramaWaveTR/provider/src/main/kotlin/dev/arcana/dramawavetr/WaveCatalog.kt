package dev.arcana.dramawavetr

import java.net.URI
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.nodes.Document

internal const val WAVE_ORIGIN = "https://dramawavetr.com"
internal val SERIES_SLUG = Regex("[a-z0-9][a-z0-9-]{0,180}")
internal val SERIES_PATH = Regex("/dizi/([a-z0-9][a-z0-9-]{0,180})")
internal val WATCH_PATH = Regex("/izle/([a-z0-9][a-z0-9-]{0,180})/([1-9][0-9]{0,4})")
internal val TURKISH = Locale.forLanguageTag("tr")

internal data class WaveTitle(
    val slug: String,
    val title: String,
    val image: String?,
    val dubbed: Boolean?,
    val tags: List<String>,
)

internal data class WaveCatalog(val titles: List<WaveTitle>, val categories: List<String>) {
    private val bySlug = titles.associateBy(WaveTitle::slug)

    fun title(slug: String) = bySlug[slug]

    fun inCategory(category: String) = titles.filter { title ->
        title.tags.any { it.lowercase(TURKISH) == category.lowercase(TURKISH) }
    }

    fun find(query: String): List<WaveTitle> {
        val needle = query.trim().lowercase(TURKISH)
        if (needle.isBlank()) return emptyList()
        val category = categories.firstOrNull { it.lowercase(TURKISH) == needle }
        if (category != null) return inCategory(category)
        return titles.filter { it.title.lowercase(TURKISH).contains(needle) }
    }
}

internal fun readCatalog(page: Document): WaveCatalog? {
    val catalog = page.getElementById("dw-initial-catalog")?.data()
        ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
    val titles = catalog.optJSONArray("series") ?: return null
    val records = (0 until titles.length()).mapNotNull { index ->
        val item = titles.optJSONObject(index) ?: return@mapNotNull null
        val slug = item.optString("code").takeIf(SERIES_SLUG::matches) ?: return@mapNotNull null
        val title = item.optString("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
        WaveTitle(
            slug = slug,
            title = title,
            image = publicHttps(item.optString("cover"), WAVE_ORIGIN)?.toString(),
            dubbed = item.opt("dubbed") as? Boolean,
            tags = item.optJSONArray("tags").textItems()
        )
    }.distinctBy(WaveTitle::slug)
    if (records.isEmpty()) return null

    val categoryMap = page.getElementById("dw-category-map")?.data()
        ?.let { runCatching { JSONObject(it) }.getOrNull() }
    val categories = categoryMap?.keys()?.asSequence()
        ?.mapNotNull { key -> categoryMap.optJSONObject(key)?.optString("name")?.takeIf(String::isNotBlank) }
        ?.distinct()?.toList().orEmpty()
    return WaveCatalog(records, categories)
}

internal fun readShelf(page: Document, catalog: WaveCatalog?): List<WaveTitle> =
    page.select(".series-card").mapNotNull { card ->
        val anchor = card.selectFirst(".card-title a[href]") ?: return@mapNotNull null
        val slug = wavePath(anchor.attr("href"), SERIES_PATH)?.groupValues?.get(1) ?: return@mapNotNull null
        catalog?.title(slug) ?: WaveTitle(
            slug, anchor.text().takeIf(String::isNotBlank) ?: return@mapNotNull null,
            card.selectFirst("a.poster img[src]")?.attr("src")?.let { publicHttps(it, WAVE_ORIGIN)?.toString() },
            null, emptyList()
        )
    }.distinctBy(WaveTitle::slug)

internal fun wavePath(value: String, pattern: Regex): MatchResult? {
    val uri = publicHttps(value, WAVE_ORIGIN) ?: return null
    if (uri.host != "dramawavetr.com" || uri.rawQuery != null || uri.rawFragment != null) return null
    return pattern.matchEntire(uri.path)
}

internal fun publicHttps(value: String, base: String): URI? {
    if (value.isBlank() || value.length > 8192 || value.any { it.isWhitespace() || it == '\\' }) return null
    val uri = runCatching { URI.create(base).resolve(value) }.getOrNull() ?: return null
    return uri.takeIf { it.scheme == "https" && it.host != null && it.port == -1 && it.rawUserInfo == null }
}

internal fun JSONArray?.textItems(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).mapNotNull { index -> (opt(index) as? String)?.takeIf(String::isNotBlank) }
}
