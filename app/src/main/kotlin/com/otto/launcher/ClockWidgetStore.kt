package com.otto.launcher

import android.content.Context

/**
 * The clock-replacement widget (D131, P5.19): the AppWidgetHost id
 * of the widget that takes the clock's place, or -1 when the clock
 * itself is shown. Plain SharedPreferences — a host id is a
 * placement record, not a settings literal, so it is not a Rust
 * key (the schema only allows fixed literal sets).
 */
class ClockWidgetStore(context: Context) {
    private val prefs = context.getSharedPreferences("otto_clock_widget", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_ID = "widget_id"
        const val NONE = -1
    }

    /** The replacement widget's host id, or [NONE] when the clock is shown. */
    fun widgetId(): Int = prefs.getInt(KEY_ID, NONE)

    fun setWidgetId(id: Int) {
        prefs.edit().putInt(KEY_ID, id).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_ID).apply()
    }
}
