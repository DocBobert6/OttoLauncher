package com.otto.launcher

import android.content.Context

/**
 * The widget-provider sidecar (P121, D48, §4.3): canvas item id ->
 * provider flatten string, written only by the restore and cleared
 * per item only when the item is removed. A restored canvas widget
 * renders the existing "Widget unavailable" placeholder until the
 * user taps it once to bind; the tap reads the provider here. A
 * successful bind deliberately does NOT clear the entry — if the
 * provider is later uninstalled and reinstalled, the placeholder
 * shows again and the tap still knows the provider. Entries for
 * items that no longer exist are inert (never read).
 */
class WidgetProviderStore(context: Context) {
    private val prefs = context.getSharedPreferences(
        "otto_widget_providers",
        Context.MODE_PRIVATE,
    )

    /** The backed-up provider for [itemId], or null when there is none. */
    fun providerFor(itemId: String): String? = prefs.getString(itemId, null)

    /** Replace the whole map with the backed-up entries (P121, D48 restore). */
    fun restoreAll(entries: Map<String, String>) {
        prefs.edit().apply {
            clear()
            entries.forEach { (key, value) -> putString(key, value) }
        }.apply()
    }

    /** Forget [itemId]'s provider — the item is gone. */
    fun clear(itemId: String) {
        prefs.edit().remove(itemId).apply()
    }
}
