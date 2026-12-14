package com.novaprofiles.app.util

import com.novaprofiles.app.data.Profile

/**
 * Cross-field fingerprint consistency: every value a page can read
 * must tell the same story. A German proxy IP with an American
 * timezone, a desktop GPU on an Android profile, or WebRTC left
 * on behind a proxy each hand a checker a free deduction — or the
 * real IP. [check] lists the mismatches; [makeConsistent] applies
 * every fix at once.
 */
object FingerprintConsistency {

    data class Issue(val text: String, val fix: (Profile) -> Profile)

    private val desktopGpuTokens = listOf(
        "NVIDIA", "Direct3D", "Intel", "Radeon", "GeForce", "AMD"
    )

    fun check(p: Profile): List<Issue> {
        val issues = mutableListOf<Issue>()
        val country = p.proxyCountry.uppercase()
        val hasCountry = country.length == 2
        val countrySettings = if (hasCountry) Profile.countrySettings(country) else null

        // Timezone must agree with the proxy country. "Auto" already
        // follows the country, so only a hand-set zone can clash.
        if (countrySettings != null && p.timezone != "Auto" &&
            p.timezone != countrySettings.timezone
        ) {
            issues += Issue(
                "Timezone ${p.timezone} does not match proxy country " +
                    "$country (${countrySettings.timezone})"
            ) { it.copy(timezone = countrySettings.timezone) }
        }

        // Browser language must be a language of the proxy country
        // when it is not already following the IP.
        if (countrySettings != null && p.languagesMode != "IP" &&
            p.language.substringBefore('-') !=
            countrySettings.language.substringBefore('-')
        ) {
            issues += Issue(
                "Language ${p.language} does not match proxy country " +
                    "$country (${countrySettings.language})"
            ) { it.copy(language = countrySettings.language) }
        }

        // The GPU must belong to the profile OS.
        val gpuText = p.webglVendor + " " + p.webglRenderer
        val desktopGpu = desktopGpuTokens.any {
            gpuText.contains(it, ignoreCase = true)
        }
        val mobileGpu = gpuText.contains("Mali", ignoreCase = true) ||
            gpuText.contains("Adreno", ignoreCase = true)
        if (p.os == "Android" && desktopGpu) {
            issues += Issue("Desktop GPU (${p.webglRenderer}) on an Android profile") {
                val (v, r) = Profile.osWebgl("Android")
                it.copy(webglVendor = v, webglRenderer = r)
            }
        }
        if (p.os != "Android" && mobileGpu) {
            issues += Issue("Mobile GPU (${p.webglRenderer}) on a ${p.os} profile") {
                val (v, r) = Profile.osWebgl(it.os)
                it.copy(webglVendor = v, webglRenderer = r)
            }
        }

        // Android screens are portrait phones in CSS pixels.
        if (p.os == "Android" &&
            (p.screenWidth !in 320..480 || p.screenHeight !in 640..1000 ||
                p.screenHeight <= p.screenWidth)
        ) {
            issues += Issue(
                "Screen ${p.screenWidth}x${p.screenHeight} is not a phone size"
            ) { it.copy(screenWidth = 412, screenHeight = 915) }
        }

        // Chrome caps deviceMemory at 8 and reports powers of two.
        if (p.deviceMemory !in listOf(1, 2, 4, 8)) {
            issues += Issue("Device memory ${p.deviceMemory}GB is not a Chrome value") {
                it.copy(deviceMemory = 8)
            }
        }

        // Phone core counts stay in the small even range.
        if (p.os == "Android" && p.hardwareConcurrency !in listOf(2, 4, 6, 8, 10, 12)) {
            issues += Issue("${p.hardwareConcurrency} CPU cores is not a phone value") {
                it.copy(hardwareConcurrency = 8)
            }
        }

        // WebRTC behind a proxy can leak the real IP.
        if (p.proxyMode != "NONE" && p.webrtcMode != "disable") {
            issues += Issue("WebRTC is on while a proxy is set — real IP can leak") {
                it.copy(webrtcMode = "disable")
            }
        }

        // A real canvas hands every site the same stable hash.
        if (p.canvasMode == "real") {
            issues += Issue("Canvas is set to real — sites get a stable device hash") {
                it.copy(canvasMode = "noise")
            }
        }

        // Every Android phone ships Roboto.
        if (p.os == "Android" && !p.fontsList.contains("Roboto")) {
            issues += Issue("Roboto is missing from the font list") {
                it.copy(fontsList = "Roboto," + it.fontsList)
            }
        }

        // The UA must name the same OS family as the profile.
        val ua = p.userAgent.ifBlank { Profile.defaultUserAgent(p.userAgentPreset) }
        val uaOsClash = when (p.os) {
            "Android" -> ua.contains("Windows NT") || ua.contains("Macintosh") ||
                ua.contains("iPhone")
            "Windows" -> !ua.contains("Windows NT")
            "macOS" -> !ua.contains("Macintosh")
            "Linux" -> !ua.contains("Linux") || ua.contains("Android")
            else -> false
        }
        if (uaOsClash && p.userAgentPreset != "Custom") {
            issues += Issue("User-agent does not match the ${p.os} profile") {
                it.copy(userAgent = Profile.osUserAgent(it.os))
            }
        }

        return issues
    }

    /** Apply every fix; returns the corrected profile. */
    fun makeConsistent(p: Profile): Profile {
        var fixed = p
        for (issue in check(p)) {
            fixed = issue.fix(fixed)
        }
        return fixed
    }
}
