package com.otto.launcher

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState

/**
 * The icon-pack picker (P4.2, D29/D31): one bottom sheet for choosing
 * which pack a slot uses. The options differ by slot — the default
 * pack offers "System icons" plus the installed packs; a per-surface
 * slot offers "Use default pack" first, then "System icons", then the
 * packs. The caller builds the options (see SettingsScreen) and
 * interprets the picked value: null clears the slot (default pack =
 * System icons, per-surface = Use default pack), "system" is the
 * per-surface System-icons sentinel, anything else is a pack's
 * package name.
 *
 * P4.8 (D92): the sheet is a FrostedSheet now — it opens from
 * Settings, so it gets the same frosted treatment as the rest of
 * the redesign.
 */
@Composable
fun IconPackPickerSheet(
    title: String,
    options: List<PackChoice>,
    current: String?,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    FrostedSheet(
        hazeState = hazeState,
        isDark = isDark,
        screenHeight = screenHeight,
        onDismiss = onDismiss,
        fullBleed = true,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            Text(
                text = title,
                color = textColor,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            for (option in options) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPick(option.value) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = option.value == current,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(
                            selectedColor = textColor,
                            unselectedColor = mutedColor,
                        ),
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column {
                        Text(
                            text = option.label,
                            color = textColor,
                            fontSize = 15.sp,
                        )
                        if (option.sublabel != null) {
                            Text(
                                text = option.sublabel,
                                fontSize = 13.sp,
                                color = mutedColor,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One option in the pack picker: the slot value it writes, or null to clear it. */
data class PackChoice(
    val value: String?,
    val label: String,
    val sublabel: String? = null,
)
