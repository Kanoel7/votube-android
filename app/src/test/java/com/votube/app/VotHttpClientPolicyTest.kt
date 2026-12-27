package com.votube.app

import com.votube.app.bridge.VotCookieProvider
import com.votube.app.bridge.VotHttpClient
import com.votube.app.bridge.VotHttpRequest
import com.votube.app.bridge.VotResponseStore
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VotHttpClientPolicyTest {

    @Test
    fun allowsOfficialVotConnectHosts() {
        assertTrue(VotHttpClient.isHostAllowed("api.browser.yandex.ru"))
        assertTrue(VotHttpClient.isHostAllowed("vtrans.s3-private.mds.yandex.net"))
        assertTrue(VotHttpClient.isHostAllowed("raw.githubusercontent.com"))
        assertTrue(VotHttpClient.isHostAllowed("vot-worker.vtrans.eu.cc"))
        assertTrue(VotHttpClient.isHostAllowed("rr1---sn-abcd.googlevideo.com"))
        assertTrue(VotHttpClient.isHostAllowed("cloudflare-dns.com"))
        assertTrue(VotHttpClient.isHostAllowed("sponsor.ajay.app"))
    }

    @Test
    fun onlyTrustedYouTubeEndpointsReceiveSessionCookies() {
        val sent = mutableListOf<String?>()
        val provider = object : VotCookieProvider {
            override fun getCookie(url: String) = "test=value"
            override fun setCookie(url: String, setCookieHeader: String) = Unit
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            sent.add(chain.request().header("Cookie"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").header("Set-Cookie", "hidden=value")
                .body("ok".toResponseBody()).build()
        }.build()
        val http = VotHttpClient(VotResponseStore(), provider, client)
        fun request(url: String, anonymous: Boolean = false) = http.execute(
            VotHttpRequest("id", url, "GET", mapOf("Cookie" to "override"), "none", "", 1000, "follow", anonymous)
        )
        assertEquals("error", request("http://www.youtube.com/tv").outcome)
        assertEquals("error", request("https://www.youtube.com:8443/tv").outcome)
        assertFalse(request("https://www.youtube.com/tv").responseHeaders.contains("hidden"))
        request("https://www.youtube.com/tv", true)
        request("https://sponsor.ajay.app/api/skipSegments/1234")
        request("https://accounts.google.com/")
        assertEquals(listOf("test=value", null, null, null), sent)
    }

    @Test
    fun blocksDisallowedAndLookalikeHosts() {
        assertFalse(VotHttpClient.isHostAllowed("evil-yandex.ru"))
        assertFalse(VotHttpClient.isHostAllowed("yandex.ru.attacker.com"))
        assertFalse(VotHttpClient.isHostAllowed("127.0.0.1"))
        assertFalse(VotHttpClient.isHostAllowed("localhost"))
        assertFalse(VotHttpClient.isHostAllowed("example.com"))
    }
}
