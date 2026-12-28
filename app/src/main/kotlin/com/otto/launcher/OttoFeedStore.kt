package com.otto.launcher

import android.content.Context
import android.util.Log
import android.util.Xml
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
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
    // P136: the feed this card came from (a source name, or a
    // Google News topic label) — what Mute acts on. The display
    // source stays the publisher.
    val origin: String = "",
)

/** P136: a followed topic, or the user's local town. */
data class OttoFeedTopic(val query: String, val label: String, val local: Boolean)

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

    /** P137: any number of favourite teams per league. */
    fun toggleFavourite(team: OttoFavouriteTeam) {
        val cur = favourites()
        saveFavourites(
            if (cur.any { it.league == team.league && it.teamId == team.teamId }) {
                cur.filter { !(it.league == team.league && it.teamId == team.teamId) }
            } else {
                cur + team
            },
        )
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

    // P136: topic following + local town, both Google News RSS
    // search feeds the user explicitly adds. Nothing followed
    // until the user types it.
    fun topics(): List<OttoFeedTopic> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_TOPICS, "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            OttoFeedTopic(o.getString("query"), o.getString("label"), o.optBoolean("local", false))
        }
    }.getOrDefault(emptyList())

    fun addTopic(raw: String, local: Boolean): Boolean {
        val label = raw.trim()
        if (label.isEmpty()) return false
        if (topics().any { it.label.equals(label, ignoreCase = true) && it.local == local }) return false
        val query = if (local) "\"" + label + "\"" else label
        saveTopics(topics() + OttoFeedTopic(query, label, local))
        return true
    }

    fun removeTopic(label: String, local: Boolean) {
        saveTopics(topics().filter { !(it.label == label && it.local == local) })
    }

    private fun saveTopics(list: List<OttoFeedTopic>) {
        val arr = JSONArray()
        for (t in list) {
            arr.put(JSONObject().put("query", t.query).put("label", t.label).put("local", t.local))
        }
        prefs.edit().putString(KEY_TOPICS, arr.toString()).apply()
    }

    /** Followed topics as fetchable sources, labelled Google News. */
    fun topicSources(): List<OttoFeedSource> = topics().map { topic ->
        val encoded = URLEncoder.encode(topic.query, "UTF-8")
        OttoFeedSource(
            id = "topic:" + topic.query,
            name = if (topic.local) "Local \u00b7 " + topic.label else "Google News \u00b7 " + topic.label,
            url = "https://news.google.com/rss/search?q=$encoded&hl=en-US&gl=US&ceid=US:en",
        )
    }

    // P136: saved stories, hidden stories, muted origins. All
    // explicit user choices, stored on-device only.
    fun savedItems(): List<OttoFeedItem> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_SAVED, "[]") ?: "[]")
        (0 until arr.length()).map { ottoFeedItemFromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun saveItem(item: OttoFeedItem) {
        if (savedItems().any { it.link == item.link }) return
        saveSaved(listOf(item) + savedItems())
    }

    fun unsaveItem(link: String) = saveSaved(savedItems().filter { it.link != link })

    private fun saveSaved(list: List<OttoFeedItem>) {
        val arr = JSONArray()
        for (item in list) arr.put(ottoFeedItemToJson(item))
        prefs.edit().putString(KEY_SAVED, arr.toString()).apply()
    }

    fun hiddenLinks(): Set<String> =
        (prefs.getString(KEY_HIDDEN, "") ?: "").split('\n').filter { it.isNotEmpty() }.toSet()

    fun hideItem(link: String) {
        prefs.edit().putString(KEY_HIDDEN, (hiddenLinks() + link).joinToString("\n")).apply()
    }

    fun mutedOrigins(): Set<String> =
        (prefs.getString(KEY_MUTED, "") ?: "").split('\n').filter { it.isNotEmpty() }.toSet()

    fun muteOrigin(origin: String) {
        if (origin.isEmpty()) return
        prefs.edit().putString(KEY_MUTED, (mutedOrigins() + origin).joinToString("\n")).apply()
    }

    fun unmuteOrigin(origin: String) {
        prefs.edit().putString(KEY_MUTED, (mutedOrigins() - origin).joinToString("\n")).apply()
    }

    // P136: weather + calendar mini cards, both opt-in.
    fun weatherEnabled(): Boolean = prefs.getBoolean(KEY_WEATHER_ON, false)
    fun setWeatherEnabled(on: Boolean) = prefs.edit().putBoolean(KEY_WEATHER_ON, on).apply()
    fun weatherPlace(): String = prefs.getString(KEY_WEATHER_PLACE, "") ?: ""
    fun setWeatherPlace(place: String) = prefs.edit().putString(KEY_WEATHER_PLACE, place.trim()).apply()
    fun weatherApp(): String = prefs.getString(KEY_WEATHER_APP, "") ?: ""
    fun setWeatherApp(pkg: String) = prefs.edit().putString(KEY_WEATHER_APP, pkg).apply()
    fun calendarEnabled(): Boolean = prefs.getBoolean(KEY_CALENDAR_ON, false)
    /** P137: manual mini-card order, saved on-device. */
    fun miniOrder(): List<String> =
        (prefs.getString(KEY_MINI_ORDER, "") ?: "").split('\n').filter { it.isNotEmpty() }
    fun setMiniOrder(keys: List<String>) {
        prefs.edit().putString(KEY_MINI_ORDER, keys.joinToString("\n")).apply()
    }
    fun setCalendarEnabled(on: Boolean) = prefs.edit().putBoolean(KEY_CALENDAR_ON, on).apply()

    // P138: NWS alerts, stocks, Kalshi odds. All opt-in,
    // nothing on or picked by default.
    fun wweEnabled(): Boolean = prefs.getBoolean(KEY_WWE_ON, false)
    fun setWweEnabled(on: Boolean) = prefs.edit().putBoolean(KEY_WWE_ON, on).apply()
    fun alertsEnabled(): Boolean = prefs.getBoolean(KEY_ALERTS_ON, false)
    fun setAlertsEnabled(on: Boolean) = prefs.edit().putBoolean(KEY_ALERTS_ON, on).apply()

    fun stockTickers(): List<String> =
        (prefs.getString(KEY_STOCKS, "") ?: "").split(',').filter { it.isNotEmpty() }

    fun addStockTicker(raw: String): Boolean {
        val ticker = raw.trim().uppercase()
        if (ticker.isEmpty() || ticker.length > 12) return false
        if (!ticker.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '^' }) {
            return false
        }
        if (ticker in stockTickers()) return false
        prefs.edit().putString(KEY_STOCKS, (stockTickers() + ticker).joinToString(",")).apply()
        return true
    }

    fun removeStockTicker(ticker: String) {
        prefs.edit().putString(
            KEY_STOCKS,
            stockTickers().filter { it != ticker }.joinToString(","),
        ).apply()
    }

    fun kalshiPicks(): List<OttoKalshiPick> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_KALSHI, "[]") ?: "[]")
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            OttoKalshiPick(o.getString("ticker"), o.getString("title"))
        }
    }.getOrDefault(emptyList())

    fun addKalshiPick(pick: OttoKalshiPick) {
        if (kalshiPicks().any { it.ticker == pick.ticker }) return
        saveKalshi(kalshiPicks() + pick)
    }

    fun removeKalshiPick(ticker: String) =
        saveKalshi(kalshiPicks().filter { it.ticker != ticker })

    private fun saveKalshi(list: List<OttoKalshiPick>) {
        val arr = JSONArray()
        for (pick in list) {
            arr.put(JSONObject().put("ticker", pick.ticker).put("title", pick.title))
        }
        prefs.edit().putString(KEY_KALSHI, arr.toString()).apply()
    }

    /**
     * A fingerprint of everything the feed shows. When it changes
     * (a source or team was picked in Settings), the cached cards
     * are stale and the next feed open refreshes at once.
     */
    fun fingerprint(): String =
        (selectedIds().sorted() + favourites().map { it.league + ":" + it.teamId } +
            topics().map { "topic:" + it.query } +
            listOf("weather:" + weatherEnabled() + ":" + weatherPlace()) +
            listOf("calendar:" + calendarEnabled()) +
            listOf("alerts:" + alertsEnabled() + ":" + weatherPlace()) +
            listOf("wwe:" + wweEnabled()) +
            stockTickers().map { "stock:" + it } +
            kalshiPicks().map { "kalshi:" + it.ticker })
            .joinToString("|")

    fun cachedItems(): List<OttoFeedItem> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_CACHE_ITEMS, "[]") ?: "[]")
        (0 until arr.length()).map { ottoFeedItemFromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun cacheFetchedAtMs(): Long = prefs.getLong(KEY_CACHE_AT, 0L)

    fun cacheFingerprint(): String = prefs.getString(KEY_CACHE_FP, "") ?: ""

    fun saveCache(
        items: List<OttoFeedItem>,
        scoresJson: String,
        fingerprintAtStart: String = fingerprint(),
    ) {
        val arr = JSONArray()
        for (item in items) arr.put(ottoFeedItemToJson(item))
        prefs.edit()
            .putString(KEY_CACHE_ITEMS, arr.toString())
            .putString(KEY_CACHE_SCORES, scoresJson)
            .putLong(KEY_CACHE_AT, System.currentTimeMillis())
            // P138 F80: stamp the picks the fetch STARTED with,
            // never picks changed mid-refresh — those must read
            // as changed on the next entry, not as fetched.
            .putString(KEY_CACHE_FP, fingerprintAtStart)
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
        private const val KEY_TOPICS = "topics_v1"
        private const val KEY_SAVED = "saved_v1"
        private const val KEY_HIDDEN = "hidden_v1"
        private const val KEY_MUTED = "muted_v1"
        private const val KEY_WEATHER_ON = "weather_on_v1"
        private const val KEY_WEATHER_PLACE = "weather_place_v1"
        private const val KEY_WEATHER_APP = "weather_app_v1"
        private const val KEY_CALENDAR_ON = "calendar_on_v1"
        private const val KEY_MINI_ORDER = "mini_order_v1"
        private const val KEY_ALERTS_ON = "alerts_on_v1"
        private const val KEY_WWE_ON = "wwe_on_v1"
        private const val KEY_STOCKS = "stocks_v1"
        private const val KEY_KALSHI = "kalshi_v1"
    }
}

internal fun ottoFeedItemToJson(item: OttoFeedItem): JSONObject = JSONObject()
    .put("title", item.title)
    .put("link", item.link)
    .put("source", item.source)
    .put("timeMs", item.timeMs)
    .put("imageUrl", item.imageUrl ?: "")
    .put("origin", item.origin)

internal fun ottoFeedItemFromJson(o: JSONObject): OttoFeedItem = OttoFeedItem(
    o.getString("title"),
    o.getString("link"),
    o.getString("source"),
    o.optLong("timeMs", 0L),
    o.optString("imageUrl", "").ifEmpty { null },
    o.optString("origin", ""),
)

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
    // P137 F79: round-robin per source (newest first within a
    // source) so every picked source, local town included, gets
    // slots instead of older local stories falling below a
    // global time-sorted cut.
    val byOrigin = merged.distinctBy { it.link }
        .groupBy { it.origin }
        .values.map { list -> list.sortedByDescending { it.timeMs } }
    val out = mutableListOf<OttoFeedItem>()
    var round = 0
    while (out.size < 80) {
        var added = false
        for (list in byOrigin) {
            if (round < list.size && out.size < 80) {
                out += list[round]
                added = true
            }
        }
        if (!added) break
        round++
    }
    return out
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
    var publisher = ""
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
                    publisher = ""
                }
                "title" -> if (inItem && title.isEmpty()) title = parser.nextText().trim()
                // P136: Google News items name the publisher in a
                // source element and repeat it as a title suffix.
                "source" -> if (inItem && publisher.isEmpty()) publisher = parser.nextText().trim()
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
                        val cleanTitle = if (publisher.isNotEmpty()) {
                            title.removeSuffix(" - " + publisher).trim()
                        } else {
                            title
                        }
                        items += OttoFeedItem(
                            title = cleanTitle,
                            link = link,
                            source = publisher.ifEmpty { sourceName },
                            timeMs = ottoFeedParseDate(dateText),
                            imageUrl = imageUrl,
                            origin = sourceName,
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
