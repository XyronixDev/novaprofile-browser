package com.novaprofiles.app.ui

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Wifi
import com.novaprofiles.app.data.Profile
import com.novaprofiles.app.util.FingerprintJs
import com.novaprofiles.app.util.EngineVersion
import com.novaprofiles.app.util.FingerprintLab
import com.novaprofiles.app.util.NovaProfileSession
import kotlinx.coroutines.launch

/**
 * Fingerprint Lab (v2.0 Pro): live check of what a site would see for a
 * profile. Runs the profile's fingerprint injection in a hidden WebView,
 * then reads the spoofed values and compares them with the device's real
 * values. Green = spoofed / matches the profile setting. Red = the real
 * device value is exposed. Honest scope: JS-level only, system WebView.
 */
class LabBridge(private val onResult: (String) -> Unit) {
    @JavascriptInterface
    fun postResult(json: String) {
        Handler(Looper.getMainLooper()).post { onResult(json) }
    }
}

private data class LabRow(
    val label: String,
    val detected: String,
    val status: String, // "Spoofed" | "Exposed" | "As set" | "Info"
    val good: Boolean? // true green, false red, null grey
)

// v2.8.39: one icon per check row, as in the reference design.
private fun labIconFor(label: String): ImageVector = when (label) {
    "User-Agent" -> Icons.Filled.Person
    "Language" -> Icons.Filled.Language
    "Timezone", "Timezone offset" -> Icons.Filled.Schedule
    "Date string" -> Icons.Filled.DateRange
    "Hardware" -> Icons.Filled.Memory
    "WebGL renderer" -> Icons.Filled.DesktopWindows
    "WebRTC local IP" -> Icons.Filled.Wifi
    "Do Not Track" -> Icons.Filled.Shield
    "Platform" -> Icons.Filled.Layers
    "Touch points" -> Icons.Filled.TouchApp
    else -> Icons.Filled.Info
}

@Composable
fun FingerprintLabScreen(
    profile: Profile,
    onBack: () -> Unit,
    onCheckWhoer: () -> Unit = {},
    onOpenDnsCheck: () -> Unit = {},
    onOpenProfiles: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onAddProfile: () -> Unit = {},
    addEnabled: Boolean = true
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<FingerprintLab.LabResult?>(null) }
    var running by remember { mutableStateOf(false) }
    var hasRun by remember { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    val realUa = remember { android.webkit.WebSettings.getDefaultUserAgent(context) }
    val displayInfo = remember { FingerprintJs.displayInfo(context) }
    val realScreen = remember {
        val m = context.resources.displayMetrics
        "${kotlin.math.round(m.widthPixels / m.density).toInt()}x${kotlin.math.round(m.heightPixels / m.density).toInt()}"
    }
    val realTz = remember { java.util.TimeZone.getDefault().id }
    val realLang = remember { java.util.Locale.getDefault().toLanguageTag() }

    fun runCheck() {
        val wv = webView ?: return
        running = true
        result = null
        NovaProfileSession.cacheEngineMajor(context)
        wv.evaluateJavascript(FingerprintJs.build(profile, displayInfo)) {
            wv.evaluateJavascript(FingerprintLab.script(), null)
        }
    }

    val rows: List<LabRow> = result?.let { r ->
        val expectedTz = if (profile.timezone == "Auto") realTz else profile.timezone
        // v2.8.12: expected vs real timezone OFFSET in minutes (the value
        // getTimezoneOffset() returns) and the GMT strings for the date
        // string check, all from the same fixed-offset formula as
        // FingerprintJs (negate Java's local-minus-UTC ms, to minutes).
        fun tzOffsetMin(zoneId: String): Int =
            -java.util.TimeZone.getTimeZone(zoneId).getOffset(System.currentTimeMillis()) / 60000
        fun gmtString(offsetMin: Int): String {
            val s = if (offsetMin <= 0) "+" else "-"
            val a = kotlin.math.abs(offsetMin)
            return "GMT" + s + (a / 60).toString().padStart(2, '0') + (a % 60).toString().padStart(2, '0')
        }
        val realTzOffsetMin = tzOffsetMin(realTz)
        val expectedTzOffsetMin = if (profile.timezone == "Auto") realTzOffsetMin else tzOffsetMin(profile.timezone)
        val expectedGmt = gmtString(expectedTzOffsetMin)
        val realGmt = gmtString(realTzOffsetMin)
        val expectedScreen = FingerprintJs.effectiveScreen(profile, displayInfo).let { "${it.first}x${it.second}" }
        listOf(
            LabRow(
                "User-Agent",
                r.userAgent.ifBlank { "(empty)" },
                if (r.userAgent != realUa) "Spoofed" else "Exposed",
                r.userAgent != realUa
            ),
            LabRow(
                "UA engine sync",
                run {
                    val uaMajor = r.userAgent.substringAfter("Chrome/", "")
                        .takeWhile { it.isDigit() }.ifBlank { null }
                    val engine = EngineVersion.chromeMajor(context)
                    when {
                        uaMajor == null -> "No Chrome token in UA"
                        engine == null -> "Chrome $uaMajor (engine unknown)"
                        else -> "Chrome $uaMajor = engine $engine"
                    }
                },
                run {
                    val uaMajor = r.userAgent.substringAfter("Chrome/", "")
                        .takeWhile { it.isDigit() }.toIntOrNull()
                    val engine = EngineVersion.chromeMajor(context)
                    when {
                        uaMajor == null || engine == null -> "Info"
                        uaMajor == engine -> "Spoofed"
                        else -> "Exposed"
                    }
                },
                run {
                    val uaMajor = r.userAgent.substringAfter("Chrome/", "")
                        .takeWhile { it.isDigit() }.toIntOrNull()
                    val engine = EngineVersion.chromeMajor(context)
                    if (uaMajor == null || engine == null) null else uaMajor == engine
                }
            ),
            LabRow(
                "Service Worker",
                run {
                    val n = com.novaprofiles.app.util.ServiceWorkerSpoof.spoofedCount
                    if (n > 0) {
                        "$n worker script(s) spoofed this session"
                    } else {
                        "Not verified yet — browse a site, then reopen this check"
                    }
                },
                run {
                    val n = com.novaprofiles.app.util.ServiceWorkerSpoof.spoofedCount
                    if (n > 0) "Spoofed" else "Info"
                },
                run {
                    val n = com.novaprofiles.app.util.ServiceWorkerSpoof.spoofedCount
                    if (n > 0) true else null
                }
            ),
            LabRow(
                "Consistency",
                run {
                    val n = com.novaprofiles.app.util.FingerprintConsistency
                        .check(profile).size
                    if (n == 0) "All values agree" else "$n mismatch(es)"
                },
                run {
                    val n = com.novaprofiles.app.util.FingerprintConsistency
                        .check(profile).size
                    if (n == 0) "Spoofed" else "Exposed"
                },
                com.novaprofiles.app.util.FingerprintConsistency
                    .check(profile).isEmpty()
            ),
            LabRow(
                "DNS servers",
                run {
                    val servers = systemDnsServers(context)
                    val mode = when (profile.proxyMode) {
                        "SOCKS5" -> "browsing DNS resolves at the proxy"
                        "HTTP" -> "browsing DNS resolves at the proxy"
                        else -> "no proxy: system DNS is used"
                    }
                    if (servers.isEmpty()) {
                        "System DNS unknown; $mode"
                    } else {
                        "System: ${servers.joinToString(", ")}; $mode"
                    }
                },
                "Info",
                null
            ),
            LabRow(
                "Language",
                r.language.ifBlank { "(empty)" },
                if (r.language != realLang) "Spoofed" else "As set",
                if (r.language != realLang) true else null
            ),
            LabRow(
                "Timezone",
                r.timezone.ifBlank { "(empty)" },
                when {
                    r.timezone == expectedTz && expectedTz != realTz -> "Spoofed"
                    r.timezone == realTz && expectedTz != realTz -> "Exposed"
                    else -> "As set"
                },
                when {
                    r.timezone == expectedTz && expectedTz != realTz -> true
                    r.timezone == realTz && expectedTz != realTz -> false
                    else -> null
                }
            ),
            LabRow(
                "Timezone offset",
                (r.tzOffset.ifBlank { "(empty)" }) + " min",
                when {
                    r.tzOffset == expectedTzOffsetMin.toString() && expectedTzOffsetMin != realTzOffsetMin -> "Spoofed"
                    r.tzOffset == realTzOffsetMin.toString() && expectedTzOffsetMin != realTzOffsetMin -> "Exposed"
                    else -> "As set"
                },
                when {
                    r.tzOffset == expectedTzOffsetMin.toString() && expectedTzOffsetMin != realTzOffsetMin -> true
                    r.tzOffset == realTzOffsetMin.toString() && expectedTzOffsetMin != realTzOffsetMin -> false
                    else -> null
                }
            ),
            LabRow(
                "Date string",
                r.dateString.ifBlank { "(empty)" },
                when {
                    r.dateString.contains(expectedGmt) && !r.dateString.contains(realGmt) && expectedGmt != realGmt -> "Spoofed"
                    r.dateString.contains(realGmt) && expectedGmt != realGmt -> "Exposed"
                    else -> "As set"
                },
                when {
                    r.dateString.contains(expectedGmt) && !r.dateString.contains(realGmt) && expectedGmt != realGmt -> true
                    r.dateString.contains(realGmt) && expectedGmt != realGmt -> false
                    else -> null
                }
            ),
            LabRow(
                "Screen",
                r.screen.ifBlank { "(empty)" },
                when {
                    r.screen.startsWith(expectedScreen) && expectedScreen != realScreen -> "Spoofed"
                    r.screen.startsWith(realScreen) && expectedScreen != realScreen -> "Exposed"
                    else -> "As set"
                },
                when {
                    r.screen.startsWith(expectedScreen) && expectedScreen != realScreen -> true
                    r.screen.startsWith(realScreen) && expectedScreen != realScreen -> false
                    else -> null
                }
            ),
            LabRow(
                "Device memory",
                r.deviceMemory.ifBlank { "(empty)" },
                if (r.deviceMemory == profile.deviceMemory.toString()) "As set" else "Differs",
                if (r.deviceMemory == profile.deviceMemory.toString()) null else false
            ),
            LabRow(
                "CPU cores",
                r.hardwareConcurrency.ifBlank { "(empty)" },
                if (r.hardwareConcurrency == profile.hardwareConcurrency.toString()) "As set" else "Differs",
                if (r.hardwareConcurrency == profile.hardwareConcurrency.toString()) null else false
            ),
            LabRow(
                "Canvas",
                when {
                    r.canvasNoisy -> "hash changes every read (${r.canvasHash1})"
                    profile.canvasMode == "block" -> "reads blocked"
                    profile.canvasMode == "noise" -> "stable spoofed hash ${r.canvasHash1}"
                    else -> "stable hash ${r.canvasHash1}"
                },
                when {
                    r.canvasNoisy -> "Unstable"
                    profile.canvasMode == "block" -> "Blocked"
                    profile.canvasMode == "noise" -> "Spoofed"
                    else -> "Exposed"
                },
                when {
                    r.canvasNoisy -> false
                    profile.canvasMode == "block" || profile.canvasMode == "noise" -> true
                    else -> false
                }
            ),
            LabRow(
                "WebGL vendor",
                r.webglVendor.ifBlank { "(empty)" },
                if (r.webglVendor == FingerprintJs.effectiveGpu(profile).first) "As set" else "Differs",
                if (r.webglVendor == FingerprintJs.effectiveGpu(profile).first) null else false
            ),
            LabRow(
                "WebGL renderer",
                r.webglRenderer.ifBlank { "(empty)" },
                if (r.webglRenderer == FingerprintJs.effectiveGpu(profile).second) "As set" else "Differs",
                if (r.webglRenderer == FingerprintJs.effectiveGpu(profile).second) null else false
            ),
            LabRow(
                "WebRTC local IP",
                when (r.webrtcLeak) {
                    "none" -> "No local IP leaked"
                    "blocked" -> "RTC blocked"
                    "" -> "(pending)"
                    else -> "Leaked ${r.webrtcLeak}"
                },
                when (r.webrtcLeak) {
                    "none", "blocked" -> "Spoofed"
                    "" -> "Info"
                    else -> "Exposed"
                },
                when (r.webrtcLeak) {
                    "none", "blocked" -> true
                    "" -> null
                    else -> false
                }
            ),
            LabRow(
                "Do Not Track",
                r.doNotTrack.ifBlank { "(off)" },
                if ((r.doNotTrack == "1") == profile.doNotTrack) "As set" else "Differs",
                if ((r.doNotTrack == "1") == profile.doNotTrack) null else false
            ),
            LabRow("Platform", r.platform.ifBlank { "(empty)" }, "Info", null),
            LabRow("Touch points", r.touchPoints.ifBlank { "(empty)" }, "Info", null),
            LabRow(
                "Vendor",
                r.vendor.ifBlank { "(empty)" },
                if (r.vendor == "Google Inc.") "Spoofed" else "Exposed",
                r.vendor == "Google Inc."
            ),
            LabRow(
                "Prototype getter (cores)",
                r.protoCheck.ifBlank { "(empty)" },
                if (r.protoCheck == profile.hardwareConcurrency.toString()) "Spoofed" else "Exposed",
                r.protoCheck == profile.hardwareConcurrency.toString()
            ),
            LabRow(
                "Worker (cores|lang|tz)",
                r.workerInfo.ifBlank { "(empty)" },
                if (r.workerInfo.startsWith(profile.hardwareConcurrency.toString() + "|")) "Spoofed" else "Exposed",
                r.workerInfo.startsWith(profile.hardwareConcurrency.toString() + "|")
            ),
            LabRow(
                "Battery",
                r.battery.ifBlank { "(empty)" },
                when {
                    r.battery == "none" || r.battery == "error" -> "Info"
                    r.battery == "${55 + (profile.id % 40)}% discharging" -> "Spoofed"
                    else -> "Exposed"
                },
                when {
                    r.battery == "none" || r.battery == "error" -> null
                    else -> r.battery == "${55 + (profile.id % 40)}% discharging"
                }
            ),
            LabRow(
                "Network info",
                r.connection.ifBlank { "(empty)" },
                when {
                    r.connection == "none" -> "Info"
                    r.connection == "4g ${8 + (profile.id % 5)}Mbps ${50 + (profile.id % 8) * 10}ms" -> "Spoofed"
                    else -> "Exposed"
                },
                when {
                    r.connection == "none" -> null
                    else -> r.connection == "4g ${8 + (profile.id % 5)}Mbps ${50 + (profile.id % 8) * 10}ms"
                }
            ),
            LabRow(
                "Speech voices",
                r.voices.replace("|", " · ").ifBlank { "(empty)" },
                when {
                    r.voices == "none" -> "Info"
                    r.voices.startsWith("2|Google ") -> "Spoofed"
                    else -> "Exposed"
                },
                when {
                    r.voices == "none" -> null
                    else -> r.voices.startsWith("2|Google ")
                }
            ),
            LabRow(
                "Storage quota",
                r.storageQuota.ifBlank { "(empty)" },
                when {
                    r.storageQuota == "none" || r.storageQuota == "error" -> "Info"
                    r.storageQuota == "${2048 + (profile.id % 5) * 512} MB" -> "Spoofed"
                    else -> "Exposed"
                },
                when {
                    r.storageQuota == "none" || r.storageQuota == "error" -> null
                    else -> r.storageQuota == "${2048 + (profile.id % 5) * 512} MB"
                }
            ),
            LabRow(
                "WebGPU",
                r.webgpu.ifBlank { "(empty)" },
                if (r.webgpu == "hidden") "Spoofed" else "Exposed",
                r.webgpu == "hidden"
            ),
            LabRow(
                "Gradient canvas",
                r.gradientHash.ifBlank { "(empty)" },
                "Info",
                null
            ),
            LabRow(
                "Fingerprint script",
                r.scriptStatus.ifBlank { "missing" },
                if (r.scriptStatus.startsWith("ok")) "Active" else "Failed",
                r.scriptStatus.startsWith("ok")
            )
        )
    } ?: emptyList()

    val scored = rows.filter { it.good != null }
    val goodCount = scored.count { it.good == true }
    val score = if (scored.isEmpty()) null else (goodCount * 100 / scored.size)

    BackHandler { onBack() }
    // v2.8.57: the wave sits behind the content (V39 pattern) — the lab
    // screen returns early from MainScreen, so it never got the MainScreen Box wave.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(GoContentBg)
    ) {
        BottomWave(modifier = Modifier.align(Alignment.BottomCenter))
        Column(modifier = Modifier.fillMaxSize()) {
            WaveHeader { PremiumHeader(logoInCircle = true) }
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(GoMintBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.Fingerprint, null, tint = GoGreenDark, modifier = Modifier.size(28.dp))
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(40.dp)
                        .background(GoDivider)
                )
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Check Fingerprint", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = GoTitle)
                    Text(
                        "What a website would see for ${profile.name}, checked live.",
                        color = GoGreyText,
                        fontSize = 12.sp
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            // Open whoer.net in this profile's browser (v2.1) — the same
            // public check the reference screenshots use.
            Button(
                // Opens whoer.net through the same launch path as
                // the profile card's Launch button (fresh tab,
                // proxy and fingerprint applied). Starting the
                // browser activity directly here left the existing
                // browser instance showing a blank tab instead.
                onClick = onCheckWhoer,
                colors = ButtonDefaults.buttonColors(containerColor = GoGreen),
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().height(48.dp)
            ) {
                Icon(Icons.Filled.Language, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.size(8.dp))
                Text("Check on whoer.net")
            }

            Spacer(Modifier.height(12.dp))
            if (rows.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(
                        color = GoGreen,
                        modifier = Modifier.size(36.dp),
                        strokeWidth = 3.dp
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Checking fingerprint…", color = GoGreyText, fontSize = 13.sp)
                }
            }
            score?.let {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Verified spoofed: $goodCount of ${scored.size}",
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = if (it >= 70) GoGreenDark else Color(0xFFD93025)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("($it% of verifiable checks)", color = GoGreyText)
                    }
                    val unverified = rows.size - scored.size
                    if (unverified > 0) {
                        Text(
                            "$unverified check(s) could not be verified here — not counted",
                            color = GoGreyText,
                            fontSize = 12.sp
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { row ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .padding(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(GoMintBg),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                labIconFor(row.label),
                                null,
                                tint = GoGreenDark,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(row.label, fontWeight = FontWeight.Bold)
                            Text(
                                row.detected,
                                style = MaterialTheme.typography.bodySmall,
                                color = Color(0xFF202124)
                            )
                        }
                        val chipColor = when (row.good) {
                            true -> GoGreenDark
                            false -> Color(0xFFD93025)
                            null -> GoGreyText
                        }
                        val chipBg = when (row.good) {
                            true -> Color(0xFFE6F4EA)
                            false -> Color(0xFFFCE8E6)
                            null -> Color(0xFFF1F3F4)
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(chipBg)
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(row.status, fontSize = 12.sp, color = chipColor, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GoMintBg)
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Info, null, tint = GoGreenDark, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    "JS-level check inside the system WebView — not an engine-level " +
                        "test. Advanced fingerprint services can still detect the device.",
                    color = GoGreyText,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            // Hidden lab WebView (1dp) — runs the checks, never shown.
            AndroidView(
                factory = { ctx ->
                    NovaProfileSession.setSuffixEarly(ctx, profile.id)
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        addJavascriptInterface(
                            LabBridge { json ->
                                result = FingerprintLab.parse(json)
                                running = false
                            },
                            "NovaLab"
                        )
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (!hasRun) {
                                    hasRun = true
                                    runCheck()
                                }
                            }
                        }
                        webView = this
                        loadUrl("about:blank")
                    }
                },
                modifier = Modifier.size(1.dp)
            )
        }
        // v2.8.39: the permanent bottom navigation, as on every screen.
        PremiumBottomNav(
            selected = null,
            onProfiles = onOpenProfiles,
            onSettings = onOpenSettings,
            onAddProfile = onAddProfile,
            addEnabled = addEnabled
        )
        }
    }
}

/** The DNS servers Android itself is configured with. */
private fun systemDnsServers(context: android.content.Context): List<String> {
    return try {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        val network = cm?.activeNetwork ?: return emptyList()
        cm.getLinkProperties(network)?.dnsServers
            ?.mapNotNull { it.hostAddress }
            ?: emptyList()
    } catch (e: Exception) {
        emptyList()
    }
}
