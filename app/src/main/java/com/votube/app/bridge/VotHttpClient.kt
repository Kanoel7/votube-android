package com.votube.app.bridge

import okhttp3.Call
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

interface VotCookieProvider {
    fun getCookie(url: String): String?
    fun setCookie(url: String, setCookieHeader: String)
}

object NoOpCookieProvider : VotCookieProvider {
    override fun getCookie(url: String): String? = null
    override fun setCookie(url: String, setCookieHeader: String) = Unit
}

data class VotHttpRequest(
    val id: String,
    val url: String,
    val method: String,
    val headers: Map<String, String>,
    val bodyType: String,
    val bodyData: String,
    val timeoutMs: Long,
    val redirect: String,
    val anonymous: Boolean = false
)

data class VotHttpResult(
    val id: String,
    val outcome: String, // "load", "error", "timeout", "abort"
    val status: Int = 0,
    val statusText: String = "",
    val finalUrl: String = "",
    val responseHeaders: String = "",
    val responseId: String = "",
    val bodyLength: Int = 0,
    val error: String = ""
)

/**
 * Native HTTP transport for GM_xmlhttpRequest powered by OkHttp.
 * Enforces an explicit domain allowlist matching VOT's @connect rules and
 * forwards WebView cookies when `anonymous == false` so YouTube SABR/ABR
 * audio extraction works with the user's signed-in session.
 */
class VotHttpClient(
    private val responseStore: VotResponseStore,
    private val cookieProvider: VotCookieProvider = NoOpCookieProvider,
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val inFlightCalls = ConcurrentHashMap<String, Call>()

    fun execute(req: VotHttpRequest): VotHttpResult {
        val parsedUrl = req.url.toHttpUrlOrNull()
            ?: return VotHttpResult(id = req.id, outcome = "error", error = "Invalid URL: ${req.url}")

        if (parsedUrl.scheme != "https" || parsedUrl.port != 443) {
            return VotHttpResult(id = req.id, outcome = "error", error = "Unsupported scheme: ${parsedUrl.scheme}")
        }

        if (!isHostAllowed(parsedUrl.host)) {
            return VotHttpResult(
                id = req.id,
                outcome = "error",
                error = "Host not in VOT @connect allowlist: ${parsedUrl.host}"
            )
        }

        val followRedirects = req.redirect != "manual"
        val callClient = baseClient.newBuilder()
            .followRedirects(followRedirects)
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (!request.url.isHttps || request.url.port != 443 || !isHostAllowed(request.url.host)) {
                    throw IOException("Untrusted redirect")
                }
                val safe = if (request.url.host != parsedUrl.host) {
                    request.newBuilder().removeHeader("Cookie").removeHeader("Authorization").build()
                } else request
                chain.proceed(safe)
            }
            .apply {
                if (req.timeoutMs > 0) {
                    callTimeout(req.timeoutMs, TimeUnit.MILLISECONDS)
                } else {
                    callTimeout(0, TimeUnit.MILLISECONDS)
                }
            }
            .build()

        val headersBuilder = Headers.Builder()
        var explicitContentType: String? = null
        val useCookies = !req.anonymous && parsedUrl.host in setOf("www.youtube.com", "m.youtube.com") &&
            (parsedUrl.encodedPath == "/tv" || parsedUrl.encodedPath.startsWith("/youtubei/"))
        req.headers.forEach { (k, v) ->
            if (k.equals("Content-Type", ignoreCase = true)) {
                explicitContentType = v
            }
            if (k.lowercase() in setOf("cookie", "host", "content-length", "transfer-encoding")) return@forEach
            runCatching { headersBuilder.addUnsafeNonAscii(k, v) }
                .onFailure { runCatching { headersBuilder.add(k, v) } }
        }

        if (useCookies) {
            val cookie = runCatching { cookieProvider.getCookie(req.url) }.getOrNull()
            if (!cookie.isNullOrBlank()) {
                runCatching { headersBuilder.addUnsafeNonAscii("Cookie", cookie) }
            }
        }

        val method = req.method.uppercase().ifBlank { "GET" }
        val requestBody = buildRequestBody(method, req.bodyType, req.bodyData, explicitContentType)

        val okReq = Request.Builder()
            .url(parsedUrl)
            .headers(headersBuilder.build())
            .method(method, requestBody)
            .build()

        val call = callClient.newCall(okReq)
        inFlightCalls[req.id] = call

        return try {
            call.execute().use { response ->
                val finalUrlStr = response.request.url.toString()
                if (useCookies && response.request.url.host == parsedUrl.host) {
                    response.headers.values("Set-Cookie").forEach { setCookie ->
                        runCatching { cookieProvider.setCookie(finalUrlStr, setCookie) }
                    }
                }
                val rawBytes = response.body?.bytes() ?: ByteArray(0)
                val responseId = if (rawBytes.isNotEmpty()) responseStore.put(rawBytes) else ""
                val rawHeaders = buildResponseHeadersString(response.headers)
                VotHttpResult(
                    id = req.id,
                    outcome = "load",
                    status = response.code,
                    statusText = response.message,
                    finalUrl = finalUrlStr,
                    responseHeaders = rawHeaders,
                    responseId = responseId,
                    bodyLength = rawBytes.size
                )
            }
        } catch (e: IOException) {
            when {
                call.isCanceled() -> VotHttpResult(id = req.id, outcome = "abort", error = "Aborted")
                e is SocketTimeoutException || (e is InterruptedIOException && e.message?.contains("timeout", true) == true) ->
                    VotHttpResult(id = req.id, outcome = "timeout", error = "Timeout")
                else -> VotHttpResult(id = req.id, outcome = "error", error = e.message ?: "Network error")
            }
        } catch (e: Exception) {
            VotHttpResult(id = req.id, outcome = "error", error = e.message ?: "Unexpected error")
        } finally {
            inFlightCalls.remove(req.id)
        }
    }

    fun abort(requestId: String) {
        inFlightCalls.remove(requestId)?.cancel()
    }

    fun abortAll() {
        inFlightCalls.values.forEach { runCatching { it.cancel() } }
        inFlightCalls.clear()
    }

    private fun buildRequestBody(
        method: String,
        bodyType: String,
        bodyData: String,
        contentType: String?
    ): RequestBody? {
        val mediaType = contentType?.toMediaTypeOrNull()
        val hasBody = bodyType != "none"
        val methodAllowsBody = method !in setOf("GET", "HEAD")

        if (!methodAllowsBody) return null
        if (!hasBody) {
            return if (method in setOf("POST", "PUT", "PATCH")) {
                ByteArray(0).toRequestBody(mediaType)
            } else {
                null
            }
        }

        return when (bodyType) {
            "base64" -> {
                val bytes = Base64.getDecoder().decode(bodyData)
                bytes.toRequestBody(mediaType)
            }
            else -> bodyData.toByteArray(Charsets.UTF_8).toRequestBody(mediaType)
        }
    }

    private fun buildResponseHeadersString(headers: Headers): String {
        val sb = StringBuilder()
        for (i in 0 until headers.size) {
            val name = headers.name(i)
            val value = headers.value(i)
            if (value.isNotEmpty() && !name.equals("Set-Cookie", ignoreCase = true)) {
                sb.append(name).append(": ").append(value).append("\r\n")
            }
        }
        return sb.toString()
    }

    companion object {
        // Matches @connect entries from official ilyhalight/voice-over-translation userscript
        // plus YouTube/Google static media hosts needed for client-side audio extraction (SABR/ABR).
        private val ALLOWED_SUFFIXES = listOf(
            "yandex.ru",
            "yandex.net",
            "yandex.com",
            "youtube.com",
            "youtu.be",
            "yt.be",
            "ytimg.com",
            "googlevideo.com",
            "googleapis.com",
            "googleusercontent.com",
            "google.com",
            "githubusercontent.com",
            "github.com",
            "toil.cc",
            "vtrans.eu.cc",
            "eu.cc",
            "workers.dev",
            "onrender.com",
            "cloudflare-dns.com",
            "fonts.googleapis.com",
            "fonts.gstatic.com",
            "fonts.google.com",
            "nirel.cc",
            "sponsor.ajay.app"
        )

        fun isHostAllowed(host: String): Boolean {
            val normalized = host.lowercase().trimEnd('.')
            return ALLOWED_SUFFIXES.any { allowed ->
                normalized == allowed || normalized.endsWith(".$allowed")
            }
        }
    }
}
