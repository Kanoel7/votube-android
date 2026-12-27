package com.votube.app

import com.votube.app.bridge.VotResponseStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64

class VotResponseStoreTest {

    @Test
    fun chunksAndReassemblesBinaryPayloadExactly() {
        val store = VotResponseStore(ttlMs = 60_000L)
        val payload = ByteArray(10_000) { i -> (i * 31 and 0xFF).toByte() }
        val id = store.put(payload)

        val reassembled = ByteArrayOutputStream()
        var offset = 0
        while (offset < payload.size) {
            val b64 = store.readChunkBase64(id, offset, 2048)
            val chunk = Base64.getDecoder().decode(b64)
            reassembled.write(chunk)
            offset += chunk.size
        }
        assertArrayEquals(payload, reassembled.toByteArray())

        store.release(id)
        assertEquals(0, store.size())
        assertEquals("", store.readChunkBase64(id, 0, 100))
    }

    @Test
    fun prunesExpiredEntriesAutomatically() {
        var now = 1_000L
        val store = VotResponseStore(ttlMs = 5_000L, clock = { now })
        val firstId = store.put("hello".toByteArray())
        assertEquals(1, store.size())

        now = 7_000L
        store.put("world".toByteArray())
        assertEquals(1, store.size())
        assertEquals("", store.readChunkBase64(firstId, 0, 10))
    }
}
