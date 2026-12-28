package com.otto.launcher

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * P134 (Otto Feed): the source picker — reached from the feed page
 * and from Settings. Built-in sources start switched off; the user
 * turns on what they want, adds their own RSS addresses, and picks
 * favourite teams for score cards. Every change writes the store
 * at once; the feed refreshes on its next open.
 */
@Composable
fun OttoFeedPickerContent(
    textColor: Color,
    mutedColor: Color,
    onChanged: () -> Unit = {},
) {
    val context = LocalContext.current
    val store = remember { OttoFeedStore(context.applicationContext) }
    var selected by remember { mutableStateOf(store.selectedIds()) }
    var custom by remember { mutableStateOf(store.customSources()) }
    var favourites by remember { mutableStateOf(store.favourites()) }
    var topics by remember { mutableStateOf(store.topics()) }
    var muted by remember { mutableStateOf(store.mutedOrigins()) }

    Text(
        text = "News sources",
        color = textColor,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Nothing is on until you turn it on. Headlines only — tap a card to read in your browser.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
    )
    for (source in OTTO_FEED_SOURCES) {
        OttoFeedSourceRow(
            name = source.name,
            checked = source.id in selected,
            textColor = textColor,
            onCheckedChange = { on ->
                store.setSelected(source.id, on)
                selected = store.selectedIds()
                onChanged()
            },
        )
    }

    Spacer(modifier = Modifier.height(16.dp))
    OttoFeedCustomSources(
        custom = custom,
        selected = selected,
        textColor = textColor,
        mutedColor = mutedColor,
        onAdd = { url ->
            val added = store.addCustomSource(url)
            if (added) {
                custom = store.customSources()
                selected = store.selectedIds()
                onChanged()
            }
            added
        },
        onToggle = { source, on ->
            store.setSelected(source.id, on)
            selected = store.selectedIds()
            onChanged()
        },
        onRemove = { source ->
            store.removeCustomSource(source.id)
            custom = store.customSources()
            selected = store.selectedIds()
            onChanged()
        },
    )

    Spacer(modifier = Modifier.height(16.dp))
    OttoFeedTopicsSection(
        topics = topics,
        textColor = textColor,
        mutedColor = mutedColor,
        onAdd = { raw, local ->
            val added = store.addTopic(raw, local)
            if (added) {
                topics = store.topics()
                onChanged()
            }
            added
        },
        onRemove = { topic ->
            store.removeTopic(topic.label, topic.local)
            topics = store.topics()
            onChanged()
        },
    )

    Spacer(modifier = Modifier.height(16.dp))
    OttoFeedMiniCardsSection(
        store = store,
        textColor = textColor,
        mutedColor = mutedColor,
        onChanged = onChanged,
    )

    if (muted.isNotEmpty()) {
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "Muted",
            color = textColor,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        for (origin in muted.sorted()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = origin, color = textColor, fontSize = 15.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    store.unmuteOrigin(origin)
                    muted = store.mutedOrigins()
                    onChanged()
                }) {
                    Text(text = "Unmute", color = textColor)
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(16.dp))
    Text(
        text = "Favourite teams",
        color = textColor,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Pick as many teams per league as you like. Their next, live or final games show at the top of the feed.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
    )
    for (league in OTTO_LEAGUES) {
        OttoFeedLeaguePicker(
            league = league,
            favourites = favourites.filter { it.league == league.id },
            textColor = textColor,
            mutedColor = mutedColor,
            onToggle = { team ->
                store.toggleFavourite(
                    OttoFavouriteTeam(league.id, league.label, team.id, team.name),
                )
                favourites = store.favourites()
                onChanged()
            },
        )
    }
}

@Composable
internal fun OttoFeedSourceRow(
    name: String,
    checked: Boolean,
    textColor: Color,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            color = textColor,
            fontSize = 16.sp,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun OttoFeedCustomSources(
    custom: List<OttoFeedSource>,
    selected: Set<String>,
    textColor: Color,
    mutedColor: Color,
    onAdd: (String) -> Boolean,
    onToggle: (OttoFeedSource, Boolean) -> Unit,
    onRemove: (OttoFeedSource) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    Text(
        text = "Your own RSS",
        color = textColor,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    )
    for (source in custom) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = source.name, color = textColor, fontSize = 16.sp)
                Text(text = source.url, color = mutedColor, fontSize = 12.sp)
            }
            Switch(
                checked = source.id in selected,
                onCheckedChange = { onToggle(source, it) },
            )
            TextButton(onClick = { onRemove(source) }) {
                Text(text = "Remove", color = textColor)
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text("RSS address") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        TextButton(
            onClick = {
                note = if (onAdd(draft)) {
                    draft = ""
                    null
                } else {
                    "That address does not look like an RSS feed URL."
                }
            },
        ) {
            Text(text = "Add", color = textColor)
        }
    }
    val shownNote = note
    if (shownNote != null) {
        Text(
            text = shownNote,
            color = mutedColor,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun OttoFeedLeaguePicker(
    league: OttoLeague,
    favourites: List<OttoFavouriteTeam>,
    textColor: Color,
    mutedColor: Color,
    onToggle: (OttoTeam) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var teams by remember { mutableStateOf<List<OttoTeam>?>(null) }
    LaunchedEffect(expanded) {
        if (expanded && teams == null) {
            teams = withContext(Dispatchers.IO) { ottoFeedFetchTeams(league) }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = league.label, color = textColor, fontSize = 16.sp)
            Text(
                text = if (favourites.isEmpty()) "No teams chosen" else favourites.joinToString(", ") { it.teamName },
                color = mutedColor,
                fontSize = 13.sp,
            )
        }
        Text(text = if (expanded) "‹" else "›", color = mutedColor, fontSize = 20.sp)
    }
    if (expanded) {
        val loaded = teams
        when {
            loaded == null -> Text(
                text = "Loading teams…",
                color = mutedColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
            )
            loaded.isEmpty() -> Text(
                text = "Could not load ${league.label} teams. Check the connection and try again.",
                color = mutedColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(start = 12.dp, bottom = 8.dp),
            )
            else -> Column(modifier = Modifier.padding(start = 12.dp)) {
                for (team in loaded) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(team) }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = team.name,
                            color = textColor,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (favourites.any { it.teamId == team.id }) {
                            Text(text = "Chosen", color = mutedColor, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

/**
 * P136: topic following and local news. Both are Google News RSS
 * search feeds for words the user types, labelled as such on every
 * card. Local news is a town name, never a location permission.
 */
@Composable
private fun OttoFeedTopicsSection(
    topics: List<OttoFeedTopic>,
    textColor: Color,
    mutedColor: Color,
    onAdd: (String, Boolean) -> Boolean,
    onRemove: (OttoFeedTopic) -> Unit,
) {
    var topicDraft by remember { mutableStateOf("") }
    var townDraft by remember { mutableStateOf("") }
    Text(
        text = "Topics you follow",
        color = textColor,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Headlines from Google News for a topic you name — a team, a subject, anything. Cards are labelled Google News.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
    )
    for (topic in topics.filter { !it.local }) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = topic.label, color = textColor, fontSize = 16.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { onRemove(topic) }) {
                Text(text = "Remove", color = textColor)
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = topicDraft,
            onValueChange = { topicDraft = it },
            label = { Text("Topic") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        TextButton(onClick = {
            if (onAdd(topicDraft, false)) topicDraft = ""
        }) {
            Text(text = "Follow", color = textColor)
        }
    }
    OttoFeedSuggestionRows(topicDraft, textColor, mutedColor, ::ottoFeedTopicSuggestions) {
        topicDraft = it
    }
    Spacer(modifier = Modifier.height(12.dp))
    Text(
        text = "Local news",
        color = textColor,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "Your town, typed by you. Otto never asks where you are.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
    )
    for (topic in topics.filter { it.local }) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = topic.label, color = textColor, fontSize = 16.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { onRemove(topic) }) {
                Text(text = "Remove", color = textColor)
            }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = townDraft,
            onValueChange = { townDraft = it },
            label = { Text("Town") },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        TextButton(onClick = {
            if (onAdd(townDraft, true)) townDraft = ""
        }) {
            Text(text = "Add", color = textColor)
        }
    }
    OttoFeedSuggestionRows(townDraft, textColor, mutedColor, ::ottoFeedCitySuggestions) {
        townDraft = it.substringBefore(",")
    }
}

/**
 * P136: weather and calendar mini cards. Weather data always comes
 * from NWS and Open-Meteo; the tap opens Frontglass or Aura when
 * installed, or another app the user picks here. Calendar asks for
 * permission only when switched on.
 */
@Composable
private fun OttoFeedMiniCardsSection(
    store: OttoFeedStore,
    textColor: Color,
    mutedColor: Color,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    var weatherOn by remember { mutableStateOf(store.weatherEnabled()) }
    var place by remember { mutableStateOf(store.weatherPlace()) }
    var weatherApp by remember { mutableStateOf(store.weatherApp()) }
    var appPickerOpen by remember { mutableStateOf(false) }
    var calendarOn by remember { mutableStateOf(store.calendarEnabled()) }
    // P138 F80: re-read enable state on resume; a retained
    // sheet composition must not show a stale toggle.
    val pickerActivity = context as? ComponentActivity
    DisposableEffect(pickerActivity) {
        if (pickerActivity == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    weatherOn = store.weatherEnabled()
                    calendarOn = store.calendarEnabled()
                    place = store.weatherPlace()
                }
            }
            pickerActivity.lifecycle.addObserver(observer)
            onDispose { pickerActivity.lifecycle.removeObserver(observer) }
        }
    }
    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        calendarOn = granted
        store.setCalendarEnabled(granted)
        onChanged()
    }
    Text(
        text = "Mini cards",
        color = textColor,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
    )
    OttoFeedSourceRow(
        name = "Weather",
        checked = weatherOn,
        textColor = textColor,
        onCheckedChange = { on ->
            weatherOn = on
            store.setWeatherEnabled(on)
            onChanged()
        },
    )
    if (weatherOn) {
        Text(
            text = "Data from the National Weather Service and Open-Meteo. Tap opens Frontglass or Aura if installed, or an app you choose.",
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
        OttoFeedSuggestionRows(place, textColor, mutedColor, ::ottoFeedCitySuggestions) {
            place = it
            store.setWeatherPlace(it)
            onChanged()
        }
        val defaultApp = ottoFeedWeatherApp(context, store)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { appPickerOpen = !appPickerOpen }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = "Opens", color = textColor, fontSize = 16.sp)
                Text(
                    text = when {
                        weatherApp.isNotEmpty() -> weatherApp
                        defaultApp == OTTO_FRONTGLASS_PACKAGE -> "Frontglass (installed)"
                        defaultApp == OTTO_AURA_PACKAGE -> "Aura Weather (installed)"
                        else -> "No weather app chosen"
                    },
                    color = mutedColor,
                    fontSize = 13.sp,
                )
            }
            Text(text = if (appPickerOpen) "‹" else "›", color = mutedColor, fontSize = 20.sp)
        }
        if (appPickerOpen) {
            val apps = ottoFeedWeatherApps(context)
            Column(modifier = Modifier.padding(start = 12.dp)) {
                TextButton(onClick = {
                    weatherApp = ""
                    store.setWeatherApp("")
                    appPickerOpen = false
                    onChanged()
                }) {
                    Text(text = "Automatic (Frontglass or Aura)", color = textColor)
                }
                for ((pkg, label) in apps) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                weatherApp = pkg
                                store.setWeatherApp(pkg)
                                appPickerOpen = false
                                onChanged()
                            }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(text = label, color = textColor, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        if (weatherApp == pkg) {
                            Text(text = "Chosen", color = mutedColor, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
    OttoFeedSourceRow(
        name = "Calendar — next event",
        checked = calendarOn,
        textColor = textColor,
        onCheckedChange = { on ->
            if (!on) {
                calendarOn = false
                store.setCalendarEnabled(false)
                onChanged()
            } else if (
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_CALENDAR,
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                calendarOn = true
                store.setCalendarEnabled(true)
                onChanged()
            } else {
                // Permission is asked here and only here: the
                // moment the user switches the card on.
                calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
            }
        },
    )
    Text(
        text = "Your next event in the mini row. Asked for calendar permission only when you switch this on; events never leave the phone.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(bottom = 8.dp),
    )
    OttoFeedExtraMinisSection(
        store = store,
        textColor = textColor,
        mutedColor = mutedColor,
        onChanged = onChanged,
    )
}

/** P137: suggestion rows under a typing field. */
@Composable
private fun OttoFeedSuggestionRows(
    draft: String,
    textColor: Color,
    mutedColor: Color,
    fetch: (String) -> List<String>,
    onPick: (String) -> Unit,
) {
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    // P138 F80: suggestions dismiss after selection and stay
    // gone until the user types something different.
    var pickedSuggestion by remember { mutableStateOf("") }
    val dismissed = pickedSuggestion.isNotEmpty() &&
        (draft == pickedSuggestion || pickedSuggestion.startsWith(draft + ","))
    LaunchedEffect(draft) {
        if (draft.trim().length < 2 || dismissed) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        delay(300)
        suggestions = withContext(Dispatchers.IO) { fetch(draft) }
    }
    for (suggestion in if (dismissed) emptyList() else suggestions) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    pickedSuggestion = suggestion
                    suggestions = emptyList()
                    onPick(suggestion)
                }
                .padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = suggestion, color = textColor, fontSize = 14.sp)
        }
    }
}
