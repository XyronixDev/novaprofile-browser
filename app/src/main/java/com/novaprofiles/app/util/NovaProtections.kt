package com.novaprofiles.app.util

import android.content.Context

/**
 * NovaProfile's Protections toggles (Settings → Protections). Each row
 * is a direct on/off switch like the Ad Blocker row: no detail pages.
 * Both protections default ON; the request interceptor reads these
 * before applying tracker blocking, GPC headers, malicious-site
 * blocking and HTTPS upgrades.
 */
object NovaProtections {

    private const val PREFS = "novaprofile_protections"
    private const val KEY_TRACKING = "tracking_protection"
    private const val KEY_THREAT = "threat_protection"

    fun isTrackingEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_TRACKING, true)

    fun setTrackingEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_TRACKING, enabled).apply()
    }

    fun isThreatEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_THREAT, true)

    fun setThreatEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_THREAT, enabled).apply()
    }
}
