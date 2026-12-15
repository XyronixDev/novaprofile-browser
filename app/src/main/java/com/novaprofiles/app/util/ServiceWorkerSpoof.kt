package com.novaprofiles.app.util

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URL
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.GZIPInputStream

/**
 * Service workers run in a realm the document-start script never
 * reaches: a site can read the real cores, language and timezone
 * from inside its service worker while the page itself looks
 * spoofed. The worker script is fetched here — through the
 * profile proxy, with the profile cookies — and the spoof prelude
 * is prepended, so the worker realm tells the same story as the
 * page. Any failure returns null and the WebView loads the
 * original script untouched: a working site beats a spoofed one.
 *
 * Service worker script requests never reach the WebViewClient
 * callbacks; Chromium routes them to the ServiceWorkerClient
 * instead, so the hook lives in BrowserServiceWorkerClient (the
 * WebViewClient call is kept as a harmless fallback).
 */
object ServiceWorkerSpoof {

    private const val MAX_SCRIPT_BYTES = 5 * 1024 * 1024

    /** Worker scripts spoofed since process start (lab proof). */
    @Volatile
    var spoofedCount: Int = 0
        private set

    // Android has no Authenticator.getDefault(), and the proxy
    // health checks install their own default Authenticator and
    // clear it afterwards. A one-time install here would be
    // silently removed by the first health check, so the
    // delegating Authenticator is reinstalled on every fetch and
    // answers only while a worker fetch is in flight.
    @Volatile
    private var activeAuth: Pair<String, PasswordAuthentication>? = null

    // Serializes worker fetches so the shared Authenticator slot
    // can never answer for the wrong proxy.
    private val fetchLock = Any()

    private fun installAuthenticator() {
        Authenticator.setDefault(object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication? {
                val active = activeAuth ?: return null
                return if (requestingHost == active.first) active.second else null
            }
        })
    }

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val profile = NovaProfileSession.currentProfile() ?: return null
        if (request.method != "GET") return null
        val dest = request.requestHeaders["Sec-Fetch-Dest"]
            ?: request.requestHeaders["sec-fetch-dest"]
        val workerScript = request.requestHeaders["Service-Worker"]
            ?: request.requestHeaders["service-worker"]
        if (dest != "serviceworker" && workerScript != "script") return null
        val url = request.url?.toString() ?: return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        // A proxied profile with no usable proxy must never fetch
        // direct: returning null lets the WebView load the script
        // through the kill-switch dead end instead.
        if (profile.proxyMode != "NONE" &&
            (profile.proxyHost.isBlank() || profile.proxyPort !in 1..65535)
        ) {
            return null
        }
        return synchronized(fetchLock) {
            try {
                val response = fetchAndPrepend(url, request, profile)
                if (response != null) spoofedCount++
                response
            } catch (e: Exception) {
                null
            } finally {
                activeAuth = null
            }
        }
    }

    private fun fetchAndPrepend(
        url: String,
        request: WebResourceRequest,
        profile: com.novaprofiles.app.data.Profile
    ): WebResourceResponse? {
        val connection = openConnection(url, profile)
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        // A redirect changes which script URL the scope rules see;
        // let Chromium follow it itself (unspoofed) rather than
        // guess here.
        connection.instanceFollowRedirects = false
        for ((name, value) in request.requestHeaders) {
            // Accept-Encoding is left to HttpURLConnection so the
            // body arrives decompressed; Cookie is set below.
            if (!name.equals("Host", ignoreCase = true) &&
                !name.equals("Accept-Encoding", ignoreCase = true) &&
                !name.equals("Cookie", ignoreCase = true) &&
                !name.equals("Content-Length", ignoreCase = true) &&
                !name.equals("Connection", ignoreCase = true)
            ) {
                connection.setRequestProperty(name, value)
            }
        }
        NovaProfileSession.profileUserAgent()?.let {
            connection.setRequestProperty("User-Agent", it)
        }
        CookieManager.getInstance().getCookie(url)?.let {
            connection.setRequestProperty("Cookie", it)
        }
        if (profile.proxyMode == "HTTP" && profile.proxyUser.isNotBlank()) {
            val credentials = Base64.getEncoder().encodeToString(
                "${profile.proxyUser}:${profile.proxyPass}".toByteArray()
            )
            connection.setRequestProperty("Proxy-Authorization", "Basic $credentials")
        }
        if (connection.responseCode != HttpURLConnection.HTTP_OK) {
            connection.disconnect()
            return null
        }
        val body = readCapped(connection) ?: run {
            connection.disconnect()
            return null
        }
        val headers = responseHeaders(connection)
        val charset = charsetOf(connection.contentType)
        connection.disconnect()
        var script = String(body, charset).removePrefix("\uFEFF")
        // A leading "use strict" only counts as a directive in
        // first position; keep it first so the script keeps the
        // mode it was written for.
        val strict = strictDirective(script)
        if (strict != null) {
            script = script.substring(strict.length)
        }
        val prelude = FingerprintJs.serviceWorkerPrelude(profile)
        val combined = (if (strict != null) strict + "\n" else "") + prelude + "\n" + script
        return WebResourceResponse(
            "application/javascript",
            "utf-8",
            HttpURLConnection.HTTP_OK,
            "OK",
            headers,
            ByteArrayInputStream(combined.toByteArray(Charsets.UTF_8))
        )
    }

    private fun readCapped(connection: HttpURLConnection): ByteArray? {
        val raw: InputStream = connection.inputStream
        val stream: InputStream =
            if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
                GZIPInputStream(raw)
            } else {
                raw
            }
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_SCRIPT_BYTES) return null
            }
            return out.toByteArray()
        }
    }

    // Scope and caching rules ride on the original headers
    // (Service-Worker-Allowed above all), so they are carried
    // over; framing headers describe the old body and are dropped.
    private fun responseHeaders(connection: HttpURLConnection): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        for ((name, values) in connection.headerFields) {
            if (name == null || values.isNullOrEmpty()) continue
            if (name.equals("Content-Length", ignoreCase = true) ||
                name.equals("Content-Encoding", ignoreCase = true) ||
                name.equals("Transfer-Encoding", ignoreCase = true) ||
                name.equals("Connection", ignoreCase = true) ||
                name.equals("Content-Type", ignoreCase = true)
            ) {
                continue
            }
            headers[name] = values.joinToString(", ")
        }
        return headers
    }

    private fun charsetOf(contentType: String?): Charset {
        val name = contentType
            ?.substringAfter("charset=", "")
            ?.substringBefore(';')
            ?.trim()
            ?.trim('"')
        if (name.isNullOrBlank()) return Charsets.UTF_8
        return try {
            Charset.forName(name)
        } catch (e: Exception) {
            Charsets.UTF_8
        }
    }

    private fun strictDirective(script: String): String? {
        val trimmed = script.trimStart()
        val offset = script.length - trimmed.length
        for (quote in listOf("\"use strict\"", "'use strict'")) {
            if (trimmed.startsWith(quote)) {
                var end = offset + quote.length
                if (end < script.length && script[end] == ';') end++
                return script.substring(0, end)
            }
        }
        return null
    }

    private fun openConnection(
        url: String,
        profile: com.novaprofiles.app.data.Profile
    ): HttpURLConnection {
        if (profile.proxyMode == "NONE") {
            return URL(url).openConnection() as HttpURLConnection
        }
        val type = if (profile.proxyMode == "SOCKS5") Proxy.Type.SOCKS else Proxy.Type.HTTP
        val proxy = Proxy(type, InetSocketAddress(profile.proxyHost, profile.proxyPort))
        if (profile.proxyUser.isNotBlank()) {
            installAuthenticator()
            activeAuth = profile.proxyHost to PasswordAuthentication(
                profile.proxyUser, profile.proxyPass.toCharArray()
            )
        }
        return URL(url).openConnection(proxy) as HttpURLConnection
    }
}
