package com.otto.launcher

import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/**
 * P137: typing suggestions. Cities come from Open-Meteo
 * geocoding; topics from Google's suggest endpoint. Both are
 * fetch-verified, keyless, and only called while the user types
 * in the picker. Failures return nothing — typing still works.
 */
internal fun ottoFeedCitySuggestions(query: String): List<String> {
    val q = query.trim()
    if (q.length < 2) return emptyList()
    val encoded = URLEncoder.encode(q, "UTF-8")
    val text = ottoFeedHttpGet(
        "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=5&language=en&format=json",
    ) ?: return emptyList()
    return runCatching {
        val results = JSONObject(text).optJSONArray("results") ?: JSONArray()
        (0 until results.length()).map {
            val r = results.getJSONObject(it)
            listOf(r.optString("name"), r.optString("admin1"), r.optString("country"))
                .filter { part -> part.isNotEmpty() }
                .joinToString(", ")
        }.distinct()
    }.getOrDefault(emptyList())
}

internal fun ottoFeedTopicSuggestions(query: String): List<String> {
    val q = query.trim()
    if (q.length < 2) return emptyList()
    val encoded = URLEncoder.encode(q, "UTF-8")
    val text = ottoFeedHttpGet(
        "https://suggestqueries.google.com/complete/search?client=firefox&q=$encoded",
    ) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(text).optJSONArray(1) ?: JSONArray()
        (0 until minOf(arr.length(), 5)).map { arr.optString(it) }
            .filter { it.isNotEmpty() }
    }.getOrDefault(emptyList())
}
