package com.otto.launcher

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * P134 (Otto Feed): favourite-team score cards. The data is ESPN's
 * public site API — keyless and undocumented, so it can change or
 * vanish without notice. Everything here degrades gracefully: a
 * failed fetch keeps the cached card, and no card is ever invented.
 * Fetched only when the feed opens, never in the background.
 */

data class OttoLeague(val id: String, val label: String, val path: String)

val OTTO_LEAGUES: List<OttoLeague> = listOf(
    OttoLeague("nfl", "NFL", "football/nfl"),
    OttoLeague("nba", "NBA", "basketball/nba"),
    OttoLeague("mlb", "MLB", "baseball/mlb"),
    OttoLeague("nhl", "NHL", "hockey/nhl"),
)

data class OttoTeam(val id: String, val name: String)

data class OttoScoreCard(
    val leagueLabel: String,
    val teamName: String,
    val headline: String,
    val detail: String,
    val logoUrl: String = "",
    val id: String = "",
)

private fun ottoEspnUrl(path: String, tail: String): String =
    "https://site.api.espn.com/apis/site/v2/sports/$path/$tail"

/** Every team in a league, for the picker. Empty on any failure. */
internal fun ottoFeedFetchTeams(league: OttoLeague): List<OttoTeam> {
    val text = runCatching { ottoFeedHttpGet(ottoEspnUrl(league.path, "teams")) }.getOrNull()
        ?: return emptyList()
    return runCatching {
        val teams = JSONObject(text)
            .getJSONArray("sports").getJSONObject(0)
            .getJSONArray("leagues").getJSONObject(0)
            .getJSONArray("teams")
        (0 until teams.length()).map {
            val team = teams.getJSONObject(it).getJSONObject("team")
            OttoTeam(team.getString("id"), team.getString("displayName"))
        }.sortedBy { it.name }
    }.onFailure { Log.w("Otto", "Otto Feed: team list failed for ${league.label}: $it") }
        .getOrDefault(emptyList())
}

/**
 * One score card per favourite team: the live game when there is
 * one, else the next scheduled game on the scoreboard, else the
 * latest final. A league with no game for the team on the current
 * scoreboard says so plainly.
 */
internal fun ottoFeedFetchScores(favourites: List<OttoFavouriteTeam>): List<OttoScoreCard> {
    val cards = mutableListOf<OttoScoreCard>()
    for (favourite in favourites) {
        val league = OTTO_LEAGUES.firstOrNull { it.id == favourite.league } ?: continue
        val text = runCatching { ottoFeedHttpGet(ottoEspnUrl(league.path, "scoreboard")) }
            .getOrNull()
        if (text == null) {
            Log.w("Otto", "Otto Feed: no scoreboard for ${league.label}")
            continue
        }
        val card = runCatching { ottoFeedScoreCard(text, league, favourite) }
            .onFailure { Log.w("Otto", "Otto Feed: score parse failed for ${league.label}: $it") }
            .getOrNull()
        if (card != null) cards += card
    }
    return cards
}

private fun ottoFeedScoreCard(
    scoreboardJson: String,
    league: OttoLeague,
    favourite: OttoFavouriteTeam,
): OttoScoreCard {
    val events = JSONObject(scoreboardJson).optJSONArray("events") ?: JSONArray()
    var live: JSONObject? = null
    var next: JSONObject? = null
    var nextAt = Long.MAX_VALUE
    var latestFinal: JSONObject? = null
    var latestFinalAt = Long.MIN_VALUE
    for (i in 0 until events.length()) {
        val event = events.getJSONObject(i)
        val competitors = event.optJSONArray("competitions")
            ?.optJSONObject(0)?.optJSONArray("competitors") ?: continue
        val mine = (0 until competitors.length()).any {
            competitors.getJSONObject(it).optJSONObject("team")?.optString("id") == favourite.teamId
        }
        if (!mine) continue
        val state = event.optJSONObject("status")?.optJSONObject("type")
            ?.optString("state") ?: ""
        val at = ottoFeedParseEspnDate(event.optString("date", ""))
        when (state) {
            "in" -> live = event
            "pre" -> if (at in 1 until nextAt) {
                next = event
                nextAt = at
            }
            "post" -> if (at > latestFinalAt) {
                latestFinal = event
                latestFinalAt = at
            }
        }
    }
    val chosen = live ?: next ?: latestFinal
        ?: return OttoScoreCard(
            league.label,
            favourite.teamName,
            favourite.teamName,
            "No game on the current ${league.label} scoreboard",
        )
    val competitors = chosen.getJSONArray("competitions").getJSONObject(0)
        .getJSONArray("competitors")
    val sides = (0 until competitors.length()).map { competitors.getJSONObject(it) }
    val away = sides.firstOrNull { it.optString("homeAway") == "away" } ?: sides.firstOrNull()
    val home = sides.firstOrNull { it.optString("homeAway") == "home" }
        ?: sides.lastOrNull()
    fun sideText(side: JSONObject?): String {
        if (side == null) return "?"
        val name = side.optJSONObject("team")?.optString("abbreviation")?.ifEmpty { null }
            ?: side.optJSONObject("team")?.optString("displayName") ?: "?"
        val score = side.optString("score", "")
        return if (score.isEmpty()) name else "$name $score"
    }
    val status = chosen.optJSONObject("status")?.optJSONObject("type")
    val detail = status?.optString("shortDetail", "")?.ifEmpty { null }
        ?: status?.optString("detail", "") ?: ""
    val mine = sides.firstOrNull {
        it.optJSONObject("team")?.optString("id") == favourite.teamId
    }
    val myTeam = mine?.optJSONObject("team")
    val myAbbr = myTeam?.optString("abbreviation")?.ifEmpty { null } ?: favourite.teamName
    return OttoScoreCard(
        leagueLabel = league.label,
        teamName = myAbbr,
        headline = "${sideText(away)} at ${sideText(home)}",
        detail = detail.ifEmpty { league.label },
        logoUrl = myTeam?.optString("logo", "") ?: "",
        id = league.id + ":" + favourite.teamId,
    )
}

private fun ottoFeedParseEspnDate(text: String): Long {
    if (text.isEmpty()) return 0L
    val patterns = listOf("yyyy-MM-dd'T'HH:mm'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")
    for (pattern in patterns) {
        val parsed = runCatching {
            val format = SimpleDateFormat(pattern, Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            format.parse(text)?.time
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return 0L
}

internal fun ottoFeedScoresToJson(cards: List<OttoScoreCard>): String {
    val arr = JSONArray()
    for (card in cards) {
        arr.put(
            JSONObject()
                .put("leagueLabel", card.leagueLabel)
                .put("teamName", card.teamName)
                .put("headline", card.headline)
                .put("detail", card.detail)
                .put("logoUrl", card.logoUrl)
                .put("id", card.id),
        )
    }
    return arr.toString()
}

internal fun ottoFeedScoresFromJson(text: String): List<OttoScoreCard> = runCatching {
    val arr = JSONArray(text)
    (0 until arr.length()).map {
        val o = arr.getJSONObject(it)
        OttoScoreCard(
            o.getString("leagueLabel"),
            o.getString("teamName"),
            o.getString("headline"),
            o.getString("detail"),
            o.optString("logoUrl", ""),
            o.optString("id", ""),
        )
    }
}.getOrDefault(emptyList())
