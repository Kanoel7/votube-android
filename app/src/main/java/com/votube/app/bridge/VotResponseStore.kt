package com.votube.app.bridge

import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe ephemeral storage for binary HTTP response payloads transferred
 * from OkHttp to the WebView JS bridge in chunks, avoiding CSP restrictions
 * and evaluateJavascript argument size limits.
 */
class VotResponseStore(
    private val ttlMs: Long = 60_000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private data class Entry(
        val bytes: ByteArray,
        val createdAtMs: Long
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    fun put(bytes: ByteArray): String {
        pruneExpired()
        val id = UUID.randomUUID().toString()
        entries[id] = Entry(bytes = bytes, createdAtMs = clock())
        return id
    }

    fun readChunkBase64(id: String, offset: Int, maxLength: Int): String {
        val entry = entries[id] ?: return ""
        val bytes = entry.bytes
        if (offset < 0 || offset >= bytes.size || maxLength <= 0) {
            return ""
        }
        val length = minOf(maxLength, bytes.size - offset)
        val slice = bytes.copyOfRange(offset, offset + length)
        return Base64.getEncoder().encodeToString(slice)
    }

    fun readChunkBytes(id: String, offset: Int, maxLength: Int): ByteArray {
        val entry = entries[id] ?: return ByteArray(0)
        val bytes = entry.bytes
        if (offset < 0 || offset >= bytes.size || maxLength <= 0) {
            return ByteArray(0)
        }
        val length = minOf(maxLength, bytes.size - offset)
        return bytes.copyOfRange(offset, offset + length)
    }

    fun release(id: String) {
        entries.remove(id)
    }

    fun size(): Int = entries.size

    fun clear() {
        entries.clear()
    }

    fun pruneExpired() {
        val now = clock()
        entries.entries.removeIf { (_, entry) -> now - entry.createdAtMs > ttlMs }
    }
}
