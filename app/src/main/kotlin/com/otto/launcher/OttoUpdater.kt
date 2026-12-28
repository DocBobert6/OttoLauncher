package com.otto.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * P105 (in-app updater, Robert 2026-12-06 17:45 EST: "add a way to
 * update in the app to the about menu in settings when the proper
 * time comes"). The signed-key releases have shipped (1.0.0–1.0.4,
 * D58), so the updater lands here.
 *
 * Design, from Robert's answers to Q2–Q8 (2026-12-06 ~23:22–23:27 EST):
 * - Q2: manual check by default; automatic checking behind a toggle
 *   (off by default) — the toggle lives in Settings (About), and the
 *   automatic check runs when the About page opens.
 * - Q3: the row reads "Check for updates" with a state line
 *   underneath — Up to date / Update available — <version> /
 *   Couldn't check — tap to retry / No connection. The available
 *   state shows what the update contains: features listed, bug
 *   fixes and maintenance collapsed to a single "maintenance" line
 *   (mirrors the release-notes convention).
 * - Q4: in-app progress for the download.
 * - Q5: installing needs the unknown-sources permission — explain
 *   + deep link to Settings when it isn't granted; the permission
 *   is also offered as an option in onboarding.
 * - Q6: published releases only — drafts and prereleases are never
 *   offered (the /latest endpoint only returns published releases,
 *   and the flags are checked defensively too).
 * - Q7: Otto only — the updater never touches the Feed.
 * - Q8: a failed download or a bad SHA shows a message with a
 *   retry; a bad SHA discards the file. Never silent.
 *
 * Mechanism (platform APIs only — the app has no HTTP client
 * dependency): the GitHub releases API for the latest published
 * release of DocBobert6/OttoLauncher, compared against
 * BuildConfig.VERSION_NAME; the app-release.apk asset downloaded
 * with HttpURLConnection; size + SHA-256 verified against the
 * release (the asset size from the API, the SHA from the release
 * body — the published notes carry both SHAs) before install is
 * offered; install via an ACTION_VIEW intent with a FileProvider
 * content URI. The installer itself verifies the D58 signature,
 * so a mismatched cert refuses the install.
 *
 * The download/install path and the update-contents display CANNOT
 * be device-proved on 1.1.0 itself — no newer release exists yet —
 * so they are code-verified here and device-proved at 1.2.0, the
 * first newer release. The release process itself (this APK
 * installing over 1.1.0) proves the install path's signature half.
 */

/** One published release the updater can offer. */
data class UpdateInfo(
    val version: String,
    val tag: String,
    val downloadUrl: String,
    val assetSize: Long,
    val assetSha256: String,
    /** Bullets from the release's "New features" + "Improvements" sections. */
    val features: List<String>,
    /** True when the release has "Bug fixes" and/or "Maintenance" sections. */
    val hasMaintenance: Boolean,
)

/** The result of a version check. */
sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    data class UpToDate(val version: String) : UpdateCheck
    data class Failed(val offline: Boolean) : UpdateCheck
}

/** The updater row's state in Settings (About). */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val version: String) : UpdateUiState
    data class Available(val info: UpdateInfo) : UpdateUiState
    data class CheckFailed(val offline: Boolean) : UpdateUiState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateUiState
    data class ReadyToInstall(val info: UpdateInfo, val file: File) : UpdateUiState
    data class DownloadFailed(val info: UpdateInfo) : UpdateUiState
    data class NeedsPermission(val info: UpdateInfo, val file: File) : UpdateUiState
}

private const val RELEASES_LATEST_URL =
    "https://api.github.com/repos/DocBobert6/OttoLauncher/releases/latest"
private const val OTTO_ASSET_NAME = "app-release.apk"

/** The release body's SHA line: `- app-release.apk (44,183,826 B, SHA-256 <64 hex>)`. */
private val SHA_LINE = Regex("""app-release\.apk \([\d,]+ B, SHA-256 ([0-9a-fA-F]{64})\)""")

private fun compareVersions(a: String, b: String): Int {
    val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
    val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
    val n = maxOf(pa.size, pb.size)
    for (i in 0 until n) {
        val d = pa.getOrElse(i) { 0 } - pb.getOrElse(i) { 0 }
        if (d != 0) return d
    }
    return 0
}

/**
 * The update's contents, from the release body: the "New features"
 * and "Improvements" bullets listed, and whether a "Bug fixes" or
 * "Maintenance" section exists (shown as one "Maintenance" line).
 */
private fun parseContents(body: String): Pair<List<String>, Boolean> {
    val features = mutableListOf<String>()
    var hasMaintenance = false
    var section = ""
    for (raw in body.lines()) {
        val line = raw.trim()
        if (line.startsWith("## ")) {
            section = line.removePrefix("## ").trim()
            continue
        }
        when (section) {
            "New features", "Improvements" -> {
                if (line.startsWith("- ")) features += line.removePrefix("- ").trim()
            }
            "Bug fixes", "Maintenance" -> {
                if (line.isNotEmpty()) hasMaintenance = true
            }
        }
    }
    return features to hasMaintenance
}

/**
 * Check the GitHub releases API for the latest PUBLISHED release
 * and compare it against [currentVersion]. Never offers a draft or
 * a prerelease, and never offers a download it cannot verify (a
 * missing asset or a missing SHA in the release body fails the
 * check instead of offering an unverifiable file).
 */
suspend fun checkForUpdate(context: Context, currentVersion: String): UpdateCheck =
    withContext(Dispatchers.IO) {
        try {
            val conn = URL(RELEASES_LATEST_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "Otto-Launcher")
            conn.connect()
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                return@withContext UpdateCheck.Failed(offline = false)
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            // Q6: published releases only — the /latest endpoint
            // only returns published releases; the flags are
            // checked defensively too.
            if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) {
                return@withContext UpdateCheck.UpToDate(currentVersion)
            }
            val latest = json.optString("tag_name", "").removePrefix("v")
            if (latest.isEmpty() || compareVersions(latest, currentVersion) <= 0) {
                return@withContext UpdateCheck.UpToDate(currentVersion)
            }
            val assets = json.optJSONArray("assets")
                ?: return@withContext UpdateCheck.Failed(offline = false)
            var downloadUrl: String? = null
            var assetSize: Long = -1
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name") == OTTO_ASSET_NAME) {
                    downloadUrl = asset.optString("browser_download_url", "")
                    assetSize = asset.optLong("size", -1)
                    break
                }
            }
            if (downloadUrl.isNullOrEmpty() || assetSize <= 0) {
                return@withContext UpdateCheck.Failed(offline = false)
            }
            val releaseBody = json.optString("body", "")
            val sha = SHA_LINE.find(releaseBody)?.groupValues?.getOrNull(1)
                ?: return@withContext UpdateCheck.Failed(offline = false)
            val (features, hasMaintenance) = parseContents(releaseBody)
            UpdateCheck.Available(
                UpdateInfo(
                    version = latest,
                    tag = json.optString("tag_name", ""),
                    downloadUrl = downloadUrl,
                    assetSize = assetSize,
                    assetSha256 = sha,
                    features = features,
                    hasMaintenance = hasMaintenance,
                ),
            )
        } catch (e: UnknownHostException) {
            UpdateCheck.Failed(offline = true)
        } catch (e: ConnectException) {
            UpdateCheck.Failed(offline = true)
        } catch (e: Exception) {
            UpdateCheck.Failed(offline = false)
        }
    }

private fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        var n: Int
        while (input.read(buf).also { n = it } >= 0) {
            if (n > 0) digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Download [info]'s APK into the cache updates/ dir, reporting
 * progress (0f–1f) as it goes. Returns the file only when its size
 * matches the release asset size AND its SHA-256 matches the
 * release body's SHA — anything else deletes the file and returns
 * null (Q8: the caller shows a message with a retry).
 */
suspend fun downloadUpdate(
    context: Context,
    info: UpdateInfo,
    onProgress: (Float) -> Unit,
): File? = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val out = File(dir, OTTO_ASSET_NAME)
    try {
        val conn = URL(info.downloadUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", "Otto-Launcher")
        conn.connect()
        if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.assetSize
        conn.inputStream.use { input ->
            out.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var read: Long = 0
                var n: Int
                while (input.read(buf).also { n = it } >= 0) {
                    if (n > 0) {
                        output.write(buf, 0, n)
                        read += n
                        onProgress(read.toFloat() / total.toFloat())
                    }
                }
            }
        }
        if (out.length() != info.assetSize) {
            out.delete()
            return@withContext null
        }
        if (!sha256Hex(out).equals(info.assetSha256, ignoreCase = true)) {
            out.delete()
            return@withContext null
        }
        out
    } catch (e: Exception) {
        runCatching { out.delete() }
        null
    }
}

/** Can Otto install packages — the unknown-sources permission (Q5). */
fun canInstallPackages(context: Context): Boolean =
    context.packageManager.canRequestPackageInstalls()

/** Open the unknown-sources page for Otto (Q5's deep link). */
fun openInstallUnknownSourcesSettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
        data = Uri.fromParts("package", context.packageName, null)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}

/**
 * Install [file] through the system installer, served by the
 * FileProvider — never a file:// URI. Returns false when the
 * installer could not be launched at all.
 */
fun installUpdate(context: Context, file: File): Boolean {
    return runCatching {
        val uri = FileProvider.getUriForFile(
            context,
            "com.otto.launcher.fileprovider",
            file,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
