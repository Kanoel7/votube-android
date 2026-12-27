package com.votube.app

import com.votube.app.bridge.VotHttpClient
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
