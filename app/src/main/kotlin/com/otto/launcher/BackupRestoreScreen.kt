package com.otto.launcher

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.launch

/** The widget host id (§1.1B) — the same host id as HomeScreen.kt (the
 * ids this host allocates are the ids HomeScreen's host renders). */
private const val WIDGET_HOST_ID = 1001

/**
 * The Backup & restore page (P121, D48, §6): a "Back up" action row,
 * a "Restore" action row, a status line (idle / working / done /
 * refusal message), and the privacy note (§6.3). Renders inside the
 * existing `SettingsCard` in the new category page.
 *
 * The screen owns the two SAF launchers and the widget host for the
 * clock inline bind (§4.4): the clock slot has no placeholder to tap,
 * so its bind is attempted inline during the restore. This host never
 * creates views — it only allocates / binds / deletes ids — so there
 * is no `startListening()` call. On bind success the fresh id is
 * written via `ClockWidgetStore.setWidgetId` and `onRestored()` is
 * called; on cancel/deny the id is deleted, the store is left at
 * NONE, and `onRestored()` is called anyway (the clock shows).
 */
@Composable
fun BackupRestoreContent(
    textColor: Color,
    mutedColor: Color,
    hazeState: HazeState,
    isDark: Boolean,
    onRestored: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val widgetManager = remember { AppWidgetManager.getInstance(context) }
    val widgetHost = remember { AppWidgetHost(context, WIDGET_HOST_ID) }
    val clockWidgetStore = remember { ClockWidgetStore(context) }
    var status by remember { mutableStateOf<String?>(null) }
    var pendingClockId by remember { mutableStateOf<Int?>(null) }
    var pendingClockInfo by remember { mutableStateOf<AppWidgetProviderInfo?>(null) }

    // The clock configure launcher — declared first, so the bind
    // handler below can launch it (a local val must be declared
    // before its use). Its result finishes the clock bind: RESULT_OK
    // writes the fresh id, anything else deletes it.
    val clockConfigureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val id = pendingClockId
        pendingClockId = null
        pendingClockInfo = null
        if (result.resultCode == Activity.RESULT_OK && id != null) {
            clockWidgetStore.setWidgetId(id)
            status = "Restore complete."
            onRestored()
        } else if (id != null) {
            widgetHost.deleteAppWidgetId(id)
            clockWidgetStore.clear()
            status = "Restore complete."
            onRestored()
        }
    }

    // After a clock bind succeeds: open the provider's configure
    // activity when it has one, else write the fresh id at once.
    // (The backup screen's OWN configure handling — HomeScreen's
    // maybeConfigureWidget is a local fun there, not callable here.)
    fun onClockBindGranted(id: Int) {
        val info = widgetManager.getAppWidgetInfo(id)
        if (info != null && info.configure != null) {
            pendingClockInfo = info
            clockConfigureLauncher.launch(
                Intent(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE).apply {
                    component = info.configure
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                },
            )
        } else if (info != null) {
            pendingClockId = null
            pendingClockInfo = null
            clockWidgetStore.setWidgetId(id)
            status = "Restore complete."
            onRestored()
        } else {
            pendingClockId = null
            pendingClockInfo = null
            widgetHost.deleteAppWidgetId(id)
            clockWidgetStore.clear()
            status = "Restore complete."
            onRestored()
        }
    }

    // The clock bind launcher (the system dialog — the first-time
    // bind per provider). RESULT_OK runs the granted path above;
    // anything else deletes the id and the clock shows.
    val clockBindLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val id = pendingClockId
        if (result.resultCode == Activity.RESULT_OK && id != null) {
            onClockBindGranted(id)
        } else if (id != null) {
            pendingClockId = null
            pendingClockInfo = null
            widgetHost.deleteAppWidgetId(id)
            clockWidgetStore.clear()
            status = "Restore complete."
            onRestored()
        }
    }

    // Bind the restored clock widget inline (§4.4): direct bind when
    // allowed, else the system bind dialog.
    fun startClockBind(provider: ComponentName) {
        val id = widgetHost.allocateAppWidgetId()
        pendingClockId = id
        if (widgetManager.bindAppWidgetIdIfAllowed(id, provider)) {
            onClockBindGranted(id)
        } else {
            clockBindLauncher.launch(
                Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider)
                },
            )
        }
    }

    // The backup launcher: create the ZIP in cacheDir, copy it to the
    // SAF URI with streams, then delete the temp file.
    val backupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        status = "Backing up…"
        scope.launch {
            val tmp = createBackup(context)
            if (tmp == null) {
                status = "Couldn't create the backup file."
            } else {
                val copied = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        tmp.inputStream().use { input -> input.copyTo(out) }
                    } ?: error("no output stream")
                }.isSuccess
                tmp.delete()
                status = if (copied) "Backup saved."
                else "Couldn't create the backup file."
            }
        }
    }

    // The restore launcher: validate + write, then the clock inline
    // bind when the backup had a clock widget, else finish at once.
    // A refusal message is shown as the status — the live home is
    // untouched.
    val restoreLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val uri = result.data?.data ?: return@rememberLauncherForActivityResult
        status = "Restoring…"
        scope.launch {
            val refusal = restoreBackup(context, uri)
            if (refusal != null) {
                status = refusal
            } else {
                val providerString = readClockProviderFromBackup(context, uri)
                val provider = providerString?.let {
                    ComponentName.unflattenFromString(it)
                }
                if (provider == null) {
                    status = "Restore complete."
                    onRestored()
                } else {
                    startClockBind(provider)
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    backupLauncher.launch(
                        backupCreateIntent(suggestedBackupName(System.currentTimeMillis())),
                    )
                }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Back up",
                    color = textColor,
                    fontSize = 16.sp,
                )
                Text(
                    text = "Save your home to a single file.",
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { restoreLauncher.launch(restoreOpenIntent()) }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Restore",
                    color = textColor,
                    fontSize = 16.sp,
                )
                Text(
                    text = "Restore your home from a backup file.",
                    color = mutedColor,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        status?.let {
            Text(
                text = it,
                color = textColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Text(
            text = "This file holds personal data — your apps, labels and photos. Do not share it publicly.",
            color = mutedColor,
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}
