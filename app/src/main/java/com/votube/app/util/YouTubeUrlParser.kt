package com.votube.app.util

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure Kotlin parser and normalizer for YouTube links and Share payloads.
 */
object YouTubeUrlParser {

    const val MOBILE_YOUTUBE_HOME = "https://m.youtube.com/"

    private val URL_EXTRACT_REGEX = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)

    private val YOUTUBE_HOSTS = setOf(
        "youtube.com",
        "www.youtube.com",
        "m.youtube.com",
        "music.youtube.com",
        "youtu.be",
        "www.youtu.be"
    )

    private val IN_APP_ALLOWED_SUFFIXES = listOf(
        "youtube.com",
        "youtu.be",
        "yt.be",
        "googlevideo.com",
        "googleapis.com",
        "gstatic.com",
        "googleusercontent.com",
        "oauth.yandex.ru",
        "passport.yandex.ru",
        "login.yandex.ru",
        "oauth.yandex.com",
        "passport.yandex.com",
        "login.yandex.com"
    )

    // Matches google.com, accounts.google.sk, www.google.co.uk, google.com.ua, gds.google.com, etc.
    // Needed because Google sign-in / CheckCookie / SetSID / Home Address ("Skip") bounce through
    // google.com and regional google.<ccTLD> domains before returning to m.youtube.com.
    private val GOOGLE_DOMAIN_REGEX =
        Regex("""^(?:[a-z0-9-]+\.)*google\.(?:com|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2,3})$""")

    /**
     * Extracts the first valid YouTube URL from arbitrary shared text (such as the
     * Android YouTube app's "Share" intent) and normalizes it to `https://m.youtube.com/...`.
     */
    fun extractAndNormalize(sharedTextOrUrl: String?): String? {
        if (sharedTextOrUrl.isNullOrBlank()) return null
        val match = URL_EXTRACT_REGEX.find(sharedTextOrUrl) ?: return null
        val rawUrl = match.value.trimEnd('.', ',', ';', ')', ']')
        return normalizeToMobileUrl(rawUrl)
    }

    /**
     * Converts desktop `www.youtube.com` or short `youtu.be` URLs into clean `m.youtube.com` URLs
     * while preserving video ID, timestamp (`t`), and playlist (`list`).
     */
    fun normalizeToMobileUrl(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host !in YOUTUBE_HOSTS) return null

        val path = uri.rawPath.orEmpty()
        val query = parseQueryParams(uri.rawQuery)

        if (host == "youtu.be" || host == "www.youtu.be") {
            val videoId = path.trim('/').substringBefore('/')
            if (videoId.isBlank()) return MOBILE_YOUTUBE_HOME
            return buildWatchUrl(videoId, query["t"], query["list"])
        }

        if (path.startsWith("/shorts/")) {
            val shortId = path.removePrefix("/shorts/").substringBefore('/')
            if (shortId.isNotBlank()) {
                return "https://m.youtube.com/shorts/${encode(shortId)}"
            }
        }

        if (path.startsWith("/live/")) {
            val liveId = path.removePrefix("/live/").substringBefore('/')
            if (liveId.isNotBlank()) {
                return buildWatchUrl(liveId, query["t"], query["list"])
            }
        }

        if (path.startsWith("/watch")) {
            val videoId = query["v"]
            if (!videoId.isNullOrBlank()) {
                return buildWatchUrl(videoId, query["t"], query["list"])
            }
        }

        val normalizedPath = if (path.isBlank()) "/" else path
        val normalizedQuery = uri.rawQuery?.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
        return "https://m.youtube.com$normalizedPath$normalizedQuery"
    }

    fun isVideoPage(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (host !in YOUTUBE_HOSTS) return false
        val path = uri.rawPath.orEmpty()
        return path.startsWith("/watch") || path.startsWith("/shorts/") || path.startsWith("/live/")
    }

    /** Video id of a regular video link (`/watch?v=` or `youtu.be/`), or null for any other page. */
    fun watchVideoId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (host !in YOUTUBE_HOSTS) return null
        val path = uri.rawPath.orEmpty()
        val id = when {
            host.endsWith("youtu.be") -> path.trim('/').substringBefore('/')
            path == "/watch" -> parseQueryParams(uri.rawQuery)["v"]
            else -> null
        }
        return id?.takeIf { it.isNotBlank() }
    }

    /** Link that reopens [videoId] at [positionSec], keeping the playlist of [currentUrl]. */
    fun watchUrlAt(currentUrl: String, videoId: String, positionSec: Int): String {
        val query = parseQueryParams(runCatching { URI(currentUrl).rawQuery }.getOrNull())
        return buildWatchUrl(videoId, positionSec.takeIf { it > 0 }?.let { "${it}s" }, query["list"])
    }

    fun isMusicHost(url: String?): Boolean =
        runCatching { URI(url.orEmpty()).host?.lowercase() == "music.youtube.com" }.getOrDefault(false)

    fun isYouTubeHost(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { URI(url).host?.lowercase()?.trimEnd('.') }.getOrNull() ?: return false
        return host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be"
    }

    /**
     * Restricts VOT script injection to actual YouTube watch/browse origins,
     * skipping consent/account subdomains.
     */
    fun isVotTargetHost(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { URI(url).host?.lowercase()?.trimEnd('.') }.getOrNull() ?: return false
        return host == "youtube.com" ||
            host == "m.youtube.com" ||
            host == "www.youtube.com" ||
            host == "music.youtube.com"
    }

    fun shouldOpenInsideApp(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (isGoogleDomain(host)) return true
        return IN_APP_ALLOWED_SUFFIXES.any { allowed ->
            host == allowed || host.endsWith(".$allowed")
        }
    }

    fun isGoogleDomain(host: String): Boolean {
        val normalized = host.lowercase().trimEnd('.')
        return GOOGLE_DOMAIN_REGEX.matches(normalized)
    }

    /**
     * Removes WebView-only tokens (`; wv`, `Version/4.0`) from the device's real Chromium UA
     * so mobile YouTube renders full features and Google sign-in does not reject with 403 disallowed_useragent.
     */
    fun buildMobileChromeUserAgent(defaultWebViewUa: String): String {
        if (defaultWebViewUa.isBlank()) {
            return "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        }
        return defaultWebViewUa
            .replace("; wv)", ")")
            .replace("; wv;", ";")
            .replace(Regex("""Version/\d+\.\d+\s*"""), "")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
    }

    private fun buildWatchUrl(videoId: String, timestamp: String?, playlist: String?): String {
        val params = mutableListOf("v=${encode(videoId)}")
        if (!playlist.isNullOrBlank()) params += "list=${encode(playlist)}"
        if (!timestamp.isNullOrBlank()) params += "t=${encode(timestamp)}"
        return "https://m.youtube.com/watch?${params.joinToString("&")}"
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val key = decode(pair.substring(0, idx))
                val value = decode(pair.substring(idx + 1))
                result[key] = value
            }
        }
        return result
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun encode(value: String): String =
        runCatching { URLEncoder.encode(value, "UTF-8") }.getOrDefault(value)
}
