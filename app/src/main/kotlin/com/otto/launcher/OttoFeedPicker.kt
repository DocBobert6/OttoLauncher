package com.otto.launcher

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
import kotlinx.coroutines.Dispatchers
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
    Text(
        text = "Favourite teams",
        color = textColor,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
    )
    Text(
        text = "One team per league. Its next, live or final game shows at the top of the feed.",
        color = mutedColor,
        fontSize = 13.sp,
        modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
    )
    for (league in OTTO_LEAGUES) {
        OttoFeedLeaguePicker(
            league = league,
            favourite = favourites.firstOrNull { it.league == league.id },
            textColor = textColor,
            mutedColor = mutedColor,
            onPick = { team ->
                store.setFavourite(
                    OttoFavouriteTeam(league.id, league.label, team.id, team.name),
                )
                favourites = store.favourites()
                onChanged()
            },
            onClear = {
                store.removeFavourite(league.id)
                favourites = store.favourites()
                onChanged()
            },
        )
    }
}

@Composable
private fun OttoFeedSourceRow(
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
    favourite: OttoFavouriteTeam?,
    textColor: Color,
    mutedColor: Color,
    onPick: (OttoTeam) -> Unit,
    onClear: () -> Unit,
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
                text = favourite?.teamName ?: "No team chosen",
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
                if (favourite != null) {
                    TextButton(onClick = onClear) {
                        Text(text = "Remove ${favourite.teamName}", color = textColor)
                    }
                }
                for (team in loaded) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onPick(team)
                                expanded = false
                            }
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = team.name,
                            color = textColor,
                            fontSize = 15.sp,
                            modifier = Modifier.weight(1f),
                        )
                        if (favourite?.teamId == team.id) {
                            Text(text = "Chosen", color = mutedColor, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}
