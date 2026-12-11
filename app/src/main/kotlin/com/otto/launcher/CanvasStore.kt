package com.otto.launcher

import android.content.Context
import android.util.Log
import com.otto.core.CanvasItem
import com.otto.core.ottoCanvasAll
import com.otto.core.ottoCanvasSet
import java.util.UUID

/**
 * The home-canvas store (P5, D23/D45/D46/D52 canvas half, plan §8):
 * the items the user placed in the middle area of the home screen —
 * apps, folders and widgets, on one of two pages. The Rust core owns
 * the schema (versioned JSON, fail-closed — a corrupt store or unknown
 * version resets to an empty canvas, the D23 default: nothing placed),
 * Kotlin only persists the JSON string in SharedPreferences and passes
 * it through — the same pattern as the drawer-order store. If a Rust
 * call ever throws, the store keeps its last good in-memory copy and
 * logs.
 *
 * One item: [CanvasItemData] — kind "app" (reference = the component
 * id "package/class"), "folder" (reference = the folder id, which is
 * the item id; name + apps hold the folder's name and members),
 * "widget" (reference = the AppWidgetHost id as a decimal string;
 * spanCols/spanRows hold the widget's span in cells) or "shortcut"
 * (P115, D164: reference = "shortcut:<recordId>", the web-shortcut
 * record id — the Rust kind filter accepts it, like the other
 * kinds). page 0 = home, 1 = the extra page right of home (D46).
 * col/row hold the grid cell when snap-to-grid placed; -1 when
 * free-placed, with x/y the free-placement fractions of the canvas
 * size (0..1).
 */
data class CanvasItemData(
    val id: String,
    val kind: String,
    val reference: String,
    val page: Int,
    val col: Int,
    val row: Int,
    val x: Float,
    val y: Float,
    val spanCols: Int,
    val spanRows: Int,
    val name: String = "",
    val apps: List<String> = emptyList(),
    // P5.15 (D121): per-widget rounded corners — OFF by default for
    // every widget. The global Settings toggle is gone; each widget
    // carries its own flag.
    val roundedCorners: Boolean = false,
) {
    companion object {
        fun appItem(
            componentId: String,
            page: Int,
            col: Int,
            row: Int,
            x: Float = 0f,
            y: Float = 0f,
        ) = CanvasItemData(
            id = "c:" + UUID.randomUUID().toString(),
            kind = "app",
            reference = componentId,
            page = page,
            col = col,
            row = row,
            x = x,
            y = y,
            spanCols = 1,
            spanRows = 1,
        )

        fun folderItem(
            name: String,
            memberIds: List<String>,
            page: Int,
            col: Int,
            row: Int,
            x: Float = 0f,
            y: Float = 0f,
        ): CanvasItemData {
            val id = "c:" + UUID.randomUUID().toString()
            return CanvasItemData(
                id = id,
                kind = "folder",
                reference = id,
                page = page,
                col = col,
                row = row,
                x = x,
                y = y,
                spanCols = 1,
                spanRows = 1,
                name = name,
                apps = memberIds,
            )
        }

        fun shortcutItem(
            recordId: String,
            page: Int,
            col: Int,
            row: Int,
            x: Float = 0f,
            y: Float = 0f,
        ) = CanvasItemData(
            id = "c:" + UUID.randomUUID().toString(),
            kind = "shortcut",
            reference = "shortcut:$recordId",
            page = page,
            col = col,
            row = row,
            x = x,
            y = y,
            spanCols = 1,
            spanRows = 1,
        )

        fun widgetItem(
            widgetId: Int,
            page: Int,
            col: Int,
            row: Int,
            spanCols: Int,
            spanRows: Int,
        ) = CanvasItemData(
            id = "c:" + UUID.randomUUID().toString(),
            kind = "widget",
            reference = widgetId.toString(),
            page = page,
            col = col,
            row = row,
            x = 0f,
            y = 0f,
            spanCols = spanCols.coerceAtLeast(1),
            spanRows = spanRows.coerceAtLeast(1),
        )
    }

    fun toRecord(): CanvasItem = CanvasItem(
        id = id,
        kind = kind,
        reference = reference,
        page = page.toLong(),
        col = col.toLong(),
        row = row.toLong(),
        x = x.toDouble(),
        y = y.toDouble(),
        spanCols = spanCols.toLong(),
        spanRows = spanRows.toLong(),
        name = name,
        apps = apps,
        roundedCorners = roundedCorners,
    )
}

private fun CanvasItem.toData(): CanvasItemData = CanvasItemData(
    id = id,
    kind = kind,
    reference = reference,
    page = page.toInt(),
    col = col.toInt(),
    row = row.toInt(),
    x = x.toFloat(),
    y = y.toFloat(),
    spanCols = spanCols.toInt().coerceAtLeast(1),
    spanRows = spanRows.toInt().coerceAtLeast(1),
    name = name,
    apps = apps,
    roundedCorners = roundedCorners,
)

class CanvasStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_canvas", Context.MODE_PRIVATE)

    companion object {
        private const val KEY = "store_v1"
    }

    private fun load(): String = prefs.getString(KEY, "") ?: ""

    private fun save(json: String) {
        prefs.edit().putString(KEY, json).apply()
    }

    /** The raw store string, verbatim (P121, D48 backup). */
    fun rawJson(): String = load()

    /** Replace the whole store with a backed-up string (P121, D48 restore). */
    fun restoreRawJson(json: String) { save(json) }

    /** Every canvas item, in stored order. */
    fun all(): List<CanvasItemData> = runCatching {
        ottoCanvasAll(load()).map { it.toData() }
    }.onFailure {
        Log.w("Otto", "Canvas store read failed: $it")
    }.getOrDefault(emptyList())

    /** Replace the whole canvas with [items] (the caller computes the new list). */
    fun set(items: List<CanvasItemData>) {
        runCatching {
            save(ottoCanvasSet(load(), items.map { it.toRecord() }))
        }.onFailure {
            Log.w("Otto", "Canvas store set failed: $it")
        }
    }
}
