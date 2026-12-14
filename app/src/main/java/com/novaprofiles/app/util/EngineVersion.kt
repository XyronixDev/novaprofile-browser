package com.novaprofiles.app.util

import android.content.Context
import androidx.webkit.WebViewCompat

/**
 * The Chrome major version of the phone's real WebView engine.
 *
 * The profile UA used to claim a fixed Chrome version while the
 * engine underneath could be newer or older — the TLS stack, the
 * JS feature set and the Sec-CH-UA full-version list all come from
 * the real engine, so a checker comparing them against the UA
 * header sees two different browsers. Syncing the UA's Chrome
 * version to the engine's own major makes the header, the JS
 * navigator.userAgent and the brand hints tell one story.
 */
object EngineVersion {

    @Volatile
    private var cachedMajor: Int? = null

    /** Engine Chrome major (e.g. 131), or null when unknown. */
    fun chromeMajor(context: Context): Int? {
        cachedMajor?.let { return it }
        val major = try {
            WebViewCompat.getCurrentWebViewPackage(context)
                ?.versionName
                ?.substringBefore('.')
                ?.toIntOrNull()
        } catch (e: Exception) {
            null
        }
        if (major != null && major in 80..300) {
            cachedMajor = major
            return major
        }
        return null
    }

    private val chromeToken = Regex("""Chrome/\d+\.\d+\.\d+\.\d+""")

    /**
     * Rewrite a UA's Chrome version to the engine major. UAs with
     * no Chrome token (Firefox, Safari presets) pass through
     * untouched, as does everything when the engine is unknown.
     */
    fun syncUa(userAgent: String, engineMajor: Int?): String {
        if (engineMajor == null) return userAgent
        return chromeToken.replace(userAgent, "Chrome/$engineMajor.0.0.0")
    }
}
