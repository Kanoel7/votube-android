package com.votube.app

import com.votube.app.updater.AppUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun comparesSemanticVersionsAccurately() {
        assertTrue(AppUpdater.isNewerVersion("1.1.0", "1.0.1"))
        assertTrue(AppUpdater.isNewerVersion("v1.2.0", "1.1.9"))
        assertTrue(AppUpdater.isNewerVersion("2.0.0", "1.9.9"))
        assertFalse(AppUpdater.isNewerVersion("1.1.0", "1.1.0"))
        assertFalse(AppUpdater.isNewerVersion("1.0.9", "1.1.0"))
        assertFalse(AppUpdater.isNewerVersion("v1.1.0", "1.1.0-debug"))
    }

    @Test
    fun parsesGitHubReleaseJsonAndFindsApkAsset() {
        val sampleJson = """
            {
              "tag_name": "v1.2.0",
              "draft": false,
              "html_url": "https://github.com/Kanoel7/votube-android/releases/tag/v1.2.0",
              "body": "Improved portrait VOT menu and background audio.",
              "assets": [
                {
                  "name": "checksums.txt",
                  "browser_download_url": "https://github.com/Kanoel7/votube-android/releases/download/v1.2.0/checksums.txt"
                },
                {
                  "name": "VOTube-v1.2.0.apk",
                  "browser_download_url": "https://github.com/Kanoel7/votube-android/releases/download/v1.2.0/VOTube-v1.2.0.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdater.parseReleaseApiJson(sampleJson)
        assertNotNull(parsed)
        assertEquals("1.2.0", parsed!!.versionName)
        assertEquals("VOTube-v1.2.0.apk", parsed.apkFileName)
        assertTrue(parsed.apkDownloadUrl.endsWith("/VOTube-v1.2.0.apk"))
    }

    @Test
    fun ignoresDraftReleasesOrReleasesWithoutApk() {
        val draftJson = """{"tag_name":"v2.0.0","draft":true,"assets":[{"name":"app.apk","browser_download_url":"https://example.com/a.apk"}]}"""
        assertNull(AppUpdater.parseReleaseApiJson(draftJson))

        val noApkJson = """{"tag_name":"v2.0.0","draft":false,"assets":[{"name":"notes.txt","browser_download_url":"https://example.com/n.txt"}]}"""
        assertNull(AppUpdater.parseReleaseApiJson(noApkJson))
    }
}
