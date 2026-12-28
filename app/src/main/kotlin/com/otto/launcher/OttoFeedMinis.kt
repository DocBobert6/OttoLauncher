package com.otto.launcher

import android.util.Log
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * P138 (Otto Feed): NWS alerts, stocks and Kalshi odds mini
 * cards. All three are opt-in, fetched only when the feed
 * opens or refreshes, and degrade to no card on any failure —
 * no data is ever invented. Gas prices near town were
 * researched and dropped: station-level prices have no
 * legitimate free source (GasBuddy forbids scraping, EIA and
 * AAA publish averages only), so Otto shows no gas card
 * rather than fake one. See work-p138 RESEARCH.md.
 */

data class OttoKalshiPick(val ticker: String, val title: String)

/** Every P138 mini card the user switched on, keyed for reorder. */
internal fun ottoFeedFetchExtraMinis(
    store: OttoFeedStore,
): List<Pair<String, OttoMiniCard>> {
    val out = mutableListOf<Pair<String, OttoMiniCard>>()
    if (store.alertsEnabled()) {
        ottoFeedFetchAlerts(store.weatherPlace())?.let { out += "alerts" to it }
    }
    if (store.wweEnabled()) {
        ottoFeedFetchWwe()?.let { out += "wwe" to it }
    }
    out += ottoFeedFetchStocks(store.stockTickers())
    out += ottoFeedFetchKalshi(store.kalshiPicks())
    return out
}

/**
 * Active NWS alerts for the user's typed town. An honest
 * no-alerts card when the point has none; null only when the
 * town cannot be placed or NWS does not answer.
 */
internal fun ottoFeedFetchAlerts(place: String): OttoMiniCard? {
    val trimmed = place.trim()
    if (trimmed.isEmpty()) {
        return OttoMiniCard(
            label = "NWS alerts",
            headline = "Set a town",
            detail = "In Feed sources, Mini cards",
        )
    }
    return runCatching {
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        val geoText = ottoFeedHttpGet(
            "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=1&language=en&format=json",
        ) ?: return null
        val results = JSONObject(geoText).optJSONArray("results") ?: return null
        if (results.length() == 0) return null
        val hit = results.getJSONObject(0)
        val lat = hit.getDouble("latitude")
        val lon = hit.getDouble("longitude")
        val name = hit.optString("name", trimmed)
        val alertsText = ottoFeedHttpGet(
            "https://api.weather.gov/alerts/active?point=$lat,$lon",
        ) ?: return null
        val features = JSONObject(alertsText).optJSONArray("features")
        val alerts = mutableListOf<JSONObject>()
        if (features != null) {
            for (i in 0 until features.length()) {
                val props = features.getJSONObject(i).optJSONObject("properties")
                if (props != null) alerts += props
            }
        }
        if (alerts.isEmpty()) {
            return OttoMiniCard(
                label = "NWS alerts · $name",
                headline = "No active alerts",
                detail = "National Weather Service",
            )
        }
        val rank = mapOf("Extreme" to 0, "Severe" to 1, "Moderate" to 2, "Minor" to 3)
        val top = alerts.sortedBy { rank[it.optString("severity")] ?: 4 }.first()
        val event = top.optString("event", "Weather alert")
        val severity = top.optString("severity", "")
        val expiresMs = ottoFeedParseDate(top.optString("expires", ""))
        val until = if (expiresMs > 0L) {
            "until " + SimpleDateFormat("EEE h:mm a", Locale.getDefault())
                .format(Date(expiresMs))
        } else {
            ""
        }
        val more = if (alerts.size > 1) " +" + (alerts.size - 1) + " more" else ""
        OttoMiniCard(
            label = "NWS alerts · $name",
            headline = event + more,
            detail = listOf(severity, until).filter { it.isNotEmpty() }
                .joinToString(" · ").ifEmpty { "National Weather Service" },
        )
    }.onFailure { Log.w("Otto", "Otto Feed: alerts failed: $it") }.getOrNull()
}

/**
 * One card per ticker the user typed. Yahoo's public chart
 * endpoint is unofficial and the quote may be delayed; the
 * card says so. A ticker that does not answer is skipped.
 */
internal fun ottoFeedFetchStocks(
    tickers: List<String>,
): List<Pair<String, OttoMiniCard>> {
    val out = mutableListOf<Pair<String, OttoMiniCard>>()
    for (ticker in tickers) {
        val card = runCatching {
            val encoded = URLEncoder.encode(ticker, "UTF-8")
            val text = ottoFeedHttpGet(
                "https://query1.finance.yahoo.com/v8/finance/chart/$encoded?range=1d&interval=1d",
            ) ?: return@runCatching null
            val result = JSONObject(text).optJSONObject("chart")
                ?.optJSONArray("result") ?: return@runCatching null
            if (result.length() == 0) return@runCatching null
            val meta = result.getJSONObject(0).optJSONObject("meta")
                ?: return@runCatching null
            val price = meta.optDouble("regularMarketPrice", Double.NaN)
            if (price.isNaN()) return@runCatching null
            val prev = meta.optDouble(
                "chartPreviousClose",
                meta.optDouble("previousClose", Double.NaN),
            )
            val change = if (!prev.isNaN() && prev != 0.0) {
                val pct = (price - prev) / prev * 100.0
                String.format(Locale.US, "%+.1f%%", pct)
            } else {
                ""
            }
            val currency = meta.optString("currency", "")
            OttoMiniCard(
                label = "Stock · delayed",
                headline = ticker + " " +
                    String.format(Locale.US, "%.2f", price) +
                    if (currency.isEmpty()) "" else " $currency",
                detail = listOf(change, "Yahoo, unofficial")
                    .filter { it.isNotEmpty() }.joinToString(" · "),
            )
        }.onFailure { Log.w("Otto", "Otto Feed: stock $ticker failed: $it") }
            .getOrNull()
        if (card != null) out += "stock:$ticker" to card
    }
    return out
}

/**
 * Odds for the Kalshi markets the user picked. Public market
 * data only — no account, and Otto never places bets.
 */
internal fun ottoFeedFetchKalshi(
    picks: List<OttoKalshiPick>,
): List<Pair<String, OttoMiniCard>> {
    val out = mutableListOf<Pair<String, OttoMiniCard>>()
    for (pick in picks) {
        val card = runCatching {
            val encoded = URLEncoder.encode(pick.ticker, "UTF-8")
            val text = ottoFeedHttpGet(
                "https://api.elections.kalshi.com/trade-api/v2/markets/$encoded",
            ) ?: return@runCatching null
            val market = JSONObject(text).optJSONObject("market")
                ?: return@runCatching null
            val bid = market.optString("yes_bid_dollars", "").toDoubleOrNull()
            val ask = market.optString("yes_ask_dollars", "").toDoubleOrNull()
            val last = market.optString("last_price_dollars", "").toDoubleOrNull()
            val yes = when {
                bid != null && ask != null && ask > 0.0 -> (bid + ask) / 2.0
                last != null -> last
                else -> return@runCatching null
            }
            val pct = Math.round(yes * 100.0).toInt()
            OttoMiniCard(
                label = "Kalshi · " + pick.title,
                headline = "Yes $pct%",
                detail = "Kalshi odds only",
            )
        }.onFailure { Log.w("Otto", "Otto Feed: Kalshi ${pick.ticker} failed: $it") }
            .getOrNull()
        if (card != null) out += "kalshi:" + pick.ticker to card
    }
    return out
}

/**
 * Market search for the picker. Kalshi has no text search, so
 * open events are paged (picker only, at most three pages) and
 * titles are matched against the user's keyword on-device.
 */
internal fun ottoFeedKalshiSearch(keyword: String): List<OttoKalshiPick> {
    val needle = keyword.trim().lowercase(Locale.US)
    if (needle.length < 2) return emptyList()
    val found = mutableListOf<OttoKalshiPick>()
    var cursor = ""
    repeat(3) {
        if (found.size >= 12) return found
        val page = runCatching {
            var url = "https://api.elections.kalshi.com/trade-api/v2/events" +
                "?status=open&with_nested_markets=true&limit=200"
            if (cursor.isNotEmpty()) {
                url += "&cursor=" + URLEncoder.encode(cursor, "UTF-8")
            }
            val text = ottoFeedHttpGet(url) ?: return@runCatching null
            JSONObject(text)
        }.onFailure { Log.w("Otto", "Otto Feed: Kalshi search failed: $it") }
            .getOrNull() ?: return found
        val events = page.optJSONArray("events") ?: return found
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            val eventTitle = event.optString("title", "")
            val markets = event.optJSONArray("markets") ?: continue
            for (j in 0 until markets.length()) {
                val market = markets.getJSONObject(j)
                val title = market.optString("title", eventTitle)
                val haystack = (eventTitle + " " + title + " " +
                    event.optString("category", "")).lowercase(Locale.US)
                if (needle in haystack) {
                    val ticker = market.optString("ticker", "")
                    if (ticker.isNotEmpty() && found.none { it.ticker == ticker }) {
                        found += OttoKalshiPick(ticker, title)
                    }
                }
                if (found.size >= 12) return found
            }
        }
        cursor = page.optString("cursor", "")
        if (cursor.isEmpty()) return found
    }
    return found
}


/**
 * Next WWE event. ESPN has no WWE scoreboard league, so the
 * source is TheSportsDB's free API (WWE league 4444),
 * community-maintained and labelled on the card. Honest
 * no-event card when nothing is listed; null on no answer.
 */
internal fun ottoFeedFetchWwe(): OttoMiniCard? {
    return runCatching {
        val text = ottoFeedHttpGet(
            "https://www.thesportsdb.com/api/v1/json/123/eventsnextleague.php?id=4444",
        ) ?: return null
        val events = JSONObject(text).optJSONArray("events")
        if (events == null || events.length() == 0) {
            return OttoMiniCard(
                label = "WWE · next event",
                headline = "No event listed",
                detail = "TheSportsDB",
            )
        }
        val event = events.getJSONObject(0)
        val name = event.optString("strEvent", "").ifEmpty { "WWE event" }
        val date = event.optString("dateEvent", "")
        val time = event.optString("strTime", "")
        val whenText = listOf(date, time.removeSuffix(":00"))
            .filter { it.isNotEmpty() }.joinToString(" ")
        val venue = event.optString("strVenue", "")
        OttoMiniCard(
            label = "WWE · next event",
            headline = name,
            detail = listOf(whenText, venue).filter { it.isNotEmpty() }
                .joinToString(" · ").ifEmpty { "TheSportsDB" },
        )
    }.onFailure { Log.w("Otto", "Otto Feed: WWE failed: $it") }.getOrNull()
}
