package com.votube.app.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class AppReleaseInfo(
    val versionName: String,
    val tagName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val htmlUrl: String
)

/**
 * Checks GitHub Releases for newer versions of VOTube, downloads the signed APK
 * with live progress reporting, and hands it off to Android's package installer.
 */
class AppUpdater(
    private val context: Context,
    private val repoOwner: String = DEFAULT_REPO_OWNER,
    private val repoName: String = DEFAULT_REPO_NAME,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun shouldAutoCheckNow(): Boolean {
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        return System.currentTimeMillis() - lastCheck >= AUTO_CHECK_INTERVAL_MS
    }

    fun isVersionSkipped(versionName: String): Boolean {
        return prefs.getString(KEY_SKIPPED_VERSION, null) == versionName
    }

    fun markVersionSkipped(versionName: String) {
        prefs.edit().putString(KEY_SKIPPED_VERSION, versionName).apply()
    }

    fun checkForUpdate(currentVersion: String, ignoreSkipped: Boolean = false): Result<AppReleaseInfo?> {
        return runCatching {
            prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
            val latest = fetchLatestReleaseFromApi() ?: fetchLatestReleaseViaRedirect()
                ?: return@runCatching null

            if (!isNewerVersion(latest.versionName, currentVersion)) {
                return@runCatching null
            }
            if (!ignoreSkipped && isVersionSkipped(latest.versionName)) {
                return@runCatching null
            }
            latest
        }
    }

    fun downloadApk(
        release: AppReleaseInfo,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> {
        return runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clean previous cached APKs
            updatesDir.listFiles()?.forEach { it.delete() }
            val outFile = File(updatesDir, release.apkFileName.ifBlank { "VOTube-update.apk" })

            val request = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("User-Agent", "VOTube-Android-Updater")
                .build()

            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Download failed: HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IOException("Empty download body")
                val total = body.contentLength()
                var downloaded = 0L
                var lastPct = -1

                body.byteStream().use { input ->
                    outFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val pct = if (total > 0) ((downloaded * 100) / total).toInt().coerceIn(0, 100) else 0
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct, downloaded, total)
                            }
                        }
                    }
                }
            }

            if (!isValidApkFile(outFile)) {
                outFile.delete()
                throw IOException("Downloaded file is not a valid APK archive")
            }
            outFile
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildInstallPermissionIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    fun buildInstallApkIntent(apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun fetchLatestReleaseFromApi(): AppReleaseInfo? {
        val url = "https://api.github.com/repos/$repoOwner/$repoName/releases/latest"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "VOTube-Android-Updater")
            .build()

        return runCatching {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val jsonText = resp.body?.string() ?: return@use null
                parseReleaseApiJson(jsonText)
            }
        }.getOrNull()
    }

    /**
     * Fallback when GitHub REST API hits anonymous rate limits: follows
     * `github.com/<owner>/<repo>/releases/latest` -> `.../releases/tag/vX.Y.Z`.
     */
    private fun fetchLatestReleaseViaRedirect(): AppReleaseInfo? {
        val noRedirectClient = httpClient.newBuilder().followRedirects(false).build()
        val req = Request.Builder()
            .url("https://github.com/$repoOwner/$repoName/releases/latest")
            .header("User-Agent", "VOTube-Android-Updater")
            .build()

        return runCatching {
            noRedirectClient.newCall(req).execute().use { resp ->
                val location = resp.header("Location") ?: return@use null
                val tag = location.substringAfterLast("/tag/", "").trim('/')
                if (tag.isBlank()) return@use null
                val cleanVersion = normalizeVersion(tag)
                val apkName = "VOTube-v$cleanVersion.apk"
                AppReleaseInfo(
                    versionName = cleanVersion,
                    tagName = tag,
                    releaseNotes = "Доступна новая версия VOTube v$cleanVersion.",
                    apkDownloadUrl = "https://github.com/$repoOwner/$repoName/releases/download/$tag/$apkName",
                    apkFileName = apkName,
                    htmlUrl = "https://github.com/$repoOwner/$repoName/releases/tag/$tag"
                )
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_REPO_OWNER = "Kanoel7"
        const val DEFAULT_REPO_NAME = "votube-android"
        private const val PREFS_NAME = "votube_updater_prefs"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_SKIPPED_VERSION = "skipped_version"
        private const val AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L // 6 hours

        fun parseReleaseApiJson(jsonText: String): AppReleaseInfo? {
            val obj = JSONObject(jsonText)
            if (obj.optBoolean("draft", false)) return null
            val tag = obj.optString("tag_name", "").trim()
            if (tag.isBlank()) return null

            val assets = obj.optJSONArray("assets") ?: return null
            var apkUrl = ""
            var apkName = ""
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "")
                    apkName = name
                    break
                }
            }
            if (apkUrl.isBlank()) return null

            return AppReleaseInfo(
                versionName = normalizeVersion(tag),
                tagName = tag,
                releaseNotes = obj.optString("body", "").trim().ifBlank { "Доступно обновление VOTube." },
                apkDownloadUrl = apkUrl,
                apkFileName = apkName,
                htmlUrl = obj.optString("html_url", "")
            )
        }

        fun normalizeVersion(raw: String): String {
            return raw.trim()
                .removePrefix("v")
                .removePrefix("V")
                .substringBefore("-")
                .trim()
        }

        fun isNewerVersion(candidate: String, current: String): Boolean {
            val candParts = parseVersionParts(candidate)
            val currParts = parseVersionParts(current)
            val maxLen = maxOf(candParts.size, currParts.size)
            for (i in 0 until maxLen) {
                val a = candParts.getOrElse(i) { 0 }
                val b = currParts.getOrElse(i) { 0 }
                if (a != b) return a > b
            }
            return false
        }

        private fun parseVersionParts(version: String): List<Int> {
            return normalizeVersion(version)
                .split('.')
                .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        }

        fun isValidApkFile(file: File): Boolean {
            if (!file.exists() || file.length() < 100_000L) return false
            val header = ByteArray(4)
            file.inputStream().use { if (it.read(header) < 4) return false }
            // APK is a ZIP archive starting with PK\x03\x04
            return header[0] == 0x50.toByte() &&
                header[1] == 0x4B.toByte() &&
                header[2] == 0x03.toByte() &&
                header[3] == 0x04.toByte()
        }
    }
}
