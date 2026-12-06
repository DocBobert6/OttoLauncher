package com.otto.launcher

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState

/**
 * Otto's own widget picker (D111, P5.19). Replaces the system
 * ACTION_APPWIDGET_PICK picker: the list shows APPS, tap one and it
 * expands downward to that app's widgets, each with a preview where
 * the provider supplies one (previewImage on API 31+, else label +
 * size), so the list never turns into a wall of widgets. Tapping a
 * widget runs the existing bind-and-place chain (the caller allocates
 * the id and binds — the one unavoidable system dialog is the
 * first-time ACTION_APPWIDGET_BIND confirmation per provider).
 *
 * P5.19 (D131): [maxWidthDp]/[maxHeightDp] filter the list to
 * widgets whose minimum size fits the clock slot — groups with no
 * fitting widget are hidden, and an empty result says so instead of
 * showing a dead list.
 */

private data class WidgetGroup(
    val packageName: String,
    val label: String,
    val widgets: List<AppWidgetProviderInfo>,
)

private fun drawableToBitmap(drawable: Drawable): Bitmap {
    val w = drawable.intrinsicWidth.coerceAtLeast(1)
    val h = drawable.intrinsicHeight.coerceAtLeast(1)
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawable.setBounds(0, 0, w, h)
    drawable.draw(canvas)
    return bitmap
}

@Composable
fun WidgetPickerSheet(
    widgetManager: AppWidgetManager,
    hazeState: HazeState,
    isDark: Boolean,
    screenHeight: Dp,
    fontFamily: FontFamily,
    title: String,
    maxWidthDp: Int? = null,
    maxHeightDp: Int? = null,
    onPick: (AppWidgetProviderInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val textColor = sheetTextColor(isDark)
    val mutedColor = sheetMutedColor(isDark)
    // Providers, grouped by app. The fit filter (D131) applies to
    // the widget's MINIMUM size: a widget fits the slot when its
    // minWidth/minHeight both fit inside it.
    val groups = remember(widgetManager, maxWidthDp, maxHeightDp) {
        val pm = context.packageManager
        widgetManager.installedProviders
            .filter { provider ->
                (maxWidthDp == null || provider.minWidth <= maxWidthDp) &&
                    (maxHeightDp == null || provider.minHeight <= maxHeightDp)
            }
            .groupBy { it.provider.packageName }
            .map { (pkg, providers) ->
                val label = runCatching {
                    pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
                }.getOrNull() ?: pkg
                WidgetGroup(pkg, label, providers.sortedBy { it.loadLabel(pm).toString() })
            }
            .sortedBy { it.label.lowercase() }
    }
    var expandedPackage by remember { mutableStateOf<String?>(null) }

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
                fontFamily = fontFamily,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = if (maxWidthDp != null) {
                    "Only widgets that fit the clock are shown."
                } else {
                    "Tap an app to see its widgets."
                },
                fontSize = 13.sp,
                color = mutedColor,
                fontFamily = fontFamily,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            if (groups.isEmpty()) {
                Text(
                    text = if (maxWidthDp != null) {
                        "No widgets fit the clock."
                    } else {
                        "No widgets installed."
                    },
                    color = mutedColor,
                    fontSize = 14.sp,
                    fontFamily = fontFamily,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = screenHeight * 0.6f),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(groups, key = { it.packageName }) { group ->
                        val expanded = expandedPackage == group.packageName
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    expandedPackage =
                                        if (expanded) null else group.packageName
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = group.label,
                                color = textColor,
                                fontSize = 16.sp,
                                fontFamily = fontFamily,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (group.widgets.size == 1) "1 widget"
                                else "${group.widgets.size} widgets",
                                color = mutedColor,
                                fontSize = 13.sp,
                                fontFamily = fontFamily,
                            )
                            Text(
                                text = if (expanded) "▾" else "▸",
                                color = mutedColor,
                                fontSize = 16.sp,
                                fontFamily = fontFamily,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                        if (expanded) {
                            for (provider in group.widgets) {
                                WidgetPickerRow(
                                    provider = provider,
                                    context = context,
                                    densityDpi = (density.density * 160f).toInt(),
                                    textColor = textColor,
                                    mutedColor = mutedColor,
                                    fontFamily = fontFamily,
                                    onClick = {
                                        onDismiss()
                                        onPick(provider)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetPickerRow(
    provider: AppWidgetProviderInfo,
    context: Context,
    densityDpi: Int,
    textColor: androidx.compose.ui.graphics.Color,
    mutedColor: androidx.compose.ui.graphics.Color,
    fontFamily: FontFamily,
    onClick: () -> Unit,
) {
    val label = remember(provider) {
        provider.loadLabel(context.packageManager).toString()
    }
    // Preview where the provider supplies one (API 31+); label +
    // size where not — never a blank row.
    val preview = remember(provider) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                provider.loadPreviewImage(context, densityDpi)?.let { drawableToBitmap(it) }
            }.getOrNull()
        } else {
            null
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (preview != null) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier
                    .size(width = 96.dp, height = 64.dp)
                    .padding(end = 12.dp),
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                color = textColor,
                fontSize = 15.sp,
                fontFamily = fontFamily,
            )
            Text(
                text = "${provider.minWidth} × ${provider.minHeight} dp",
                color = mutedColor,
                fontSize = 12.sp,
                fontFamily = fontFamily,
            )
        }
    }
}
