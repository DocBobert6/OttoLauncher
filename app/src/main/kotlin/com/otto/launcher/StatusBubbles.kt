package com.otto.launcher

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.PhoneStateListener
import android.telephony.ServiceState
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import android.util.Log
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.core.content.ContextCompat
import dev.chrisbanes.haze.HazeState

/**
 * Immersive status bubbles (P5.21, D138): when the status bar is
 * hidden the battery and signal still need somewhere to live.
 * The battery sits just above the clock's top-left (start 18dp,
 * top 26dp); the signal + Wi-Fi group sits DIRECTLY just above
 * the unmoved rail, 8 dp narrower than the rail (4dp each side
 * when centred on it), with an 8 dp gap above it (P5.24, D138
 * REFINED 3 — Robert 2026-12-05: the P5.23 group was slightly
 * WIDER than the rail, touched the right edge and went too far
 * left; it is slightly THINNER than the rail now, centred on the
 * strip, never touching either edge).
 *
 * P5.25 (D138 REFINED 4, Robert 2026-12-05): the group's OUTER
 * pill corners match the RAIL STRIP's radius (the strip's
 * mock-22 radius in Rail.kt, ~26dp on device), threaded in through RailStripBounds
 * — NOT the clock's 12dp, NOT the tile's mock-14. HONEST
 * GEOMETRY: the group is 26dp tall, so a 26dp radius renders as
 * a 13dp semicircle (the pill's maximum) — the closest a pill of
 * this height can come to the rail's roundness. The INNER chips
 * take ONE consistent radius relating to the outer pill: 10dp,
 * the full semicircle their 20dp height allows. The BATTERY
 * bubble's corners STAY matching the clock (12dp) — it sits by
 * the clock, not the rail. The group width is still the measured
 * strip width minus 8dp, centred on the strip (the measured path
 * via RailStripBounds is live — HomeScreen wires onStripBounds
 * and passes railStripBounds here; verified P5.25, not assumed).
 * The floating rail and concave rail corners are NOT adopted.
 * The rail itself is untouched.
 *
 * The battery bubble stays top-left at its current size,
 * ICON-ONLY, no percentage. The network type (5G / 4G /
 * 3G / 2G) shows ONLY when NOT connected to Wi-Fi; on Wi-Fi
 * just the data signal bars + Wi-Fi icon show, no type text;
 * off Wi-Fi there is NO Wi-Fi icon at all (bars + type only).
 * The signal icon is 5 bars (the system's default count),
 * shrunk to fit the same bubble as the Wi-Fi. The mockup's
 * 80px rail/group width and 46px group height are illustration
 * CSS px in a 360px-wide phone drawing, NOT device dp — the
 * only explicit device measurement is the 8 dp gap; the group
 * width comes from the MEASURED rail strip, so it is the rail's
 * width minus 8dp on every phone.
 *
 * The battery colours are a STATUS convention, not an accent — a
 * low battery reads red and a healthy one green the way every
 * status bar does — so Otto's no-green UI rule does not apply here.
 */

/** The battery percentage at or below which the battery reads red. */
const val BATTERY_LOW_PCT = 30

// P118 (F64): the charging hold — how long a false charging read
// is held before it reaches the bubble (one full shimmer sweep).
private const val CHARGING_HOLD_MS = 1500L

/** The live status behind the bubbles. Levels are 0..4 for cellular
 * and 0..3 for Wi-Fi (WifiManager.calculateSignalLevel(rssi, 4));
 * a null level means the signal is unavailable — Wi-Fi off or
 * disconnected, or the phone permission missing / no service — and
 * the bubble shows all-faint instead of a level. The cellular icon
 * draws 5 bars (the system's default count) from the 0..4 level,
 * filled proportionally (level * 5 / 4). [networkType] is the data
 * network type ("5G", "4G", "3G", "2G") or null when unknown. */
data class StatusData(
    val batteryPct: Int,
    val powerSave: Boolean,
    val isCharging: Boolean,
    val wifiLevel: Int?,
    val cellLevel: Int?,
    val networkType: String?,
)

/** The battery colour rule: while charging cyan wins over
 * everything (P116 F62); otherwise power save reads orange
 * whatever the level; otherwise above the low threshold green,
 * at or below it red. */
private fun batteryColor(pct: Int, powerSave: Boolean, isCharging: Boolean): Color = when {
    isCharging -> Color(0xFF00BCD4)
    powerSave -> Color(0xFFFF9800)
    pct > BATTERY_LOW_PCT -> Color(0xFF4CAF50)
    else -> Color(0xFFF44336)
}

/** The sticky battery intent, read at once — no receiver wait for
 * the first frame. Falls back to 100% / not saving on any failure. */
private fun readBattery(context: Context): Triple<Int, Boolean, Boolean> = runCatching {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
    val pct = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 100
    val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL
    val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    Triple(pct, powerManager?.isPowerSaveMode == true, isCharging)
}.getOrDefault(Triple(100, false, false))

/** P116 (F62): the battery icon, extracted file-level (P115 dex
 * precedent). The fill colour comes from [batteryColor] — cyan wins
 * while charging. While charging a soft band of light sweeps LEFT
 * to RIGHT through the cyan fill (~4dp wide, ~1500ms per sweep,
 * clipped to the fill rect), animating only while charging.
 * Unplugged, the flat fill + status rule return exactly as today. */
@Composable
private fun BatteryIcon(batteryPct: Int, powerSave: Boolean, isCharging: Boolean, glyph: Color) {
    val fillColor = batteryColor(batteryPct, powerSave, isCharging)
    // Shimmer driver: a 16ms accumulator stepping t 0 -> 1 over
    // ~1500ms, restarting at the left — one-way travel only, never
    // a ping-pong (a 0 <-> 1 tween would slosh back).
    // Gated on isCharging: the loop is cancelled on unplug and
    // returns at once when false, so nothing animates on the flat
    // fill. LaunchedEffect + delay + mutableStateOf are the only
    // primitives used (all already imported, all proven in-tree).
    var shimmerT by remember { mutableStateOf(0f) }
    LaunchedEffect(isCharging) {
        if (!isCharging) return@LaunchedEffect
        while (true) {
            delay(16)
            shimmerT = (shimmerT + 16f / 1500f) % 1f
        }
    }
    Canvas(modifier = Modifier.size(24.dp, 12.dp)) {
        val bodyW = size.width - 3.dp.toPx()
        val bodyH = size.height
        val strokeW = 1.5.dp.toPx()
        val radius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        val innerPad = strokeW + 1.dp.toPx()
        val innerW = bodyW - innerPad * 2f
        val innerH = bodyH - innerPad * 2f
        val fillW = (innerW * batteryPct / 100f)
            .coerceIn(0f, innerW)
        // The fill first, so the outline draws over its edge.
        if (fillW > 0f) {
            drawRoundRect(
                color = fillColor,
                topLeft = Offset(innerPad, innerPad),
                size = Size(fillW, innerH),
                cornerRadius = CornerRadius(1.5.dp.toPx(), 1.5.dp.toPx()),
            )
            // F62 shimmer: a soft band of light travelling left to
            // right through the cyan fill, clipped to the fill rect
            // so it never shows over the empty part of the battery,
            // never past the outline, never near the nub.
            if (isCharging) {
                val bandW = 4.dp.toPx()
                val bandLeft = innerPad - bandW + (fillW + 2f * bandW) * shimmerT
                clipRect(left = innerPad, top = innerPad, right = innerPad + fillW, bottom = innerPad + innerH) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color.White.copy(alpha = 0.55f),
                                Color.Transparent,
                            ),
                            startX = bandLeft,
                            endX = bandLeft + bandW,
                        ),
                        topLeft = Offset(bandLeft, innerPad),
                        size = Size(bandW, innerH),
                    )
                }
            }
        }
        drawRoundRect(
            color = glyph,
            topLeft = Offset.Zero,
            size = Size(bodyW, bodyH),
            cornerRadius = radius,
            style = Stroke(width = strokeW),
        )
        // The nub, centred on the body's right edge.
        drawRoundRect(
            color = glyph,
            topLeft = Offset(bodyW + 0.5.dp.toPx(), bodyH * 0.32f),
            size = Size(2.dp.toPx(), bodyH * 0.36f),
            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
        )
    }
}

/** The Wi-Fi level, or null when Wi-Fi is off, disconnected, or the
 * reading is stale (rssi == -127 means no connection). */
private fun readWifiLevel(context: Context): Int? = runCatching {
    val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        ?: return@runCatching null
    if (!wifi.isWifiEnabled) return@runCatching null
    val rssi = wifi.connectionInfo?.rssi ?: return@runCatching null
    if (rssi == -127) return@runCatching null
    WifiManager.calculateSignalLevel(rssi, 4).coerceIn(0, 3)
}.getOrNull()

/** A one-shot cellular level, or null when the phone permission is
 * missing, there is no service, or anything throws. */
private fun readCellLevel(context: Context): Int? = runCatching {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) !=
        PackageManager.PERMISSION_GRANTED
    ) {
        return@runCatching null
    }
    val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        ?: return@runCatching null
    telephony.signalStrength?.level?.coerceIn(0, 4)
}.getOrNull()

/** The data network type ("5G", "4G", "3G", "2G"), or null when
 * the phone permission is missing, the type is unknown, or anything
 * throws. NR is 5G; LTE reads as 4G (there is no separate
 * LTE-Advanced constant — it reports as LTE); UMTS/HSPA/HSPAP
 * read as 3G. The display override wins when it names NR — on 5G
 * NSA dataNetworkType still reports LTE. */
private fun readNetworkType(context: Context, overrideNetworkType: Int?): String? = runCatching {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) !=
        PackageManager.PERMISSION_GRANTED
    ) {
        return@runCatching null
    }
    val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        ?: return@runCatching null
    // P120 (F67): the display override is what the status bar
    // shows — on 5G NSA dataNetworkType still reports LTE, so
    // the override wins when it names NR. NONE, the LTE
    // overrides and any unknown value fall through to
    // dataNetworkType below (never "no network").
    val overrideLabel = when (overrideNetworkType) {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE -> "5G"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> null
        else -> null
    }
    if (overrideLabel != null) return@runCatching overrideLabel
    when (telephony.dataNetworkType) {
        TelephonyManager.NETWORK_TYPE_NR -> "5G"
        TelephonyManager.NETWORK_TYPE_LTE -> "4G"
        TelephonyManager.NETWORK_TYPE_UMTS,
        TelephonyManager.NETWORK_TYPE_HSPA,
        TelephonyManager.NETWORK_TYPE_HSPAP -> "3G"
        TelephonyManager.NETWORK_TYPE_EDGE,
        TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
        else -> null
    }
}.getOrNull()

/** The pre-31 cellular listener. PhoneStateListener is deprecated
 * in API 31 — the whole fallback lives here so the one suppression
 * covers the constructor and the LISTEN_* constants. P118 (F63):
 * besides the signal level it also listens for service-state and
 * data-connection changes — a RAT change re-establishes the data
 * connection and changes service state, so both fire on a switch
 * — and every callback re-reads the level AND the network type
 * through [onCellRefresh], so the pill follows 4G <-> 5G
 * promptly instead of waiting for a remount. */
@Suppress("DEPRECATION")
private fun oldSignalListener(
    telephony: TelephonyManager?,
    onCellRefresh: () -> Unit,
): PhoneStateListener {
    val listener = object : PhoneStateListener() {
        override fun onSignalStrengthsChanged(signalStrength: SignalStrength?) {
            onCellRefresh()
        }

        override fun onServiceStateChanged(serviceState: ServiceState?) {
            onCellRefresh()
        }

        override fun onDataConnectionStateChanged(state: Int, networkType: Int) {
            onCellRefresh()
        }
    }
    runCatching {
        telephony?.listen(
            listener,
            PhoneStateListener.LISTEN_SIGNAL_STRENGTHS or
                PhoneStateListener.LISTEN_SERVICE_STATE or
                PhoneStateListener.LISTEN_DATA_CONNECTION_STATE,
        )
    }
    return listener
}

@Suppress("DEPRECATION")
private fun stopOldSignalListener(telephony: TelephonyManager?, listener: PhoneStateListener?) {
    runCatching { telephony?.listen(listener, PhoneStateListener.LISTEN_NONE) }
}

/**
 * P101 (D160): open a Settings page for a status bubble. Every
 * launch is guarded by resolveActivity — the first action that
 * resolves wins; when none resolves the Settings home page is
 * the fallback; when even that fails, nothing happens (never a
 * crash). No new permission.
 *
 * Battery: the brief's intended mapping (ACTION_BATTERY_USAGE on
 * API 34+, else ACTION_POWER_USAGE_SUMMARY) does NOT exist —
 * neither constant is in android.provider.Settings in SDK
 * android-36 (verified by javap against the android-36 jar).
 * The battery-usage page is opened by its intent action string
 * directly ("android.intent.action.POWER_USAGE_SUMMARY"), which
 * the Pixel Settings app resolves; the resolveActivity guard is
 * what makes the literal safe.
 */
private const val POWER_USAGE_SUMMARY_ACTION = "android.intent.action.POWER_USAGE_SUMMARY"

private fun openSettingsPage(context: Context, vararg actions: String) {
    val pm = context.packageManager
    for (action in actions) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent.resolveActivity(pm) != null) {
            runCatching { context.startActivity(intent) }.onFailure {
                Log.w("Otto", "Settings page did not open for $action: $it")
            }
            return
        }
    }
    val fallback = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (fallback.resolveActivity(pm) != null) {
        runCatching { context.startActivity(fallback) }.onFailure {
            Log.w("Otto", "Settings home did not open: $it")
        }
    }
}

/**
 * The live status, re-composed on every change. Registers one
 * receiver for the battery + power-save + Wi-Fi actions and a
 * cellular listener (TelephonyCallback on API 31+, the
 * PhoneStateListener fallback below it). Every read and every
 * registration is wrapped in runCatching — a missing service, a
 * SecurityException, or a null must never crash home.
 */
@Composable
fun rememberStatusData(context: Context): StatusData {
    var status by remember {
        mutableStateOf(StatusData(batteryPct = 100, powerSave = false, isCharging = false, wifiLevel = null, cellLevel = null, networkType = null))
    }
    // P118 (F64): the held charging state. A single transient
    // false read — a stale sticky intent, or a broadcast carrying
    // pre-plug-in extras while the framework is still negotiating
    // the charger (USB-PD takes ~1 s) — used to blank the cyan +
    // shimmer until the next broadcast. The held value goes true
    // the moment a refresh reads charging (rising edge immediate);
    // a false read while held schedules the clear after a grace,
    // and clears only if the raw read is still false when the
    // grace expires. Trade-off, stated: a genuine unplug now
    // returns to the flat fill up to 1500 ms late.
    var chargingHeld by remember { mutableStateOf(false) }
    var chargingRaw by remember { mutableStateOf(false) }
    // P120 (F67): the latest display override, stored when
    // onDisplayInfoChanged fires (there is no TelephonyManager
    // getter for it — the callback is the only delivery path).
    // Null until the first callback; refreshCell falls back to
    // dataNetworkType while it is null.
    var displayOverride by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(chargingRaw, chargingHeld) {
        if (!chargingRaw && chargingHeld) {
            delay(CHARGING_HOLD_MS)
            if (!chargingRaw) chargingHeld = false
        }
    }
    DisposableEffect(context) {
        val appContext = context.applicationContext
        fun refreshBattery() {
            val (pct, save, charging) = readBattery(appContext)
            chargingRaw = charging
            if (charging) chargingHeld = true
            status = status.copy(batteryPct = pct, powerSave = save, isCharging = charging)
        }
        fun refreshWifi() {
            status = status.copy(wifiLevel = readWifiLevel(appContext))
        }
        fun refreshCell() {
            status = status.copy(cellLevel = readCellLevel(appContext), networkType = readNetworkType(appContext, displayOverride))
        }
        // Immediate reads — the bubbles never show a stale first frame.
        refreshBattery()
        refreshWifi()
        refreshCell()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_BATTERY_CHANGED,
                    PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> refreshBattery()
                    WifiManager.RSSI_CHANGED_ACTION,
                    WifiManager.NETWORK_STATE_CHANGED_ACTION -> refreshWifi()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(WifiManager.RSSI_CHANGED_ACTION)
            addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
        }
        runCatching { appContext.registerReceiver(receiver, filter) }
        val telephony = runCatching {
            appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        }.getOrNull()
        var callback31: TelephonyCallback? = null
        var listenerOld: PhoneStateListener? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // P118 (F63): DisplayInfoListener fires when the
            // displayed network type changes (LTE -> NR and back —
            // the event the status-bar icon itself uses), and the
            // signal callback re-reads the type too, so the pill
            // follows 4G <-> 5G promptly. Both route through the
            // one refresh, which re-reads dataNetworkType through
            // the one mapping — no second mapping to drift.
            callback31 = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener,
                TelephonyCallback.DisplayInfoListener {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength) {
                    refreshCell()
                }

                override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                    displayOverride = telephonyDisplayInfo.overrideNetworkType
                    refreshCell()
                }
            }
            runCatching {
                telephony?.registerTelephonyCallback(appContext.mainExecutor, callback31)
            }
        } else {
            listenerOld = oldSignalListener(telephony) { refreshCell() }
        }
        onDispose {
            runCatching { appContext.unregisterReceiver(receiver) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    callback31?.let { telephony?.unregisterTelephonyCallback(it) }
                }
            } else {
                stopOldSignalListener(telephony, listenerOld)
            }
        }
    }
    // P118 (F64): the bubble sees the HELD charging value, not the
    // raw read — a transient false never reaches BatteryIcon.
    return status.copy(isCharging = chargingHeld)
}

/**
 * The two bubbles, in the home Box (BoxScope). The battery bubble
 * sits top-left, above the clock; the signal bubble sits directly
 * above the rail — 8 dp narrower than the rail, centred on it,
 * 8 dp above it (P5.24, D138 REFINED 3). The battery bubble is one frosted rounded
 * container holding a small Canvas battery icon; the signal bubble
 * is one frosted outer container holding two secondary frosted
 * rounded rectangles of EQUAL size — the cellular bars (5) and,
 * on Wi-Fi, the Wi-Fi arcs; off Wi-Fi the second chip holds the
 * network type instead, and there is no Wi-Fi icon at all. Icons
 * use the theme glyph colour; a null level draws all-faint.
 *
 * [visible] (P5.24, D147): when false the signal group and the
 * notification pill draw NOTHING — HomeScreen passes false
 * whenever a card or sheet covers them (any full-bleed sheet,
 * the drawer, Settings, the rename sheet), so no UI ever
 * overlaps them. P106 (F29): the BATTERY bubble is excepted —
 * it draws always, even when [visible] is false.
 *
 * Placement: [railStripBounds] is the rail strip's measured
 * bounds from Rail (root coordinates, px). The whole content sits
 * in a layout-neutral fillMaxSize Box whose onGloballyPositioned
 * gives the home Box's origin, so the strip bounds translate into
 * home coordinates; the group is placed by offset — left =
 * strip centre - groupWidth/2, clamped to the home Box, top =
 * the strip's top - 8dp - groupHeight (groupHeight measured by
 * onSizeChanged, 26dp estimated on the first frame). P5.27 (D150):
 * the group FOLLOWS the rail — when the rail autohides, the group
 * slides out with it (the same 90dp on the same 300ms tween),
 * and returns with it; when the rail is DISABLED, the group has
 * no anchor and shifts vertically to be centred on the right
 * edge. While the strip has not been measured yet (rail not
 * rendered), the group falls back to the P5.22 placement (TopEnd,
 * end 18dp, top 26dp). The rail itself is untouched — no layout
 * or spacing change.
 */
@Composable
fun BoxScope.StatusBubbles(
    hazeState: HazeState,
    isDark: Boolean,
    alpha: Float,
    railStripBounds: RailStripBounds? = null,
    visible: Boolean = true,
    // P5.27 (D150): the rail's autohide visibility (hides and
    // returns with the rail) and whether the rail is enabled at
    // all (D22 — when it is gone the group moves up next to the
    // battery, P5.30 D156, replacing the P5.29 centred placement).
    railVisible: Boolean = true,
    railEnabled: Boolean = true,
    // P101 (D159): the notification pill's data — the two packages
    // behind the two most recent notifications, the total unread
    // count, the apps (for their icons), and the tap (which opens
    // the shade). Hidden entirely while the total is zero.
    recentPackages: List<String> = emptyList(),
    totalNotifications: Int = 0,
    appsById: Map<String, DrawerApp> = emptyMap(),
    onNotificationPillClick: () -> Unit = {},
    // P109 (F45): the pill's rail-off driver — the clock's own
    // clockExpandFrac from HomeScreen (0 rail-on, 1 rail-off, on
    // the shared 300ms tween), so the pill, the clock and the
    // canvas all move on the ONE tween. Defaults keep the rail-on
    // composition if a caller does not pass it.
    // P112 (F54): the dropped-clock top and the cutout floor are
    // gone from this call — the rail-off pill is top-right, level
    // with the battery and the signal group (26.dp top, 18.dp
    // from the right edge), anchored to the literals the row
    // already shares, never to a derived clock top again.
    railExpandFrac: Float = 0f,
    // P111 (F53): reports the signal group + pill's measured union
    // (root space; battery excluded — it never hides), so HomeScreen
    // can hide the rail-off bubbles only when a popup actually
    // covers them.
    onBubblesBounds: (IntRect) -> Unit = {},
) {
    // P106 (F29): the battery bubble NEVER hides — its own
    // dependencies are hoisted above the early return and it is
    // drawn before the return (below), so it stays on screen
    // whenever a popup or sheet covers the signal group and the
    // notification pill (F21). The battery sits by the clock,
    // not the rail — it has no reason to hide with the group.
    // Only the battery's own dependencies live up here;
    // everything the group and pill need stays below the return.
    val context = LocalContext.current
    val status = rememberStatusData(context)
    // P5.25 (D98): the containers take the resolved kit fill
    // (seed-tinted in Material You, today's constants in
    // Neutral); the borders stay the neutral kit constants. The
    // battery icon's fill is a status colour and is NEVER tinted
    // (D138) — only its container comes from the kit.
    val fill = LocalOttoKit.current.fill
    val border = if (isDark) Frost.DarkBorder else Frost.LightBorder
    val glyph = if (isDark) Frost.DarkGlyph else Frost.LightGlyph
    val density = LocalDensity.current
    // P5.30 (D156): the battery bubble's corners match the clock
    // (12dp) — it sits by the clock, not the rail.
    val batteryShape = RoundedCornerShape(12.dp)
    // P5.30 (D156): the battery bubble's measured width, for the
    // rail-off top placement — the signal group sits immediately
    // to the battery's right (start 18dp + battery width + 8dp
    // gap, top 26dp, the same row as the battery, above the
    // clock). 46dp until measured (24dp canvas + 20dp horizontal
    // padding + 2dp border — the battery bubble's exact width, so
    // the first frame is already correct).
    var batteryWidthPx by remember { mutableStateOf<Int?>(null) }
    // P111 (F53): the measured bounds of the signal group and the
    // notification pill (root space), for the cover test. Declared
    // above the early return so they survive a hide — the last
    // bounds must persist while hidden, exactly as railStripBounds
    // persists.
    var groupBounds by remember { mutableStateOf<IntRect?>(null) }
    var pillBounds by remember { mutableStateOf<IntRect?>(null) }
    // P101 (D159): the recent apps' icons — the drawer's icon when
    // the package is a launchable app, else the system's icon for
    // the package; never blank (the Notifications glyph when even
    // that fails). Computed unconditionally (remember cannot live
    // inside the pill's total > 0 branch below).
    val recentIcons: List<ImageBitmap?> = remember(recentPackages, appsById) {
        recentPackages.map { pkg ->
            appsById.entries.firstOrNull { it.key.substringBefore('/') == pkg }?.value?.icon
                ?: runCatching { context.packageManager.getApplicationIcon(pkg).toImageBitmap(64) }.getOrNull()
        }
    }
    // P5.27 (D150): the group follows the rail's autohide — the
    // same 90dp slide on the same 300ms tween the rail uses
    // (Rail.kt), so it hides and returns with the rail. The battery
    // bubble stays (it sits by the clock, not the rail).
    // P5.28 (D150, item 2 — Robert's P5.27 re-test: "It autohides.
    // Doesn't show at all when rail is turned off entirely tho"):
    // when the rail is DISABLED the Rail composable leaves
    // composition, so onVisibilityChange never fires again and
    // railAutohideVisible freezes at its last value (false when
    // the rail was autohidden when disabled) — the old target
    // slid the group 90dp off-screen and it stayed there. The
    // slide now also stays home when the rail is disabled
    // (!railEnabled), so the top placement (D156) shows.
    val groupSlideX by animateDpAsState(
        targetValue = if (!railEnabled || railVisible) 0.dp else 90.dp,
        animationSpec = tween(durationMillis = 300),
        label = "groupSlide",
    )
    // P114 (F60): whether the group belongs at the top row — rail
    // disabled (D156) OR autohidden (this build extends D156 to hide
    // mode). Rail-on is the only state that keeps it above the rail.
    val groupShouldBeAtTop = !railEnabled || !railVisible
    // P114 (F60): the CURRENT placement. Flips one beat after the
    // outgoing slide lands (see the effect below), so the group never
    // teleports while on screen. While placedAtTop the X slide is not
    // applied (below) — it sits parked at 90dp, ready for the return.
    var placedAtTop by remember { mutableStateOf(false) }
    // P114 (F60): phase 2 — the drop-in from above. Parked above the
    // screen top while the group is in the rail placement (top 26dp +
    // height 26dp = 52dp to clear the screen; -56dp for 4dp margin),
    // 0dp once placed at the top. 300ms tween, the shared rhythm.
    val groupDropY by animateDpAsState(
        targetValue = if (placedAtTop && groupShouldBeAtTop) 0.dp else -56.dp,
        animationSpec = tween(durationMillis = 300),
        label = "groupDrop",
    )
    // P114 (F60): the sequencer — one beat (300ms) per phase, both
    // directions. Hide: groupSlideX runs 0->90 (phase 1); after the
    // beat, placedAtTop flips while the group is off-screen and
    // groupDropY runs -56->0 (phase 2, in from above). Return:
    // groupDropY runs 0->-56 (phase 1, up and out); after the beat,
    // placedAtTop flips back and groupSlideX runs 90->0 (phase 2, in
    // from the right with the rail). The delay cancels if the rail
    // flips back mid-beat, so no wrong flip. Both phases are 300ms
    // tweens on the shared rhythm — the group takes two beats because
    // it relocates across the screen; the pill, clock and canvas still
    // move on the one tween.
    LaunchedEffect(groupShouldBeAtTop) {
        delay(300)
        placedAtTop = groupShouldBeAtTop
    }
    // P5.25 (D138 REFINED 4): the group's OUTER pill corners
    // match the RAIL STRIP's radius, threaded in through
    // RailStripBounds (never hardcoded here) — ~26dp on device.
    // HONEST GEOMETRY: the group is 26dp tall, so a 26dp radius
    // renders as a 13dp semicircle (the pill's maximum) — the
    // closest a pill of this height can come to the rail's
    // roundness. Not a 26dp rendered radius; do not claim one.
    // The INNER chips take ONE consistent radius relating to the
    // outer pill: 10dp — the full semicircle their 20dp height
    // allows, the same maximum-roundness relation the outer pill
    // has to its height (26dp pill -> 13dp rendered semicircle).
    // The BATTERY bubble's corners STAY matching the clock
    // (12dp) — it sits by the clock, not the rail. Until the
    // strip is measured (first frame only) the group falls back
    // to the clock's 12dp, as before.
    // P5.30 (D156): when the rail is off the group's bubble
    // matches the clock and battery bubble (12dp) instead of the
    // rail strip's radius — the battery shape is named first so
    // the outer shape can take it. (When the rail is off
    // railStripBounds is null, so the fallback was already 12dp —
    // this makes the match explicit and robust, not an accident
    // of the null.)
    val stripRadius = railStripBounds?.stripCornerRadius ?: 12.dp
    val outerShape = if (!railEnabled || placedAtTop) batteryShape else RoundedCornerShape(stripRadius)
    val innerShape = RoundedCornerShape(10.dp)
    // The home Box's origin + size (root coordinates), for
    // translating the strip bounds into home coordinates.
    var homeOrigin by remember { mutableStateOf(Offset.Zero) }
    var homeSize by remember { mutableStateOf(IntSize.Zero) }
    // The group's measured height, for the top offset — 26dp
    // (3dp + 20dp chip + 3dp) estimated on the first frame.
    var groupHeightPx by remember { mutableStateOf<Int?>(null) }
    // P5.24 (D138 REFINED 3): the group is 8dp NARROWER than the
    // rail — the MEASURED strip width minus 8dp (4dp each side
    // when centred), 72dp (80dp - 8dp) until it is measured. The
    // P5.23 group was exactly the rail's width and touched the
    // right edge of the screen.
    val groupWidth = railStripBounds?.let { with(density) { it.widthPx.toDp() } - 8.dp } ?: 72.dp
    // P5.30 (D156): the battery bubble's measured width, for the
    // rail-off top placement — the signal group sits immediately
    // to the battery's right (start 18dp + battery width + 8dp
    // gap, top 26dp, the same row as the battery, above the
    // clock). 46dp until measured (24dp canvas + 20dp horizontal
    // padding + 2dp border — the battery bubble's exact width, so
    // the first frame is already correct).
    val batteryWidthDp = batteryWidthPx?.let { with(density) { it.toDp() } } ?: 46.dp
    val railOffStart = 18.dp + batteryWidthDp + 8.dp
    // The group's offset in home coordinates, when the strip has
    // been measured; null until then (the fallback placement below).
    val groupOffset: IntOffset? = railStripBounds?.let { bounds ->
        val gapPx = with(density) { 8.dp.roundToPx() }
        val heightPx = groupHeightPx ?: with(density) { 26.dp.roundToPx() }
        val widthPx = with(density) { groupWidth.roundToPx() }
        val rightInHome = (bounds.rightX - homeOrigin.x).coerceAtLeast(0f)
        val topInHome = (bounds.topY - homeOrigin.y).coerceAtLeast(0f)
        // P5.24: CENTRED on the strip (not right-aligned) — the
        // strip centre minus half the group width, clamped to the
        // home Box. The P5.23 right alignment pushed the group
        // against the screen's right edge and too far left.
        val centreInHome = rightInHome - bounds.widthPx / 2f
        val left = (centreInHome - widthPx / 2f).coerceIn(
            0f,
            (homeSize.width - widthPx).coerceAtLeast(0).toFloat(),
        )
        val top = (topInHome - gapPx - heightPx).coerceAtLeast(0f)
        IntOffset(left.roundToInt(), top.roundToInt())
    }
    // P109 (F45): the notification pill's two anchors, for the lerp
    // below. Rail-ON anchor: 8 dp below the strip's BOTTOM edge, the
    // same width as the signal group (rail width - 8 dp), centred on
    // the strip — but centred on the strip's UNSLID centre (home
    // right edge minus half the strip width), NOT the live
    // rightInHome: the rail's autohide slide is horizontal, so the
    // live right edge slides off-screen with it and would drag the
    // lerp's start point off-screen mid-transition. The top is the
    // live strip bottom (the slide never moves it vertically). Null
    // until the strip is measured — the fallback anchor below covers
    // the rail-disabled case (no strip at all) and the first frame.
    val pillRailOnOffset: IntOffset? = railStripBounds?.let { bounds ->
        val gapPx = with(density) { 8.dp.roundToPx() }
        val widthPx = with(density) { groupWidth.roundToPx() }
        val bottomInHome = (bounds.topY + bounds.heightPx - homeOrigin.y).coerceAtLeast(0f)
        val centreInHome = homeSize.width - bounds.widthPx / 2f
        val left = (centreInHome - widthPx / 2f).coerceIn(
            0f,
            (homeSize.width - widthPx).coerceAtLeast(0).toFloat(),
        )
        val top = bottomInHome + gapPx
        IntOffset(left.roundToInt(), top.roundToInt())
    }
    // P112 (F54): the rail-off anchor — top-right corner, level
    // with the battery and the signal group: the SAME top edge,
    // 26.dp, the literal both neighbours already use (battery
    // .padding(start = 18.dp, top = 26.dp) above; group rail-off
    // .padding(start = railOffStart, top = 26.dp) below), and the
    // same 26.dp height, so same top edge means one true row.
    // Right edge 18.dp from the screen edge, symmetric with the
    // battery's 18.dp start. The centred-above-clock anchor is
    // gone (P109 F45 / P110 F49 / P111 F52): it anchored the pill
    // to a derived clock top that is only true at rest, and every
    // rail-off transition dragged the pill through the clock (the
    // mid-lerp straddle in Robert's 17:16:59 screenshot — the
    // pill at clockExpandFrac ~0.97-0.99, the last ~10 ms of the
    // shared 300 ms tween). The new lerp path (rail-on below the
    // rail to top-right) never crosses the clock. The cutout floor
    // dies with the centred anchor — the cutout is centred, the
    // pill's span (rightmost groupWidth, ending 18.dp from the
    // right edge) never overlaps it, the same horizontal-clearance
    // argument that already covers the battery and the signal
    // group at top 26.dp. The battery and the signal group stay
    // where they are — this anchor moves ONLY the pill.
    val pillRailOffOffset = run {
        val widthPx = with(density) { groupWidth.roundToPx() }
        val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)
        val top = with(density) { 26.dp.roundToPx() }
        IntOffset(left, top)
    }
    // P109 (F45): the rail-on fallback anchor — the old unmeasured
    // fallback (top-right, end 18dp, top 60dp), used when the strip
    // has not been measured yet (first frame) or the rail is
    // disabled (no strip at all). The lerp starts here and glides
    // to the top-right anchor as the rail goes.
    val pillRailOnFallback = run {
        val widthPx = with(density) { groupWidth.roundToPx() }
        val left = (homeSize.width - with(density) { 18.dp.roundToPx() } - widthPx).coerceAtLeast(0)
        val top = with(density) { 60.dp.roundToPx() }
        IntOffset(left, top)
    }
    // P109 (F45): the pill rides the shared tween — its offset lerps
    // between the rail-on anchor (below the rail, or the fallback)
    // and the rail-off anchor (top-right, level with the battery
    // and the signal group) on railExpandFrac, the clock's own
    // tween fraction.
    // No second animation, no two-phase slide (F14 is superseded):
    // the pill, the clock and the canvas all move on the one 300ms
    // tween and arrive together; the return is the same lerp run
    // backwards. Autohide behaves the same as rail-off — the driver
    // (railExpanded) covers both.
    // P114 (F60): the GROUP is the documented exception to the rule
    // above — it relocates across the screen in hide mode, so it
    // takes two 300ms beats (slide out right, then drop in from
    // above; the return mirrors it). Both phases are 300ms tweens
    // on the same shared rhythm — no new duration, no second easing
    // — so the pill's one-tween rule above is unchanged.
    val pillAnchor = pillRailOnOffset ?: pillRailOnFallback
    val pillOffsetNow = IntOffset(
        (pillAnchor.x + (pillRailOffOffset.x - pillAnchor.x) * railExpandFrac).roundToInt(),
        (pillAnchor.y + (pillRailOffOffset.y - pillAnchor.y) * railExpandFrac).roundToInt(),
    )
    // P5.30 (D156): the P5.29 centred placement (centredOffset —
    // the true vertical centre of the display) is REMOVED. Robert
    // rejected it (P5.29 re-test item 1): when the rail is off the
    // group moves UP next to the battery instead (railOffStart
    // above, TopStart + top 26dp in the placement chain below).
    // Do NOT restore the centred placement.
    // P106 (F29): the battery bubble draws HERE, before the early
    // return below — directly in the home Box's scope (this
    // function IS a BoxScope), so it never hides. Its TopStart
    // placement (start 18dp, top 26dp) needs no home-origin
    // translation; the outer wrapper below (which measures the
    // origin for the group and pill) opens after the return.
    // (1) The battery bubble — top-left, just above the clock
    // (start 18dp, top 26dp, as in P5.21). A frosted rounded
    // container holding the battery icon: a rounded outline in the
    // glyph colour, filled to pct% in the rule colour, plus a nub.
    // Icon-only — no percentage readout (the approved mockup
    // removed it). P5.25 (D138 REFINED 4): its corners STAY the
    // clock's 12dp (batteryShape) — it sits by the clock, not
    // the rail — while the group below takes the rail's radius.
    Box(
        modifier = Modifier
            .align(Alignment.TopStart)
            .padding(start = 18.dp, top = 26.dp)
            // P5.30 (D156): measure the battery bubble's width — the
            // rail-off signal group sits immediately to its right
            // (railOffStart above).
            .onSizeChanged { batteryWidthPx = it.width }
            .graphicsLayer(alpha = alpha)
            .clip(batteryShape)
            .frost(hazeState, fill)
            .border(1.dp, border, batteryShape)
            // P101 (D160): the battery bubble opens Battery usage
            // (the P5.23 latency path is untouched — this is only a
            // tap target on the bubble).
            .clickable(
                onClick = { openSettingsPage(context, POWER_USAGE_SUMMARY_ACTION) },
                role = Role.Button,
            )
            .semantics { contentDescription = "Battery settings" }
            .padding(horizontal = 10.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        BatteryIcon(
            batteryPct = status.batteryPct,
            powerSave = status.powerSave,
            isCharging = status.isCharging,
            glyph = glyph,
        )
    }
    // P111 (F53): report the union of the measured group + pill
    // bounds (whichever of the two is measured, if only one is).
    // Placed before the early return so it keeps reporting while
    // hidden; no Zero-on-dispose, so the last bounds persist.
    // P112 (F55): the pill joins the union ONLY while it is drawn
    // (the same guard as the pill Box itself, below) — when the
    // pill leaves composition (rail-off + zero notifications) its
    // last measured bounds stay frozen at the rail-on anchor below
    // the strip, and the union grew into a 651 dp tall ghost that
    // EVERY canvas popup "covered", defeating the F53 gate for
    // every popup, not just Facebook.
    LaunchedEffect(groupBounds, pillBounds) {
        val g = groupBounds
        val p = if (railEnabled || totalNotifications > 0) pillBounds else null
        val union = when {
            g != null && p != null -> IntRect(
                minOf(g.left, p.left), minOf(g.top, p.top),
                maxOf(g.right, p.right), maxOf(g.bottom, p.bottom),
            )
            g != null -> g
            p != null -> p
            else -> null
        }
        if (union != null) onBubblesBounds(union)
    }
    if (!visible) return
    // Layout-neutral wrapper: fillMaxSize, so the group and pill
    // keep their home-Box positions inside it.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                homeOrigin = coords.positionInRoot()
                homeSize = coords.size
            },
    ) {
    // (2) The signal bubble — directly above the rail, 8 dp
    // narrower than the rail and centred on it, 8 dp above it
    // (P5.24, D138 REFINED 3; P5.25 REFINED 4 for the corners).
    // One frosted outer container holding the cellular
    // bars and, on Wi-Fi, the Wi-Fi arcs — each in its own
    // secondary rounded-rectangle bubble, the two chips EQUAL size
    // (weight 1f each, 6dp outer padding matching the 6dp gap);
    // off Wi-Fi the second chip holds the network type instead
    // and there is no Wi-Fi icon at all. Vertical padding stays
    // 3dp, so the group height stays 26dp. Icons use the theme
    // glyph colour; a null level draws all-faint.
    Box(
        modifier = Modifier
            .then(
                if (groupOffset != null && !placedAtTop) {
                    Modifier.offset { groupOffset }
                } else if (placedAtTop || !railEnabled) {
                    // P114 (F60): hide mode joins rail-off at the top row —
                    // TopStart, railOffStart, top 26dp. The placement flips
                    // only after phase 1 lands (placedAtTop), so the group
                    // never teleports while on screen.
                    Modifier.align(Alignment.TopStart)
                        .padding(start = railOffStart, top = 26.dp)
                } else {
                    // Fallback until the strip is measured: the
                    // P5.22 placement (TopEnd, end 18dp, top 26dp).
                    Modifier.align(Alignment.TopEnd)
                        .padding(end = 18.dp, top = 26.dp)
                },
            )
            // P5.27 (D150): the group slides with the rail's
            // autohide (same 90dp, same 300ms) — 0dp while the
            // rail is shown, so this is a no-op outside autohide.
            // P114 (F60): the X slide runs only in the rail placement; in the
            // top placement the group drops in from above instead (groupDropY).
            .offset {
                if (placedAtTop) IntOffset(0, groupDropY.roundToPx())
                else IntOffset(groupSlideX.roundToPx(), 0)
            }
            .width(groupWidth)
            .onSizeChanged { groupHeightPx = it.height }
            .graphicsLayer(alpha = alpha)
            .clip(outerShape)
            .frost(hazeState, fill)
            .border(1.dp, border, outerShape)
            // P111 (F53): measure the group for the cover test.
            // Before .padding so the gate-63 D138 padding literal
            // stays the chain's last element (CI run 47918853825
            // failed on it). Placement in the chain does not
            // change what is reported: onGloballyPositioned reads
            // the element's own placed bounds (Rail.kt's strip
            // reports mid-chain the same way, and F17 relies on it).
            .onGloballyPositioned { coords ->
                val rect = coords.boundsInRoot()
                groupBounds = IntRect(
                    rect.left.roundToInt(), rect.top.roundToInt(),
                    rect.right.roundToInt(), rect.bottom.roundToInt(),
                )
            }
            .padding(horizontal = 6.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The cellular bars — 5 bars, matching the system's
            // default bar count (Robert's phone uses 5 bars). The
            // system level is 0..4, so the filled count is the
            // level scaled to 5 (level * 5 / 4: full signal fills
            // all five). Shrunk to fit the same bubble as the
            // Wi-Fi. Filled bars are the glyph colour, unfilled
            // ones sit at 0.25 alpha; a null level leaves all
            // five faint. P5.21 drew 4 bars at 2.5dp + 1.5dp
            // gaps, which read bigger than the Wi-Fi.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(20.dp)
                    .clip(innerShape)
                    .frost(hazeState, fill)
                    .border(1.dp, border, innerShape)
                    // P101 (D160): the cellular bars open Data usage
                    // (falling back to the network-operator page
                    // when Data usage does not resolve).
                    .clickable(
                        onClick = {
                            openSettingsPage(
                                context,
                                Settings.ACTION_DATA_USAGE_SETTINGS,
                                Settings.ACTION_NETWORK_OPERATOR_SETTINGS,
                            )
                        },
                        role = Role.Button,
                    )
                    .semantics { contentDescription = "Mobile data settings" },
                contentAlignment = Alignment.Center,
            ) {
                val cellLevel = status.cellLevel
                val filledBars = (cellLevel ?: 0) * 5 / 4
                Canvas(modifier = Modifier.size(16.dp)) {
                    val barW = 1.8.dp.toPx()
                    val gapW = 1.dp.toPx()
                    val totalW = barW * 5f + gapW * 4f
                    val startX = (size.width - totalW) / 2f
                    val bottom = size.height - 2.dp.toPx()
                    for (i in 0 until 5) {
                        val barH = (3f + i * 2f).dp.toPx()
                        val filled = cellLevel != null && i < filledBars
                        drawRoundRect(
                            color = if (filled) glyph else glyph.copy(alpha = 0.25f),
                            topLeft = Offset(startX + i * (barW + gapW), bottom - barH),
                            size = Size(barW, barH),
                            cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                        )
                    }
                }
            }
            // The second chip — Wi-Fi when connected, the network
            // type when NOT on Wi-Fi, nothing when neither is
            // known (bars alone). P5.22 showed the type beside
            // the Wi-Fi icon even on Wi-Fi, and the Wi-Fi icon
            // even when not on Wi-Fi (faint arcs); the approved
            // mockup shows each only in its own state.
            if (status.wifiLevel != null) {
                // The Wi-Fi arcs — 3 quarter-arcs plus a dot; filled
                // arcs are the glyph colour, unfilled ones sit at
                // 0.25 alpha; a null level leaves all of them faint.
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(20.dp)
                        .clip(innerShape)
                        .frost(hazeState, fill)
                        .border(1.dp, border, innerShape)
                        // P101 (D160): the Wi-Fi chip opens Wi-Fi settings.
                        .clickable(
                            onClick = {
                                openSettingsPage(context, Settings.ACTION_WIFI_SETTINGS)
                            },
                            role = Role.Button,
                        )
                        .semantics { contentDescription = "Wi-Fi settings" },
                    contentAlignment = Alignment.Center,
                ) {
                    val wifiLevel = status.wifiLevel
                    Canvas(modifier = Modifier.size(16.dp)) {
                        val centre = Offset(size.width / 2f, size.height * 0.78f)
                        val strokeW = 1.6.dp.toPx()
                        for (i in 0 until 3) {
                            val radius = (3.5f + i * 3f).dp.toPx()
                            val filled = wifiLevel != null && wifiLevel > i
                            drawArc(
                                color = if (filled) glyph else glyph.copy(alpha = 0.25f),
                                startAngle = 225f,
                                sweepAngle = 90f,
                                useCenter = false,
                                topLeft = Offset(centre.x - radius, centre.y - radius),
                                size = Size(radius * 2f, radius * 2f),
                                style = Stroke(width = strokeW),
                            )
                        }
                        drawCircle(
                            color = if (wifiLevel != null) glyph else glyph.copy(alpha = 0.25f),
                            radius = 1.4.dp.toPx(),
                            center = centre,
                        )
                    }
                }
            } else if (status.networkType != null) {
                // The network type — 5G / 4G / 3G / 2G — in the
                // second chip, only when NOT on Wi-Fi.
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(20.dp)
                        .clip(innerShape)
                        .frost(hazeState, fill)
                        .border(1.dp, border, innerShape)
                        // P101 (D160): the network-type chip (which
                        // replaces the Wi-Fi chip off Wi-Fi) opens
                        // Data usage, like the cellular bars.
                        .clickable(
                            onClick = {
                                openSettingsPage(
                                    context,
                                    Settings.ACTION_DATA_USAGE_SETTINGS,
                                    Settings.ACTION_NETWORK_OPERATOR_SETTINGS,
                                )
                            },
                            role = Role.Button,
                        )
                        .semantics { contentDescription = "Mobile data settings" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = status.networkType,
                        color = glyph,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
    // (3) P101 (D159): the notification pill — a bubble below the
    // rail, like the data/Wi-Fi bubble, just below the rail
    // (thumb-reachable), the same frosted look: the total
    // notification counter badge + the icons of the 2 apps behind
    // the 2 most recent notifications. No message text on home
    // screen. Tap opens the notification shade (the
    // AccessibilityService action, with the same just-in-time
    // enable prompt as Lock).
    // P102 (F6 — the zero rule, DECIDED: dimmed bell + "0"): rail
    // ON, the pill ALWAYS renders — with notifications the count
    // badge + 2 icons at full strength; at zero total a dimmed
    // bell + "0" (never an empty button, never gone — the shade
    // must stay openable with none). Rail OFF + zero → the pill
    // is hidden. The guard below is split by rail state and by
    // count — rail on renders at zero, rail off hides at zero
    // (the old bare zero-total guard hid it in both cases).
    // P112 (F54): the pill's rail-off placement is TOP-RIGHT,
    // level with the battery and the signal group (pillOffsetNow,
    // computed above from the rail-on / rail-off anchors on the
    // shared tween) — the P109 (F45) centred-above-clock placement
    // is SUPERSEDED, not kept: it anchored the pill to a derived
    // clock top that is only true at rest, and every rail-off
    // transition dragged the pill through the clock. The P103
    // (F14) two-phase autohide slide stays gone: pillSlide /
    // pillAtTop and their LaunchedEffect are gone. The pill, the
    // clock and the canvas all move on the one 300ms tween
    // (railExpandFrac); autohide behaves the same as rail-off.
    // The zero-state behaviour is unchanged — the arrangement
    // applies when the pill is visible (guard below).
    if (railEnabled || totalNotifications > 0) {
        Box(
            modifier = Modifier
                // P112 (F54): the pill's placement IS its tweened
                // offset (pillOffsetNow, above) — rail-on below the
                // rail, rail-off top-right, level with the battery
                // and the signal group, gliding between them on the
                // shared tween.
                // No align/padding branches, no second slide: the
                // F14 pillSlide is gone with the top-right spot.
                .offset { pillOffsetNow }
                .width(groupWidth)
                // P102 (F8): pinned to 26.dp — the same height as
                // the battery bubble and the signal group — so the
                // pill cannot render taller than the battery
                // bubble whatever its content measures.
                .height(26.dp)
                .graphicsLayer(alpha = alpha)
                .clip(outerShape)
                .frost(hazeState, fill)
                .border(1.dp, border, outerShape)
                .clickable(
                    onClick = onNotificationPillClick,
                    role = Role.Button,
                )
                .semantics { contentDescription = "Notifications" }
                // P111 (F53): measure the pill for the cover test.
                // Before .padding, same gate-63 D138 literal reason
                // as the group above.
                .onGloballyPositioned { coords ->
                    val rect = coords.boundsInRoot()
                    pillBounds = IntRect(
                        rect.left.roundToInt(), rect.top.roundToInt(),
                        rect.right.roundToInt(), rect.bottom.roundToInt(),
                    )
                }
                .padding(horizontal = 6.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // P102 (F6): at zero total (rail on only — the guard
                // above hides the rail-off zero case) a dimmed bell
                // + "0". BadgeNumber renders NOTHING at zero, so the
                // "0" is its own Text in the same 11sp Bold glyph
                // style; the bell is the same Notifications glyph
                // as the missing-icon fallback, at reduced alpha.
                // P103 (F13): the count is nudged 1dp up — the 11sp
                // digits' visual centre sits low of the icons'
                // optical centre without it (Robert's P102 items 5
                // and 8: "the number sits a little low"). The
                // zero-state "0" below gets the same nudge.
                if (totalNotifications > 0) {
                    BadgeNumber(
                        count = totalNotifications,
                        isDark = isDark,
                        modifier = Modifier.offset(y = (-1).dp),
                    )
                    for (icon in recentIcons) {
                        if (icon != null) {
                            Image(
                                bitmap = icon,
                                contentDescription = null,
                                // P103 (F13): 16dp, not 20dp — the
                                // 26dp pill holds 20dp of content
                                // (3dp padding each side), so 20dp
                                // icons touched the edges; 16dp
                                // leaves 2dp of air top and bottom.
                                modifier = Modifier.size(16.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Notifications,
                                contentDescription = null,
                                tint = glyph,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else {
                    Icon(
                        imageVector = Icons.Filled.Notifications,
                        contentDescription = null,
                        tint = glyph.copy(alpha = 0.4f),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "0",
                        color = glyph.copy(alpha = 0.4f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        // P103 (F13): same 1dp upward nudge as the
                        // count above.
                        modifier = Modifier.offset(y = (-1).dp),
                    )
                }
            }
        }
    }
    }
}
