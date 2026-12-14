package com.novaprofiles.app.util

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.Authenticator
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URL
import java.util.Base64

/**
 * Service workers run in a realm the document-start script never
 * reaches: a site can read the real cores, language and timezone
 * from inside its service worker while the page itself looks
 * spoofed. The worker script is fetched here — through the
 * profile proxy, with the profile cookies — and the spoof prelude
 * is prepended, so the worker realm tells the same story as the
 * page. Any failure returns null and the WebView loads the
 * original script untouched: a working site beats a spoofed one.
 */
object ServiceWorkerSpoof {

    private const val MAX_SCRIPT_BYTES = 5 * 1024 * 1024

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val profile = NovaProfileSession.currentProfile() ?: return null
        if (request.method != "GET") return null
        val dest = request.requestHeaders["Sec-Fetch-Dest"]
            ?: request.requestHeaders["sec-fetch-dest"]
        if (dest != "serviceworker") return null
        val url = request.url?.toString() ?: return null
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        val previousAuthenticator = Authenticator.getDefault()
        return try {
            fetchAndPrepend(url, request, profile)
        } catch (e: Exception) {
            null
        } finally {
            // The SOCKS5 Authenticator is process-wide; hand the
            // previous one back so nothing else inherits ours.
            Authenticator.setDefault(previousAuthenticator)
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
        connection.instanceFollowRedirects = true
        for ((name, value) in request.requestHeaders) {
            if (!name.equals("Host", ignoreCase = true)) {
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
        val body = connection.inputStream.use { it.readBytes() }
        connection.disconnect()
        if (body.size > MAX_SCRIPT_BYTES) return null
        val prelude = FingerprintJs.serviceWorkerPrelude(profile)
        val script = prelude + "\n" + String(body, Charsets.UTF_8)
        return WebResourceResponse(
            "application/javascript",
            "utf-8",
            ByteArrayInputStream(script.toByteArray(Charsets.UTF_8))
        )
    }

    private fun openConnection(
        url: String,
        profile: com.novaprofiles.app.data.Profile
    ): HttpURLConnection {
        if (profile.proxyMode == "NONE" || profile.proxyHost.isBlank()) {
            return URL(url).openConnection() as HttpURLConnection
        }
        val type = if (profile.proxyMode == "SOCKS5") Proxy.Type.SOCKS else Proxy.Type.HTTP
        val proxy = Proxy(type, InetSocketAddress(profile.proxyHost, profile.proxyPort))
        if (profile.proxyMode == "SOCKS5" && profile.proxyUser.isNotBlank()) {
            // SOCKS5 credentials travel through the process-wide
            // Authenticator; answer only for this profile's proxy.
            val host = profile.proxyHost
            val user = profile.proxyUser
            val pass = profile.proxyPass
            Authenticator.setDefault(object : Authenticator() {
                override fun getPasswordAuthentication(): PasswordAuthentication? {
                    return if (requestingHost == host) {
                        PasswordAuthentication(user, pass.toCharArray())
                    } else {
                        null
                    }
                }
            })
        }
        return URL(url).openConnection(proxy) as HttpURLConnection
    }
}
