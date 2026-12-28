package com.otto.launcher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P138: picker rows for the alerts, stocks and Kalshi mini
 * cards, plus the honest gas-prices note. Nothing here is on
 * or picked until the user does it.
 */
@Composable
internal fun OttoFeedExtraMinisSection(
    store: OttoFeedStore,
    textColor: Color,
    mutedColor: Color,
    onChanged: () -> Unit,
) {
    var alertsOn by remember { mutableStateOf(store.alertsEnabled()) }
    var place by remember { mutableStateOf(store.weatherPlace()) }
    OttoFeedSourceRow(
        name = "NWS weather alerts",
        checked = alertsOn,
        textColor = textColor,
        onCheckedChange = { on ->
            alertsOn = on
            store.setAlertsEnabled(on)
            onChanged()
        },
    )
    if (alertsOn) {
        Text(
            text = "Active National Weather Service alerts for your town, or an honest no-alerts card. Uses the same town as Weather.",
            color = mutedColor,
            fontSize = 13.sp,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = place,
                onValueChange = { place = it },
                label = { Text("Town") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(onClick = {
                store.setWeatherPlace(place)
                onChanged()
            }) {
                Text(text = "Set", color = textColor)
            }
        }
    }
    var wweOn by remember { mutableStateOf(store.wweEnabled()) }
    OttoFeedSourceRow(
        name = "WWE — next event",
        checked = wweOn,
        textColor = textColor,
        onCheckedChange = { on ->
            wweOn = on
            store.setWweEnabled(on)
            onChanged()
        },
    )
    Text(
        text = "Next WWE event name, date and time. ESPN has no WWE scoreboard, so data comes from TheSportsDB's free community database.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    OttoFeedStocksSection(store, textColor, mutedColor, onChanged)
    OttoFeedKalshiSection(store, textColor, mutedColor, onChanged)
    Text(
        text = "Gas prices near town",
        color = textColor,
        fontSize = 16.sp,
        modifier = Modifier.padding(top = 12.dp),
    )
    Text(
        text = "Not available: station prices have no free source Otto may use — GasBuddy forbids scraping, and AAA publishes state and metro averages only, and its terms do not permit Otto to display them. No card rather than a made-up price.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun OttoFeedStocksSection(
    store: OttoFeedStore,
    textColor: Color,
    mutedColor: Color,
    onChanged: () -> Unit,
) {
    var tickers by remember { mutableStateOf(store.stockTickers()) }
    var draft by remember { mutableStateOf("") }
    Text(
        text = "Stocks",
        color = textColor,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp),
    )
    Text(
        text = "Add tickers you want, one mini card each. Quotes come from Yahoo's public endpoint — unofficial and possibly delayed, labelled on the card. Not investment advice.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("Ticker, e.g. AAPL") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        TextButton(onClick = {
            if (store.addStockTicker(draft)) {
                tickers = store.stockTickers()
                draft = ""
                onChanged()
            }
        }) {
            Text(text = "Add", color = textColor)
        }
    }
    for (ticker in tickers) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = ticker, color = textColor, fontSize = 15.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                store.removeStockTicker(ticker)
                tickers = store.stockTickers()
                onChanged()
            }) {
                Text(text = "Remove", color = textColor)
            }
        }
    }
}

@Composable
private fun OttoFeedKalshiSection(
    store: OttoFeedStore,
    textColor: Color,
    mutedColor: Color,
    onChanged: () -> Unit,
) {
    var picks by remember { mutableStateOf(store.kalshiPicks()) }
    var draft by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<OttoKalshiPick>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Text(
        text = "Kalshi odds",
        color = textColor,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 12.dp),
    )
    Text(
        text = "Search a topic, tap a market to follow its Yes odds. Odds only — Otto never places bets and needs no Kalshi account.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("Topic") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        TextButton(
            enabled = !searching,
            onClick = {
                searching = true
                searched = false
                scope.launch {
                    results = withContext(Dispatchers.IO) {
                        ottoFeedKalshiSearch(draft)
                    }
                    searching = false
                    searched = true
                }
            },
        ) {
            Text(text = if (searching) "Searching…" else "Search", color = textColor)
        }
    }
    if (searched && results.isEmpty()) {
        Text(
            text = "No open markets matched that topic. Try a shorter word, a team name, or a series like Super Bowl.",
            color = mutedColor,
            fontSize = 13.sp,
            modifier = Modifier.padding(vertical = 6.dp),
        )
    }
    for (result in results) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    store.addKalshiPick(result)
                    picks = store.kalshiPicks()
                    onChanged()
                }
                .padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        ) {
            Text(text = result.title, color = textColor, fontSize = 14.sp)
            Text(text = result.ticker, color = mutedColor, fontSize = 12.sp)
        }
    }
    for (pick in picks) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = pick.title, color = textColor, fontSize = 15.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                store.removeKalshiPick(pick.ticker)
                picks = store.kalshiPicks()
                onChanged()
            }) {
                Text(text = "Remove", color = textColor)
            }
        }
    }
}
