package com.votube.app.bridge

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

data class VotScriptInfo(
    val version: String,
    val isCustomOverride: Boolean,
    val sizeBytes: Long
)

/**
 * Loads the bundled MIT-licensed VOT userscript (ilyhalight/voice-over-translation)
 * and supports optional in-app updates from the official GitHub repository.
 */
class VotScriptManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val overrideFile: File
        get() = File(context.filesDir, OVERRIDE_FILENAME)

    @Volatile
    private var cachedPolyfill: String? = null

    @Volatile
    private var cachedVotScript: String? = null

    @Volatile
    private var cachedVersion: String? = null

    fun loadGmPolyfill(): String {
        cachedPolyfill?.let { return it }
        val loaded = context.assets.open(POLYFILL_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        cachedPolyfill = loaded
        return loaded
    }

    fun loadVotScript(): String {
        cachedVotScript?.let { return it }
        val text = if (overrideFile.exists() && overrideFile.length() > MIN_VALID_SCRIPT_BYTES) {
            overrideFile.readText(Charsets.UTF_8)
        } else {
            context.assets.open(BUNDLED_VOT_ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        cachedVotScript = text
        cachedVersion = parseVersion(text)
        return text
    }

    fun getScriptInfo(): VotScriptInfo {
        val isOverride = overrideFile.exists() && overrideFile.length() > MIN_VALID_SCRIPT_BYTES
        val script = loadVotScript()
        return VotScriptInfo(
            version = cachedVersion ?: parseVersion(script),
            isCustomOverride = isOverride,
            sizeBytes = script.toByteArray(Charsets.UTF_8).size.toLong()
        )
    }

    fun getVersion(): String {
        cachedVersion?.let { return it }
        val info = getScriptInfo()
        return info.version
    }

    /**
     * Downloads the latest official minified VOT script from GitHub and validates it
     * before atomically replacing the local override file.
     */
    fun updateFromOfficialGitHub(): Result<VotScriptInfo> {
        return runCatching {
            val request = Request.Builder()
                .url(OFFICIAL_UPDATE_URL)
                .header("User-Agent", "VOTube-Android/1.0")
                .build()

            val downloaded = httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("GitHub returned HTTP ${resp.code}")
                }
                resp.body?.string() ?: throw IOException("Empty response body")
            }

            if (!isValidVotScript(downloaded)) {
                throw IllegalArgumentException("Downloaded script failed VOT header validation")
            }

            val tmpFile = File(context.filesDir, "$OVERRIDE_FILENAME.tmp")
            tmpFile.writeText(downloaded, Charsets.UTF_8)
            if (!tmpFile.renameTo(overrideFile)) {
                overrideFile.writeText(downloaded, Charsets.UTF_8)
                tmpFile.delete()
            }

            cachedVotScript = downloaded
            val version = parseVersion(downloaded)
            cachedVersion = version

            VotScriptInfo(
                version = version,
                isCustomOverride = true,
                sizeBytes = overrideFile.length()
            )
        }
    }

    fun resetToBundled(): VotScriptInfo {
        if (overrideFile.exists()) {
            overrideFile.delete()
        }
        cachedVotScript = null
        cachedVersion = null
        return getScriptInfo()
    }

    companion object {
        const val POLYFILL_ASSET = "vot_gm_polyfill.js"
        const val BUNDLED_VOT_ASSET = "vot-min.user.js"
        const val OVERRIDE_FILENAME = "vot-override.user.js"
        const val OFFICIAL_UPDATE_URL =
            "https://raw.githubusercontent.com/ilyhalight/voice-over-translation/master/dist/vot-min.user.js"
        private const val MIN_VALID_SCRIPT_BYTES = 50_000L

        private val VERSION_REGEX = Regex("""//\s*@version\s+([^\s\r\n]+)""")

        fun parseVersion(scriptContent: String): String {
            val header = scriptContent.take(8_000)
            return VERSION_REGEX.find(header)?.groupValues?.getOrNull(1)?.trim() ?: "unknown"
        }

        fun isValidVotScript(scriptContent: String): Boolean {
            if (scriptContent.length < MIN_VALID_SCRIPT_BYTES) return false
            val header = scriptContent.take(12_000)
            return header.contains("==UserScript==") &&
                header.contains("==/UserScript==") &&
                header.contains("@namespace") &&
                header.contains("vot")
        }
    }
}
