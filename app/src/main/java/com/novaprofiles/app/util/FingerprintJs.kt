package com.novaprofiles.app.util

import com.novaprofiles.app.data.Profile

/**
 * JS-level fingerprint overrides, injected into every page load for the
 * running profile (see BrowserActivity).
 *
 * This is an honest, limited technique: it overrides the values a page
 * reads through standard JS APIs (Canvas, WebGL, navigator, screen,
 * AudioContext, WebRTC). It does NOT patch the rendering engine, so
 * advanced fingerprint tests (timing, font enumeration, TLS, HTTP
 * headers) can still detect the real environment. The README says so.
 *
 * All values come from the user's own profile — nothing is copied from
 * any other product.
 */
object FingerprintJs {

    private fun jsString(value: String): String =
        "'" + value.replace("\\", "\\\\").replace("'", "\\'") + "'"

    /**
     * The GPU a page will actually read for this profile. The GPU must
     * belong to the profile OS: a desktop GPU (NVIDIA/Intel/AMD,
     * Direct3D) reported by an Android profile is flagged as spoofed,
     * so Android profiles report a stable Android GPU chosen per
     * profile. Desktop profiles keep their stored GPU.
     */
    fun effectiveGpu(profile: Profile): Pair<String, String> {
        val desktopGpu = listOf("NVIDIA", "Direct3D", "Intel", "Radeon", "GeForce", "AMD")
            .any { profile.webglRenderer.contains(it, ignoreCase = true) || profile.webglVendor.contains(it, ignoreCase = true) }
        if (profile.os != "Android" || !desktopGpu) {
            return profile.webglVendor to profile.webglRenderer
        }
        val androidGpus = listOf(
            "ARM" to "Mali-G715",
            "Qualcomm" to "Adreno (TM) 730",
            "ARM" to "Mali-G78",
            "Qualcomm" to "Adreno (TM) 650",
            "ARM" to "Mali-G710",
            "Qualcomm" to "Adreno (TM) 740",
        )
        return androidGpus[(profile.id % androidGpus.size).toInt()]
    }

    fun build(profile: Profile): String {
        val sb = StringBuilder()
        sb.append("(function(){\n")
        sb.append("try{\n")

        // --- navigator overrides ---
        sb.append("var nav = window.navigator;\n")
        sb.append("function def(obj, prop, val){ try{ Object.defineProperty(obj, prop, { get: function(){ return val; }, configurable: true }); }catch(e){} }\n")
        sb.append("def(nav, 'hardwareConcurrency', ${profile.hardwareConcurrency});\n")
        sb.append("def(nav, 'deviceMemory', ${profile.deviceMemory});\n")
        sb.append("def(nav, 'languages', [${jsString(profile.language)}]);\n")
        sb.append("def(nav, 'language', ${jsString(profile.language)});\n")
        if (profile.doNotTrack) {
            sb.append("def(nav, 'doNotTrack', '1');\n")
        }
        val ua = if (profile.userAgent.isNotBlank()) profile.userAgent
        else Profile.defaultUserAgent(profile.userAgentPreset)
        sb.append("def(nav, 'userAgent', ${jsString(ua)});\n")
        // v2.6: platform follows the profile OS (Android/Windows/macOS/Linux).
        sb.append("def(nav, 'platform', ${jsString(Profile.osPlatform(profile.os))});\n")
        // A real Chrome reports webdriver=false; WebView leaves it
        // undefined, which automation checks treat as a bot signal.
        sb.append("def(nav, 'webdriver', false);\n")
        val touchPoints = if (profile.os == "Android") 5 else 0
        sb.append("def(nav, 'maxTouchPoints', $touchPoints);\n")

        // --- screen overrides ---
        sb.append("def(window.screen, 'width', ${profile.screenWidth});\n")
        sb.append("def(window.screen, 'height', ${profile.screenHeight});\n")
        sb.append("def(window.screen, 'availWidth', ${profile.screenWidth});\n")
        sb.append("def(window.screen, 'availHeight', ${profile.screenHeight});\n")

        // --- window.chrome: WebView does not provide it, and leak-check
        // sites flag its absence as "no-chrome" browser automation.
        // Provide the same shape a web page sees in real Chrome:
        // runtime (no extension id), loadTimes, csi and app states.
        sb.append(
            """
            try {
                if (!window.chrome) {
                    var _now = Date.now();
                    var _chrome = {};
                    _chrome.runtime = {};
                    _chrome.loadTimes = function(){ return { requestTime: _now / 1000, startLoadTime: _now / 1000, commitLoadTime: _now / 1000, finishDocumentLoadTime: _now / 1000, finishLoadTime: _now / 1000, firstPaintTime: 0, firstPaintAfterLoadTime: 0, navigationType: 'Other', wasFetchedViaSpdy: true, wasNpnNegotiated: true, npnNegotiatedProtocol: 'h2', wasAlternateProtocolAvailable: false, connectionInfo: 'h2' }; };
                    _chrome.csi = function(){ return { startE: _now, onloadT: _now, pageT: 0, tran: 15 }; };
                    _chrome.app = { isInstalled: false, InstallState: { DISABLED: 'disabled', INSTALLED: 'installed', NOT_INSTALLED: 'not_installed' }, RunningState: { CANNOT_RUN: 'cannot_run', READY_TO_RUN: 'ready_to_run', RUNNING: 'running' } };
                    Object.defineProperty(window, 'chrome', { value: _chrome, writable: true, configurable: true });
                }
            } catch (e) {}
            """.trimIndent()
        )

        // --- Canvas: "real" = no override; "noise" = stable per-profile
        // noise; "block" (v2.6) = reads return blank, like GoLogin's Block.
        if (profile.canvasMode == "block") {
            sb.append(
                """
                HTMLCanvasElement.prototype.toDataURL = function(){ return 'data:,'; };
                CanvasRenderingContext2D.prototype.getImageData = function(x, y, w, h){ return this.createImageData(w, h); };
                """.trimIndent()
            )
        }
        // --- Canvas noise (stable per profile id so the same profile
        // reads consistently across pages, but differently per profile) ---
        if (profile.canvasMode == "noise") {
            sb.append(
                """
                var seedBase = ${profile.id + 7919};
                function noiseAt(px){ var x = (seedBase + px * 2654435761) >>> 0; x = ((x ^ (x >> 13)) * 1274126177) >>> 0; return (x >>> 24) % 3; }
                var origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
                CanvasRenderingContext2D.prototype.getImageData = function(x, y, w, h){
                    var d = origGetImageData.apply(this, arguments);
                    var cw = this.canvas ? this.canvas.width : w;
                    for (var r = 0; r < h; r++) {
                        for (var c = 0; c < w; c++) {
                            var i = (r * w + c) * 4;
                            d.data[i] = (d.data[i] + noiseAt((y + r) * cw + (x + c))) & 255;
                        }
                    }
                    return d;
                };
                function noisedCopy(src){
                    var tmp = document.createElement('canvas');
                    tmp.width = src.width; tmp.height = src.height;
                    var tctx = tmp.getContext('2d');
                    tctx.drawImage(src, 0, 0);
                    var img = tctx.getImageData(0, 0, tmp.width, tmp.height);
                    tctx.putImageData(img, 0, 0);
                    return tmp;
                }
                var origToDataURL = HTMLCanvasElement.prototype.toDataURL;
                HTMLCanvasElement.prototype.toDataURL = function(){
                    try { return origToDataURL.apply(noisedCopy(this), arguments); }
                    catch (e) { return origToDataURL.apply(this, arguments); }
                };
                var origToBlob = HTMLCanvasElement.prototype.toBlob;
                if (origToBlob) {
                    HTMLCanvasElement.prototype.toBlob = function(){
                        try { return origToBlob.apply(noisedCopy(this), arguments); }
                        catch (e) { return origToBlob.apply(this, arguments); }
                    };
                }
                """.trimIndent()
            )
        }

        // --- WebGL vendor / renderer (v2.6: only when MASKED; REAL
        // reports the device's own GPU, like GoLogin's Real) ---
        if (profile.webglMode == "MASKED") {
            val (gpuVendor, gpuRenderer) = effectiveGpu(profile)
            sb.append(
                """
                var origGetParameter = WebGLRenderingContext.prototype.getParameter;
                WebGLRenderingContext.prototype.getParameter = function(p){
                    if (p === 0x9245) return ${jsString(gpuVendor)};
                    if (p === 0x9246) return ${jsString(gpuRenderer)};
                    return origGetParameter.apply(this, arguments);
                };
                var origGetParameter2 = WebGL2RenderingContext.prototype.getParameter;
                WebGL2RenderingContext.prototype.getParameter = function(p){
                    if (p === 0x9245) return ${jsString(gpuVendor)};
                    if (p === 0x9246) return ${jsString(gpuRenderer)};
                    return origGetParameter2.apply(this, arguments);
                };
                """.trimIndent()
            )
        }

        // --- AudioContext (v2.6: only when MASKED; REAL leaves it alone) ---
        if (profile.audioMode == "MASKED") {
            sb.append(
                """
                try {
                    var _audioOrig = new WeakMap();
                    var origGetChannelData = AudioBuffer.prototype.getChannelData;
                    AudioBuffer.prototype.getChannelData = function(){
                        var d = origGetChannelData.apply(this, arguments);
                        var orig = _audioOrig.get(d);
                        if (!orig) { orig = new Float32Array(d); _audioOrig.set(d, orig); }
                        for (var i = 0; i < d.length; i += 97) { d[i] = orig[i] + 0.000001; }
                        return d;
                    };
                } catch (e) {}
                """.trimIndent()
            )
        }

        // --- Fonts (v2.6): Masked reports only the profile's font list
        // through document.fonts.check — the API leak-check sites use.
        // Real leaves the check alone. fontsMasking was a dead field
        // before v2.6 (stored, never applied); now it is wired.
        if (profile.fontsMasking) {
            val fontsJson = profile.fontsList.split(",")
                .map { it.trim() }.filter { it.isNotEmpty() }
                .joinToString(", ") { jsString(it) }
            sb.append(
                """
                try {
                    var maskedFonts = [${fontsJson}];
                    var genericFamilies = ['serif', 'sans-serif', 'monospace', 'cursive', 'fantasy', 'system-ui'];
                    document.fonts.check = function(font, text){
                        try {
                            var f = String(font).toLowerCase();
                            for (var i = 0; i < maskedFonts.length; i++) {
                                if (f.indexOf(maskedFonts[i].toLowerCase()) !== -1) return true;
                            }
                            for (var j = 0; j < genericFamilies.length; j++) {
                                if (f.indexOf(genericFamilies[j]) !== -1) return true;
                            }
                            return false;
                        } catch (e) { return false; }
                    };
                } catch (e) {}
                """.trimIndent()
            )
        }

        // --- Media devices (v2.6): Masked reports 0/0/0 devices, like
        // GoLogin's "Mask media devices". Real leaves enumeration alone.
        if (profile.mediaMasked) {
            sb.append(
                """
                try {
                    if (nav.mediaDevices && nav.mediaDevices.enumerateDevices) {
                        nav.mediaDevices.enumerateDevices = function(){ return Promise.resolve([]); };
                    }
                } catch (e) {}
                """.trimIndent()
            )
        }

        // --- Geolocation (v2.6): "IP" returns the proxy IP's coordinates
        // (profile latitude/longitude, set from ip-api at assign/run);
        // "OFF" denies, like a device with location switched off.
        if (profile.geoMode == "IP" && profile.latitude != null && profile.longitude != null) {
            val lat = profile.latitude
            val lon = profile.longitude
            sb.append(
                """
                try {
                    var geoPos = { coords: { latitude: $lat, longitude: $lon, accuracy: ${profile.geoAccuracy}, altitude: null, altitudeAccuracy: null, heading: null, speed: null }, timestamp: Date.now() };
                    if (nav.geolocation) {
                        nav.geolocation.getCurrentPosition = function(success, error, options){ try { success(geoPos); } catch (e) {} };
                        nav.geolocation.watchPosition = function(success, error, options){ try { success(geoPos); } catch (e) {} return 1; };
                        nav.geolocation.clearWatch = function(id){};
                    }
                } catch (e) {}
                """.trimIndent()
            )
        } else if (profile.geoMode == "OFF") {
            sb.append(
                """
                try {
                    if (nav.geolocation) {
                        nav.geolocation.getCurrentPosition = function(success, error, options){ try { error({ code: 1, message: 'User denied Geolocation', PERMISSION_DENIED: 1 }); } catch (e) {} };
                        nav.geolocation.watchPosition = function(success, error, options){ try { error({ code: 1, message: 'User denied Geolocation', PERMISSION_DENIED: 1 }); } catch (e) {} return 1; };
                        nav.geolocation.clearWatch = function(id){};
                    }
                } catch (e) {}
                """.trimIndent()
            )
        }

        // --- WebRTC ---
        if (profile.webrtcMode == "disable") {
            sb.append(
                """
                try { window.RTCPeerConnection = function(){ throw new Error('WebRTC is disabled for this profile'); }; } catch (e) {}
                try { window.webkitRTCPeerConnection = window.RTCPeerConnection; } catch (e) {}
                """.trimIndent()
            )
        }

        // --- Timezone: pages read it via Intl, via Date.getTimezoneOffset,
        // via Date.toString() and via the local-time getters. The Intl
        // override alone leaked the device offset (whoer 78% on Nepal phone
        // time, 80% on LA time); v2.8.11 added getTimezoneOffset, but the
        // score did not move on the phone — the date string was the
        // remaining leak. Spoof every path, all from the same fixed
        // profile offset, so they agree with each other.
        if (profile.timezone != "Auto") {
            // getTimezoneOffset() returns (UTC - local) in minutes; Java's
            // getOffset() returns (local - UTC) in ms, so negate and convert.
            val tzOffsetMinutes = -java.util.TimeZone.getTimeZone(profile.timezone)
                .getOffset(System.currentTimeMillis()) / 60000
            sb.append(
                """
                try {
                    var origResolved = Intl.DateTimeFormat.prototype.resolvedOptions;
                    Intl.DateTimeFormat.prototype.resolvedOptions = function(){
                        var o = origResolved.apply(this, arguments);
                        o.timeZone = ${jsString(profile.timezone)};
                        return o;
                    };
                    Date.prototype.getTimezoneOffset = function(){ return $tzOffsetMinutes; };
                    var _tzShift = -$tzOffsetMinutes * 60000;
                    function _tzPad(n){ return (n < 10 ? '0' : '') + n; }
                    function _tzGmt(){ var m = $tzOffsetMinutes; var s = m <= 0 ? '+' : '-'; var a = Math.abs(m);
                        return 'GMT' + s + _tzPad(Math.floor(a / 60)) + _tzPad(a % 60); }
                    function _tzLocal(d){ return new Date(d.getTime() + _tzShift); }
                    var _tzDays = ['Sun','Mon','Tue','Wed','Thu','Fri','Sat'];
                    var _tzMons = ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'];
                    function _tzDateStr(l){ return _tzDays[l.getUTCDay()] + ' ' + _tzMons[l.getUTCMonth()] +
                        ' ' + _tzPad(l.getUTCDate()) + ' ' + l.getUTCFullYear(); }
                    function _tzTimeStr(l){ return _tzPad(l.getUTCHours()) + ':' + _tzPad(l.getUTCMinutes()) +
                        ':' + _tzPad(l.getUTCSeconds()); }
                    Date.prototype.toString = function(){ if (isNaN(this.getTime())) return 'Invalid Date';
                        var l = _tzLocal(this);
                        return _tzDateStr(l) + ' ' + _tzTimeStr(l) + ' ' + _tzGmt() + ' (' + ${jsString(profile.timezone)} + ')'; };
                    Date.prototype.toTimeString = function(){ if (isNaN(this.getTime())) return 'Invalid Date';
                        var l = _tzLocal(this); return _tzTimeStr(l) + ' ' + _tzGmt() + ' (' + ${jsString(profile.timezone)} + ')'; };
                    Date.prototype.getHours = function(){ return _tzLocal(this).getUTCHours(); };
                    Date.prototype.getMinutes = function(){ return _tzLocal(this).getUTCMinutes(); };
                    Date.prototype.getSeconds = function(){ return _tzLocal(this).getUTCSeconds(); };
                    Date.prototype.getMilliseconds = function(){ return _tzLocal(this).getUTCMilliseconds(); };
                    Date.prototype.getDate = function(){ return _tzLocal(this).getUTCDate(); };
                    Date.prototype.getDay = function(){ return _tzLocal(this).getUTCDay(); };
                    Date.prototype.getMonth = function(){ return _tzLocal(this).getUTCMonth(); };
                    Date.prototype.getFullYear = function(){ return _tzLocal(this).getUTCFullYear(); };
                } catch (e) {}
                """.trimIndent()
            )
        }

        sb.append("}catch(e){}\n")
        sb.append("})();")
        return sb.toString()
    }
}
