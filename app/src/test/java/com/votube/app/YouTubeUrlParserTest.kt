package com.votube.app

import com.votube.app.util.YouTubeUrlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeUrlParserTest {

    @Test
    fun extractsAndNormalizesYoutuBeShareTextWithTimestamp() {
        val shared = "Look at this cool talk: https://youtu.be/dQw4w9WgXcQ?t=42&si=abc123"
        val normalized = YouTubeUrlParser.extractAndNormalize(shared)
        assertEquals("https://m.youtube.com/watch?v=dQw4w9WgXcQ&t=42", normalized)
    }

    @Test
    fun normalizesDesktopWatchUrlWithPlaylistAndTimestamp() {
        val url = "https://www.youtube.com/watch?v=abc_123-XYZ&list=PL999&t=120s"
        assertEquals(
            "https://m.youtube.com/watch?v=abc_123-XYZ&list=PL999&t=120s",
            YouTubeUrlParser.normalizeToMobileUrl(url)
        )
    }

    @Test
    fun normalizesShortsAndLiveUrls() {
        assertEquals(
            "https://m.youtube.com/shorts/shortId123",
            YouTubeUrlParser.normalizeToMobileUrl("https://www.youtube.com/shorts/shortId123?feature=share")
        )
        assertEquals(
            "https://m.youtube.com/watch?v=liveId789&t=10",
            YouTubeUrlParser.normalizeToMobileUrl("https://www.youtube.com/live/liveId789?t=10")
        )
    }

    @Test
    fun rejectsNonYouTubeUrls() {
        assertNull(YouTubeUrlParser.extractAndNormalize("Check https://example.com/watch?v=123"))
        assertNull(YouTubeUrlParser.normalizeToMobileUrl("javascript:alert(1)"))
    }

    @Test
    fun detectsVideoPagesAndAllowedInAppHosts() {
        assertTrue(YouTubeUrlParser.isVideoPage("https://m.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(YouTubeUrlParser.isVideoPage("https://m.youtube.com/shorts/abc123"))
        assertFalse(YouTubeUrlParser.isVideoPage("https://m.youtube.com/"))
        assertTrue(YouTubeUrlParser.shouldOpenInsideApp("https://accounts.google.com/v3/signin"))
        assertTrue(YouTubeUrlParser.shouldOpenInsideApp("https://www.google.com/CheckCookie?continue=https://m.youtube.com"))
        assertTrue(YouTubeUrlParser.shouldOpenInsideApp("https://accounts.google.sk/accounts/SetSID?ssdc=1"))
        assertTrue(YouTubeUrlParser.shouldOpenInsideApp("https://www.google.com.ua/accounts/SetOSID"))
        assertTrue(YouTubeUrlParser.shouldOpenInsideApp("https://accounts.google.co.uk/ServiceLogin"))
        assertTrue(YouTubeUrlParser.shouldOpenInsideApp("https://gds.google.com/web/homeaddress"))
        assertTrue(YouTubeUrlParser.shouldOpenInsideApp("https://oauth.yandex.ru/authorize"))
        assertFalse(YouTubeUrlParser.shouldOpenInsideApp("https://evil-google.com/phish"))
        assertFalse(YouTubeUrlParser.shouldOpenInsideApp("https://google.com.attacker.org/phish"))
        assertFalse(YouTubeUrlParser.shouldOpenInsideApp("https://malicious.example.org/phish"))

        assertTrue(YouTubeUrlParser.isVotTargetHost("https://m.youtube.com/watch?v=123"))
        assertTrue(YouTubeUrlParser.isVotTargetHost("https://www.youtube.com/watch?v=123"))
        assertFalse(YouTubeUrlParser.isVotTargetHost("https://consent.youtube.com/d"))
        assertFalse(YouTubeUrlParser.isVotTargetHost("https://accounts.youtube.com/"))
    }

    @Test
    fun stripsWebViewTokensFromChromeUserAgent() {
        val raw = "Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP2A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36"
        val cleaned = YouTubeUrlParser.buildMobileChromeUserAgent(raw)
        assertFalse(cleaned.contains("; wv"))
        assertFalse(cleaned.contains("Version/4.0"))
        assertTrue(cleaned.contains("Chrome/131.0.6778.135 Mobile Safari/537.36"))
    }

    @Test
    fun watchVideoId_readsVideoLinksOnly() {
        assertEquals("abc", YouTubeUrlParser.watchVideoId("https://m.youtube.com/watch?v=abc&t=5s#bottom-sheet"))
        assertEquals("abc", YouTubeUrlParser.watchVideoId("https://youtu.be/abc?si=x"))
        for (other in listOf(null, "", "about:blank", "https://m.youtube.com/", "https://m.youtube.com/shorts/abc",
            "https://m.youtube.com/@channel", "https://m.youtube.com/watch", "https://example.com/watch?v=abc")) {
            assertEquals(other, null, YouTubeUrlParser.watchVideoId(other))
        }
    }

    @Test
    fun watchUrlAt_keepsPlaylist_andReplacesPosition() {
        assertEquals(
            "https://m.youtube.com/watch?v=new&list=PL1&t=75s",
            YouTubeUrlParser.watchUrlAt("https://m.youtube.com/watch?v=old&list=PL1&t=3s", "new", 75)
        )
        assertEquals("https://m.youtube.com/watch?v=a", YouTubeUrlParser.watchUrlAt("", "a", 0))
    }
}
