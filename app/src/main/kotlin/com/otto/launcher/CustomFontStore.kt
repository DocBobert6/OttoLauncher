package com.otto.launcher

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import android.util.Log
import java.io.File

/**
 * The imported custom font (D112 REFINED app-wide, P5.19): one
 * .ttf/.otf file, copied to private storage, loaded with
 * Typeface.createFromFile. Plain SharedPreferences — the file NAME
 * is not a settings literal, so it cannot be a Rust schema key
 * (the schema only allows fixed literal sets); the CHOICE itself
 * (FontChoice.CUSTOM) is the Rust setting. A missing or malformed
 * file resolves to null and the caller falls back to Default.
 */
class CustomFontStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("otto_custom_font", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_NAME = "font_name"
        const val DIR = "fonts"
    }

    /** The stored file name, or null when no custom font is imported. */
    fun fileName(): String? = prefs.getString(KEY_NAME, null)

    /** The stored font file, or null when none is imported. */
    fun file(): File? = fileName()?.let { File(File(appContext.filesDir, DIR), it) }

    /** Record the restored font file name (P121, D48 restore) — the bytes
     * are already back in files/fonts/; only the name is stored. */
    fun restoreFileName(name: String) {
        prefs.edit().putString(KEY_NAME, name).apply()
    }

    /** Load the stored font, or null when missing / malformed. */
    fun loadTypeface(): Typeface? {
        val f = file() ?: return null
        if (!f.exists()) return null
        return runCatching { Typeface.createFromFile(f) }.onFailure {
            Log.w("Otto", "Custom font ${f.name} failed to load: $it")
        }.getOrNull()
    }

    /**
     * Copy [uri] into private storage and record it. Returns the
     * file name on success, null when the copy fails or the file is
     * not a usable font (malformed files fall back to Default —
     * they are never stored). A present extension that is not
     * .ttf/.otf is rejected at once; a missing extension defers to
     * the Typeface validation below (content URIs often carry no
     * extension), which is the final arbiter either way.
     */
    fun importFont(uri: Uri): String? {
        val name = runCatching {
            val dir = File(appContext.filesDir, DIR).apply { mkdirs() }
            val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
            if (ext.isNotEmpty() && ext != "ttf" && ext != "otf") return null
            val target = File(dir, "custom.${ext.ifEmpty { "ttf" }}")
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            // Validate before storing: a malformed file never lands.
            runCatching { Typeface.createFromFile(target) }.getOrNull()
                ?: run { target.delete(); return null }
            target.name
        }.onFailure {
            Log.w("Otto", "Custom font import failed: $it")
        }.getOrNull() ?: return null
        prefs.edit().putString(KEY_NAME, name).apply()
        return name
    }

    /** Forget the custom font (file + record). The caller restores Default. */
    fun clear() {
        file()?.delete()
        prefs.edit().remove(KEY_NAME).apply()
    }
}
