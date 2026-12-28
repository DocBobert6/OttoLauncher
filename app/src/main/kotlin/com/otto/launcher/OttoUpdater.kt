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
 * time comes"). The signed-key releases have shipped (1.0.0-1.0.4,
 * D58), so the updater lands here.
 *
 * Design, from Robert's answers to Q2-Q8 (2026-12-06 23:22-23:27 EST):
 * - Q2: manual check by default; automatic checking behind a toggle
 *   (off by default) — the toggle lives in Settings (About), and the
 *   automatic check runs when the About page opens.
 * - Q3: the row reads "Check for updates" with a state line
 *   underneath — Up to date / Update available / Couldn't check /
 *   No connection. The available state shows what the update
 *   contains: features listed, bug fixes and maintenance collapsed
 *   to a single "maintenance" line.
 * - Q4: in-app progress for the download.
 * - Q5: installing needs the unknown-sources permission — explain
 *   + deep link to Settings when it isn't granted; the permission
 *   is also offered as an option in onboarding.
 * - Q6: published releases only — drafts and prereleases are never
 *   offered.
 * - Q7: Otto only — the updater never touches the Feed.
 * - Q8: a failed download or a bad SHA shows a message with a
 *   retry; a bad SHA discards the file. Never silent.
 *
 * P140 (Robert 2026-12-28: "Updates in app not working"): the
 * check hard-required a SHA-256 line in the release BODY, and
 * v1.10.1 was the first release whose notes were trimmed to
 * title + sections with no APKs block — so every check from an
 * older build failed behind a reason-free "Couldn't check".
 * The contract now:
 * - The release is resolved from the releases LIST (highest
 *   published, non-prerelease version), never by-tag (drafts
 *   404 there) and not from the latest endpoint alone.
 * - The checksum comes from the asset digest GitHub computes
 *   server-side, with the body SHA line as a fallback; if
 *   neither exists the update is still offered — size is
 *   verified when known and the system installer verifies the
 *   D58 signature before installing over Otto. Release-notes
 *   formatting can never brick the updater again.
 * - If the API itself fails (the unauthenticated rate limit is
 *   the known case), the latest tag is resolved from the
 *   github.com releases/latest redirect, which has no API
 *   limit, and the standard asset URL is constructed. Size and
 *   checksum are then unknown and the UI says so.
 * - Every failure carries a human-readable reason the UI shows
 *   (HTTP code, rate limit, size or checksum mismatch,
 *   exception), and up-to-date names the latest version GitHub
 *   reported — diagnostics in the app, no logcat needed.
 */

/** One published release the updater can offer. */
data class UpdateInfo(
    val version: String,
    val tag: String,
    val downloadUrl: String,
    /** Asset size in bytes, or -1 when unknown (redirect fallback). */
    val assetSize: Long,
    /** Expected SHA-256 hex, or empty when no checksum is available. */
    val assetSha256: String,
    /** Bullets from the release's "New features" + "Improvements" sections. */
    val features: List<String>,
    /** True when the release has "Bug fixes" and/or "Maintenance" sections. */
    val hasMaintenance: Boolean,
)

/** The result of a version check. */
sealed interface UpdateCheck {
    data class Available(val info: UpdateInfo) : UpdateCheck
    /** [version] is the latest published version GitHub reported. */
    data class UpToDate(val version: String) : UpdateCheck
    data class Failed(val offline: Boolean, val reason: String) : UpdateCheck
}

/** The updater row's state in Settings (About). */
sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val version: String) : UpdateUiState
    data class Available(val info: UpdateInfo) : UpdateUiState
    data class CheckFailed(val offline: Boolean, val reason: String) : UpdateUiState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateUiState
    data class ReadyToInstall(val info: UpdateInfo, val file: File) : UpdateUiState
    data class DownloadFailed(val info: UpdateInfo, val reason: String) : UpdateUiState
    data class NeedsPermission(val info: UpdateInfo, val file: File) : UpdateUiState
    data class InstallFailed(val info: UpdateInfo, val file: File, val reason: String) : UpdateUiState
}

/** A download outcome: the verified file, or why there is none. */
data class DownloadResult(val file: File?, val reason: String)

private const val RELEASES_LIST_URL =
    "https://api.github.com/repos/DocBobert6/OttoLauncher/releases?per_page=20"
private const val RELEASES_LATEST_PAGE_URL =
    "https://github.com/DocBobert6/OttoLauncher/releases/latest"
private const val RELEASE_DOWNLOAD_BASE_URL =
    "https://github.com/DocBobert6/OttoLauncher/releases/download"
private const val OTTO_ASSET_NAME = "app-release.apk"

/** The release body's SHA line, kept as a checksum fallback only. */
private val SHA_LINE = Regex("""app-release\.apk \([\d,]+ B, SHA-256 ([0-9a-fA-F]{64})\)""")
private val SHA256_HEX = Regex("""[0-9a-fA-F]{64}""")
private val VERSION_TAG = Regex("""v\d+(\.\d+)+""")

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

/** A transport-level check failure the redirect fallback may rescue. */
private class UpdateTransportFailure(val offline: Boolean, val reason: String) :
    Exception(reason)

private fun httpFailureReason(conn: HttpURLConnection, what: String): String {
    val code = conn.responseCode
    val remaining = conn.getHeaderField("X-RateLimit-Remaining")
    return if ((code == 403 || code == 429) && remaining == "0") {
        "$what: GitHub rate limit reached (HTTP $code) — try again later"
    } else {
        "$what: GitHub returned HTTP $code"
    }
}

private fun openGet(url: String, accept: String? = null): HttpURLConnection {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 15000
    conn.readTimeout = 15000
    if (accept != null) conn.setRequestProperty("Accept", accept)
    conn.setRequestProperty("User-Agent", "Otto-Launcher")
    return conn
}

/**
 * The API check: resolve the highest published, non-prerelease
 * release from the releases list and compare it against
 * [currentVersion]. Semantic failures (no asset, nothing
 * published) return Failed with a reason; transport failures
 * throw [UpdateTransportFailure] so the caller can try the
 * redirect fallback.
 */
private fun checkViaApi(currentVersion: String): UpdateCheck {
    val conn = openGet(RELEASES_LIST_URL, "application/vnd.github+json")
    conn.connect()
    if (conn.responseCode != HttpURLConnection.HTTP_OK) {
        throw UpdateTransportFailure(
            offline = false,
            reason = httpFailureReason(conn, "update check"),
        )
    }
    val body = conn.inputStream.bufferedReader().use { it.readText() }
    val releases = org.json.JSONArray(body)
    var best: JSONObject? = null
    var bestVersion = ""
    for (i in 0 until releases.length()) {
        val json = releases.optJSONObject(i) ?: continue
        // Q6: published releases only.
        if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) continue
        val tag = json.optString("tag_name", "")
        if (!VERSION_TAG.matches(tag)) continue
        val version = tag.removePrefix("v")
        if (best == null || compareVersions(version, bestVersion) > 0) {
            best = json
            bestVersion = version
        }
    }
    val latest = best ?: return UpdateCheck.Failed(
        offline = false,
        reason = "GitHub lists no published Otto release",
    )
    if (compareVersions(bestVersion, currentVersion) <= 0) {
        return UpdateCheck.UpToDate(bestVersion)
    }
    val assets = latest.optJSONArray("assets")
    var downloadUrl: String? = null
    var assetSize: Long = -1
    var digestSha: String? = null
    if (assets != null) {
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            if (asset.optString("name") == OTTO_ASSET_NAME) {
                downloadUrl = asset.optString("browser_download_url", "")
                assetSize = asset.optLong("size", -1)
                digestSha = asset.optString("digest", "")
                    .removePrefix("sha256:")
                    .takeIf { SHA256_HEX.matches(it) }
                break
            }
        }
    }
    if (downloadUrl.isNullOrEmpty()) {
        return UpdateCheck.Failed(
            offline = false,
            reason = "release v$bestVersion has no $OTTO_ASSET_NAME asset yet",
        )
    }
    val releaseBody = latest.optString("body", "")
    // P140: the asset digest is the checksum; the body SHA line is
    // only a fallback, and no checksum at all never blocks the
    // update (the installer verifies the D58 signature).
    val sha = digestSha
        ?: SHA_LINE.find(releaseBody)?.groupValues?.getOrNull(1)
        ?: ""
    val (features, hasMaintenance) = parseContents(releaseBody)
    return UpdateCheck.Available(
        UpdateInfo(
            version = bestVersion,
            tag = latest.optString("tag_name", ""),
            downloadUrl = downloadUrl,
            assetSize = assetSize,
            assetSha256 = sha,
            features = features,
            hasMaintenance = hasMaintenance,
        ),
    )
}

/**
 * The no-API fallback: github.com/releases/latest redirects to
 * the latest published release's tag page. That redirect has no
 * API rate limit. Size and checksum are unknown on this path;
 * the contents line says so plainly.
 */
private fun checkViaRedirect(currentVersion: String, apiReason: String): UpdateCheck {
    return try {
        val conn = openGet(RELEASES_LATEST_PAGE_URL)
        conn.instanceFollowRedirects = false
        conn.connect()
        val location = conn.getHeaderField("Location") ?: ""
        val tag = location.substringAfterLast("/tag/", "")
        if (!VERSION_TAG.matches(tag)) {
            return UpdateCheck.Failed(
                offline = false,
                reason = "$apiReason; fallback found no release tag " +
                    "(HTTP ${conn.responseCode})",
            )
        }
        val version = tag.removePrefix("v")
        if (compareVersions(version, currentVersion) <= 0) {
            return UpdateCheck.UpToDate(version)
        }
        UpdateCheck.Available(
            UpdateInfo(
                version = version,
                tag = tag,
                downloadUrl = "$RELEASE_DOWNLOAD_BASE_URL/$tag/$OTTO_ASSET_NAME",
                assetSize = -1,
                assetSha256 = "",
                features = listOf(
                    "Release notes unavailable — $apiReason. " +
                        "The download is verified by its installer signature.",
                ),
                hasMaintenance = false,
            ),
        )
    } catch (e: UnknownHostException) {
        UpdateCheck.Failed(offline = true, reason = "no connection (${e.javaClass.simpleName})")
    } catch (e: ConnectException) {
        UpdateCheck.Failed(offline = true, reason = "no connection (${e.javaClass.simpleName})")
    } catch (e: Exception) {
        UpdateCheck.Failed(
            offline = false,
            reason = "$apiReason; fallback failed: " +
                "${e.javaClass.simpleName}: ${e.message ?: "no detail"}",
        )
    }
}

/**
 * Check for a newer published Otto release than [currentVersion].
 * API first, redirect fallback on transport failure; every
 * failure names its reason for the UI.
 */
suspend fun checkForUpdate(context: Context, currentVersion: String): UpdateCheck =
    withContext(Dispatchers.IO) {
        try {
            checkViaApi(currentVersion)
        } catch (e: UpdateTransportFailure) {
            checkViaRedirect(currentVersion, e.reason)
        } catch (e: UnknownHostException) {
            checkViaRedirect(
                currentVersion,
                "update check: no connection (${e.javaClass.simpleName})",
            )
        } catch (e: ConnectException) {
            checkViaRedirect(
                currentVersion,
                "update check: no connection (${e.javaClass.simpleName})",
            )
        } catch (e: Exception) {
            checkViaRedirect(
                currentVersion,
                "update check failed: ${e.javaClass.simpleName}: " +
                    (e.message ?: "no detail"),
            )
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
 * progress (0f-1f) as it goes. The file is returned only when it
 * passes every check that is known: exact size when the asset
 * size is known, SHA-256 when a checksum is known (Q8: a bad
 * file is discarded and the reason shown with a retry).
 */
suspend fun downloadUpdate(
    context: Context,
    info: UpdateInfo,
    onProgress: (Float) -> Unit,
): DownloadResult = withContext(Dispatchers.IO) {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val out = File(dir, OTTO_ASSET_NAME)
    try {
        val conn = URL(info.downloadUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", "Otto-Launcher")
        conn.connect()
        if (conn.responseCode != HttpURLConnection.HTTP_OK) {
            return@withContext DownloadResult(
                file = null,
                reason = httpFailureReason(conn, "download"),
            )
        }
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
                        if (total > 0) onProgress(read.toFloat() / total.toFloat())
                    }
                }
            }
        }
        if (out.length() <= 0L) {
            out.delete()
            return@withContext DownloadResult(null, "downloaded file is empty")
        }
        if (info.assetSize > 0 && out.length() != info.assetSize) {
            val got = out.length()
            out.delete()
            return@withContext DownloadResult(
                file = null,
                reason = "size mismatch: got $got B, expected ${info.assetSize} B",
            )
        }
        if (info.assetSha256.isNotEmpty() &&
            !sha256Hex(out).equals(info.assetSha256, ignoreCase = true)
        ) {
            out.delete()
            return@withContext DownloadResult(
                file = null,
                reason = "checksum mismatch — file discarded",
            )
        }
        DownloadResult(out, "")
    } catch (e: Exception) {
        runCatching { out.delete() }
        DownloadResult(
            file = null,
            reason = "${e.javaClass.simpleName}: ${e.message ?: "no detail"}",
        )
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
 * FileProvider — never a file:// URI. Returns null when the
 * installer launched, or the reason it could not (P140: the UI
 * shows it; this failure used to be silent).
 */
fun installUpdate(context: Context, file: File): String? {
    return try {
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
        null
    } catch (e: Exception) {
        "${e.javaClass.simpleName}: ${e.message ?: "no detail"}"
    }
}
