package com.otto.launcher

import android.content.Context
import android.util.Log
import android.util.Xml
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

/**
 * P134 (Otto Feed): the feed's own store and fetcher. Otto's feed
 * replaces the Google Discover page entirely — headlines from RSS
 * sources the user picks, nothing pre-selected, no account, no
 * tracking, no background refresh. The store follows the house
 * pattern (HiddenAppsStore): SharedPreferences holding JSON strings,
 * read fail-closed. The fetcher is platform-only: HttpURLConnection
 * (the OttoUpdater pattern) and XmlPullParser for RSS 2.0 and RDF.
 */

data class OttoFeedSource(val id: String, val name: String, val url: String)

data class OttoFeedItem(
    val title: String,
    val link: String,
    val source: String,
    val timeMs: Long,
    val imageUrl: String?,
)

data class OttoFavouriteTeam(
    val league: String,
    val leagueLabel: String,
    val teamId: String,
    val teamName: String,
)

/** The built-in sources — verified public RSS, NONE pre-selected. */
val OTTO_FEED_SOURCES: List<OttoFeedSource> = listOf(
    OttoFeedSource("bbc-news", "BBC News", "https://feeds.bbci.co.uk/news/rss.xml"),
    OttoFeedSource("bbc-sport", "BBC Sport", "https://feeds.bbci.co.uk/sport/rss.xml"),
    OttoFeedSource("pbs-newshour", "PBS NewsHour", "https://www.pbs.org/newshour/feeds/rss/headlines"),
    OttoFeedSource("cs-monitor", "Christian Science Monitor", "https://rss.csmonitor.com/feeds/all"),
    OttoFeedSource("deutsche-welle", "Deutsche Welle", "https://rss.dw.com/rdf/rss-en-all"),
    OttoFeedSource("financial-times", "Financial Times", "https://www.ft.com/rss/home"),
    OttoFeedSource("wsj-world", "WSJ World News", "https://feeds.a.dj.com/rss/RSSWorldNews.xml"),
    OttoFeedSource("newsnation", "NewsNation", "https://newsnationnow.com/feed/"),
    OttoFeedSource("espn", "ESPN", "https://www.espn.com/espn/rss/news"),
    OttoFeedSource("espn-nfl", "ESPN NFL", "https://www.espn.com/espn/rss/nfl/news"),
)

class OttoFeedStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_feed", Context.MODE_PRIVATE)

    fun selectedIds(): Set<String> =
        (prefs.getString(KEY_SELECTED, "") ?: "").split(',').filter { it.isNotEmpty() }.toSet()

    fun setSelected(id: String, on: Boolean) {
        val next = if (on) selectedIds() + id else selectedIds() - id
        prefs.edit().putString(KEY_SELECTED, next.joinToString(",")).apply()
    }

    fun customSources(): List<OttoFeedSource> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_CUSTOM, "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            OttoFeedSource(o.getString("id"), o.getString("name"), o.getString("url"))
        }
    }.getOrDefault(emptyList())

    /** Add a user RSS URL. Returns false when the URL is not usable. */
    fun addCustomSource(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        if (parsed.protocol != "https" && parsed.protocol != "http") return false
        if (parsed.host.isNullOrEmpty()) return false
        if (customSources().any { it.url == url }) return false
        val name = parsed.host.removePrefix("www.")
        val next = customSources() + OttoFeedSource("custom:$url", name, url)
        saveCustom(next)
        setSelected("custom:$url", true)
        return true
    }

    fun removeCustomSource(id: String) {
        saveCustom(customSources().filter { it.id != id })
        setSelected(id, false)
    }

    private fun saveCustom(list: List<OttoFeedSource>) {
        val arr = JSONArray()
        for (s in list) {
            arr.put(JSONObject().put("id", s.id).put("name", s.name).put("url", s.url))
        }
        prefs.edit().putString(KEY_CUSTOM, arr.toString()).apply()
    }

    /** Every source the user has switched on, built-in and custom. */
    fun activeSources(): List<OttoFeedSource> {
        val selected = selectedIds()
        return (OTTO_FEED_SOURCES + customSources()).filter { it.id in selected }
    }

    fun favourites(): List<OttoFavouriteTeam> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_FAVOURITES, "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            OttoFavouriteTeam(
                o.getString("league"),
                o.getString("leagueLabel"),
                o.getString("teamId"),
                o.getString("teamName"),
            )
        }
    }.getOrDefault(emptyList())

    /** One favourite per league — picking a new team replaces the old. */
    fun setFavourite(team: OttoFavouriteTeam) {
        saveFavourites(favourites().filter { it.league != team.league } + team)
    }

    fun removeFavourite(league: String) {
        saveFavourites(favourites().filter { it.league != league })
    }

    private fun saveFavourites(list: List<OttoFavouriteTeam>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(
                JSONObject()
                    .put("league", t.league)
                    .put("leagueLabel", t.leagueLabel)
                    .put("teamId", t.teamId)
                    .put("teamName", t.teamName),
            )
        }
        prefs.edit().putString(KEY_FAVOURITES, arr.toString()).apply()
    }

    /**
     * A fingerprint of everything the feed shows. When it changes
     * (a source or team was picked in Settings), the cached cards
     * are stale and the next feed open refreshes at once.
     */
    fun fingerprint(): String =
        (selectedIds().sorted() + favourites().map { it.league + ":" + it.teamId })
            .joinToString("|")

    fun cachedItems(): List<OttoFeedItem> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_CACHE_ITEMS, "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            OttoFeedItem(
                o.getString("title"),
                o.getString("link"),
                o.getString("source"),
                o.optLong("timeMs", 0L),
                o.optString("imageUrl", "").ifEmpty { null },
            )
        }
    }.getOrDefault(emptyList())

    fun cacheFetchedAtMs(): Long = prefs.getLong(KEY_CACHE_AT, 0L)

    fun cacheFingerprint(): String = prefs.getString(KEY_CACHE_FP, "") ?: ""

    fun saveCache(items: List<OttoFeedItem>, scoresJson: String) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject()
                    .put("title", item.title)
                    .put("link", item.link)
                    .put("source", item.source)
                    .put("timeMs", item.timeMs)
                    .put("imageUrl", item.imageUrl ?: ""),
            )
        }
        prefs.edit()
            .putString(KEY_CACHE_ITEMS, arr.toString())
            .putString(KEY_CACHE_SCORES, scoresJson)
            .putLong(KEY_CACHE_AT, System.currentTimeMillis())
            .putString(KEY_CACHE_FP, fingerprint())
            .apply()
    }

    fun cachedScoresJson(): String = prefs.getString(KEY_CACHE_SCORES, "[]") ?: "[]"

    companion object {
        private const val KEY_SELECTED = "selected_v1"
        private const val KEY_CUSTOM = "custom_v1"
        private const val KEY_FAVOURITES = "favourites_v1"
        private const val KEY_CACHE_ITEMS = "cache_items_v1"
        private const val KEY_CACHE_SCORES = "cache_scores_v1"
        private const val KEY_CACHE_AT = "cache_at_v1"
        private const val KEY_CACHE_FP = "cache_fp_v1"
    }
}

/** Platform HTTP GET with manual redirects (http to https included). */
internal fun ottoFeedHttpGet(url: String): String? {
    var current = url
    repeat(4) {
        val conn = URL(current).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("User-Agent", "OttoFeed/1.8 (Android)")
            conn.setRequestProperty("Accept", "application/rss+xml, application/xml, text/xml, application/json, */*")
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location") ?: return null
                current = URL(URL(current), location).toString()
                return@repeat
            }
            if (code != HttpURLConnection.HTTP_OK) return null
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
    return null
}

/** Fetch and merge every active source. A dead source is skipped. */
internal fun ottoFeedFetchItems(sources: List<OttoFeedSource>): List<OttoFeedItem> {
    val merged = mutableListOf<OttoFeedItem>()
    for (source in sources) {
        val xml = runCatching { ottoFeedHttpGet(source.url) }.getOrNull()
        if (xml == null) {
            Log.w("Otto", "Otto Feed: no answer from ${source.name}")
            continue
        }
        val items = runCatching { ottoFeedParseRss(xml, source.name) }
            .onFailure { Log.w("Otto", "Otto Feed: parse failed for ${source.name}: $it") }
            .getOrDefault(emptyList())
        merged += items.take(20)
    }
    return merged
        .distinctBy { it.link }
        .sortedWith(compareByDescending<OttoFeedItem> { it.timeMs })
        .take(80)
}

/**
 * RSS 2.0 and RDF (Deutsche Welle) in one pass. Namespace handling
 * stays off, so tag names arrive verbatim (media:thumbnail and
 * friends keep their prefix) — the shape every verified feed uses.
 */
internal fun ottoFeedParseRss(xml: String, sourceName: String): List<OttoFeedItem> {
    val parser = Xml.newPullParser()
    parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
    parser.setInput(StringReader(xml))
    val items = mutableListOf<OttoFeedItem>()
    var inItem = false
    var title = ""
    var link = ""
    var dateText = ""
    var imageUrl: String? = null
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        val tag = parser.name ?: ""
        when (event) {
            XmlPullParser.START_TAG -> when (tag) {
                "item", "entry" -> {
                    inItem = true
                    title = ""
                    link = ""
                    dateText = ""
                    imageUrl = null
                }
                "title" -> if (inItem && title.isEmpty()) title = parser.nextText().trim()
                "link" -> if (inItem) {
                    val href = parser.getAttributeValue(null, "href")
                    if (!href.isNullOrEmpty()) {
                        if (link.isEmpty()) link = href.trim()
                    } else {
                        val text = parser.nextText().trim()
                        if (text.isNotEmpty()) link = text
                    }
                }
                "pubDate", "published", "updated", "dc:date", "date" ->
                    if (inItem && dateText.isEmpty()) dateText = parser.nextText().trim()
                "media:thumbnail", "media:content" -> if (inItem && imageUrl == null) {
                    val url = parser.getAttributeValue(null, "url")
                    if (!url.isNullOrEmpty()) imageUrl = url
                }
                "enclosure" -> if (inItem && imageUrl == null) {
                    val type = parser.getAttributeValue(null, "type") ?: ""
                    val url = parser.getAttributeValue(null, "url")
                    if (type.startsWith("image") && !url.isNullOrEmpty()) imageUrl = url
                }
                "image" -> if (inItem && imageUrl == null) {
                    val href = parser.getAttributeValue(null, "href")
                    if (!href.isNullOrEmpty()) imageUrl = href
                }
            }
            XmlPullParser.END_TAG -> {
                if ((tag == "item" || tag == "entry") && inItem) {
                    if (title.isNotEmpty() && link.isNotEmpty()) {
                        items += OttoFeedItem(
                            title = title,
                            link = link,
                            source = sourceName,
                            timeMs = ottoFeedParseDate(dateText),
                            imageUrl = imageUrl,
                        )
                    }
                    inItem = false
                }
            }
        }
        event = parser.next()
    }
    return items
}

/** RFC 822 (RSS) and ISO 8601 (RDF/Atom) dates; 0 when unreadable. */
internal fun ottoFeedParseDate(text: String): Long {
    if (text.isEmpty()) return 0L
    val patterns = listOf(
        "EEE, dd MMM yyyy HH:mm:ss Z",
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "yyyy-MM-dd'T'HH:mm:ssZ",
        "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd HH:mm:ss",
    )
    val cleaned = text.replace(Regex("([+-]\\d{2}):(\\d{2})$"), "$1$2")
    for (pattern in patterns) {
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.US).parse(cleaned)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return 0L
}
