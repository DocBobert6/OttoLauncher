package com.otto.launcher

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONObject

/**
 * P136 (Otto Feed): weather and calendar mini cards.
 *
 * Weather data always comes from the same two sources — Open-Meteo
 * (geocoding + current conditions) and the National Weather Service
 * (the short forecast) — whatever app the card opens. The place is
 * a town the user types; Otto asks for no location permission for
 * the feed. Tapping opens Frontglass or Aura when either is
 * installed, or another weather app the user chose.
 *
 * The calendar card is opt-in: READ_CALENDAR is asked only when
 * the user switches it on, and the next event never leaves the
 * phone.
 */

data class OttoMiniCard(
    val label: String,
    val headline: String,
    val detail: String,
)

const val OTTO_FRONTGLASS_PACKAGE = "app.frontglass.weather"
const val OTTO_AURA_PACKAGE = "com.docbobert6.auraweather"

/** The weather app a tap opens, or null when none is available. */
internal fun ottoFeedWeatherApp(context: Context, store: OttoFeedStore): String? {
    val chosen = store.weatherApp()
    if (chosen.isNotEmpty() && ottoFeedAppInstalled(context, chosen)) return chosen
    if (ottoFeedAppInstalled(context, OTTO_FRONTGLASS_PACKAGE)) return OTTO_FRONTGLASS_PACKAGE
    if (ottoFeedAppInstalled(context, OTTO_AURA_PACKAGE)) return OTTO_AURA_PACKAGE
    return null
}

internal fun ottoFeedAppInstalled(context: Context, pkg: String): Boolean =
    runCatching {
        context.packageManager.getLaunchIntentForPackage(pkg) != null
    }.getOrDefault(false)

/** P137: known weather packages; label match catches the rest. */
private val OTTO_WEATHER_PACKAGES = setOf(
    OTTO_FRONTGLASS_PACKAGE, OTTO_AURA_PACKAGE,
    "com.accuweather.android", "com.weather.Weather", "com.wunderground.android.weather",
    "co.windyapp.android", "no.nrk.yr", "bbc.mobile.weather", "com.google.android.apps.weather",
    "org.breezyweather", "com.deathrayresearch.outside", "net.reevam.cirrus",
)

/** Installed weather apps only, for the Opens picker. */
internal fun ottoFeedWeatherApps(context: Context): List<Pair<String, String>> {
    val pm = context.packageManager
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val infos = runCatching { pm.queryIntentActivities(query, 0) }.getOrNull()
        ?: return emptyList()
    return infos
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .distinctBy { it.first }
        .filter { it.first != context.packageName }
        .filter {
            it.first in OTTO_WEATHER_PACKAGES ||
                it.second.contains("weather", ignoreCase = true)
        }
        .sortedBy { it.second.lowercase(Locale.getDefault()) }
}

internal fun ottoFeedOpenApp(context: Context, pkg: String) {
    runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (intent != null) context.startActivity(intent)
    }
}

/**
 * Current weather for the user's typed place. Null on any failure —
 * the card simply does not show, and no weather is ever invented.
 */
internal fun ottoFeedFetchWeather(place: String): OttoMiniCard? {
    val trimmed = place.trim()
    if (trimmed.isEmpty()) return null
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
        val region = hit.optString("admin1", "")
        val placeLabel = if (region.isEmpty()) name else "$name, $region"

        val forecastText = ottoFeedHttpGet(
            "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,weather_code" +
                "&daily=temperature_2m_max,temperature_2m_min" +
                "&temperature_unit=fahrenheit&timezone=auto&forecast_days=1",
        ) ?: return null
        val forecast = JSONObject(forecastText)
        val current = forecast.getJSONObject("current")
        val tempF = current.getDouble("temperature_2m")
        val condition = ottoFeedWeatherCondition(current.optInt("weather_code", -1))
        val daily = forecast.optJSONObject("daily")
        val high = daily?.optJSONArray("temperature_2m_max")?.optDouble(0, Double.NaN)
        val low = daily?.optJSONArray("temperature_2m_min")?.optDouble(0, Double.NaN)
        val range = if (high != null && low != null && !high.isNaN() && !low.isNaN()) {
            "H ${high.toInt()}° L ${low.toInt()}°"
        } else {
            ""
        }

        // NWS short forecast for the same place; absent outside
        // its coverage, and the card still stands on Open-Meteo.
        val nwsShort = runCatching {
            val pointsText = ottoFeedHttpGet("https://api.weather.gov/points/$lat,$lon")
                ?: return@runCatching ""
            val forecastUrl = JSONObject(pointsText)
                .getJSONObject("properties").getString("forecast")
            val nwsText = ottoFeedHttpGet(forecastUrl) ?: return@runCatching ""
            JSONObject(nwsText).getJSONObject("properties")
                .getJSONArray("periods").getJSONObject(0)
                .optString("shortForecast", "")
        }.getOrDefault("")

        OttoMiniCard(
            label = "Weather · $placeLabel",
            headline = "${tempF.toInt()}° $condition",
            detail = listOf(nwsShort, range).filter { it.isNotEmpty() }
                .joinToString(" · ").ifEmpty { "Open-Meteo · NWS" },
        )
    }.onFailure { Log.w("Otto", "Otto Feed: weather failed: $it") }.getOrNull()
}

private fun ottoFeedWeatherCondition(code: Int): String = when (code) {
    0 -> "Clear"
    1, 2 -> "Partly cloudy"
    3 -> "Overcast"
    45, 48 -> "Fog"
    51, 53, 55, 56, 57 -> "Drizzle"
    61, 63, 65, 66, 67, 80, 81, 82 -> "Rain"
    71, 73, 75, 77, 85, 86 -> "Snow"
    95, 96, 99 -> "Thunderstorms"
    else -> "Weather"
}

/**
 * The next calendar event, or an honest no-events card. Null when
 * the card is off or permission was not granted — never a prompt
 * from here; permission is asked only in the picker, on enable.
 */
internal fun ottoFeedNextEvent(context: Context): OttoMiniCard? {
    val granted = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CALENDAR,
    ) == PackageManager.PERMISSION_GRANTED
    if (!granted) return null
    return runCatching {
        val now = System.currentTimeMillis()
        val horizon = now + 7L * 24 * 60 * 60 * 1000
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(now.toString())
            .appendPath(horizon.toString())
            .build()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY,
        )
        context.contentResolver.query(
            uri,
            projection,
            null,
            null,
            CalendarContract.Instances.BEGIN + " ASC",
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val title = cursor.getString(0)?.ifEmpty { null } ?: "Event"
                val begin = cursor.getLong(1)
                val allDay = cursor.getInt(2) != 0
                OttoMiniCard(
                    label = "Calendar",
                    headline = title,
                    detail = ottoFeedEventWhen(begin, allDay),
                )
            } else {
                OttoMiniCard("Calendar", "Nothing coming up", "Next 7 days")
            }
        }
    }.onFailure { Log.w("Otto", "Otto Feed: calendar failed: $it") }.getOrNull()
}

private fun ottoFeedEventWhen(beginMs: Long, allDay: Boolean): String {
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = beginMs }
    val day = when {
        then.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
            then.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) -> "Today"
        then.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
            then.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR) + 1 -> "Tomorrow"
        else -> SimpleDateFormat("EEE d MMM", Locale.getDefault()).format(Date(beginMs))
    }
    if (allDay) return "$day · All day"
    val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(beginMs))
    return "$day · $time"
}
