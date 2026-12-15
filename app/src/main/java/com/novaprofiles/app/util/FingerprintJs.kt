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

    /** Physical display facts of the device running the WebView. */
    data class DisplayInfo(val physicalWidthPx: Int, val density: Float)

    fun displayInfo(context: android.content.Context): DisplayInfo {
        val m = context.resources.displayMetrics
        return DisplayInfo(m.widthPixels, m.density)
    }

    /**
     * The screen size a page will read, in CSS pixels. Stored values
     * above 480 wide are physical pixels from older defaults; convert
     * them with the device density so screen, window and pixel ratio
     * agree with each other.
     */
    fun effectiveScreen(profile: Profile, display: DisplayInfo): Pair<Int, Int> {
        if (profile.screenWidth <= 480) return profile.screenWidth to profile.screenHeight
        val d = if (display.density > 0f) display.density else 1f
        return kotlin.math.round(profile.screenWidth / d).toInt() to
            kotlin.math.round(profile.screenHeight / d).toInt()
    }

    /** devicePixelRatio that makes screen x ratio = physical width. */
    fun effectiveDpr(profile: Profile, display: DisplayInfo): String {
        val w = effectiveScreen(profile, display).first
        if (w <= 0 || display.physicalWidthPx <= 0) return "1"
        val dpr = display.physicalWidthPx.toDouble() / w
        return String.format(java.util.Locale.US, "%.3f", dpr).trimEnd('0').trimEnd('.')
    }

    private fun jsString(value: String): String =
        "'" + value.replace("\\", "\\\\").replace("'", "\\'")
            .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "'"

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

    /**
     * The timezone a page will read. A stored zone wins; an "Auto"
     * profile with a proxy falls back to the proxy country's zone so
     * the spoof never silently skips and leaks the device zone.
     */
    fun effectiveTimezone(profile: Profile): String {
        if (profile.timezone != "Auto") return profile.timezone
        val byCountry = mapOf(
            "DE" to "Europe/Berlin", "GB" to "Europe/London", "IN" to "Asia/Kolkata",
            "SG" to "Asia/Singapore", "NL" to "Europe/Amsterdam", "FR" to "Europe/Paris",
            "PL" to "Europe/Warsaw", "ES" to "Europe/Madrid", "IT" to "Europe/Rome",
            "JP" to "Asia/Tokyo", "AU" to "Australia/Sydney", "CA" to "America/Toronto",
            "BR" to "America/Sao_Paulo", "NP" to "Asia/Kathmandu", "US" to "America/New_York",
        )
        return byCountry[profile.proxyCountry.uppercase()] ?: "Auto"
    }

    /**
     * The language a page will read. A profile following the proxy
     * IP speaks the proxy country's language, so the browser
     * language, the Accept-Language header and the IP country all
     * tell one story.
     */
    fun effectiveLanguage(profile: Profile): String {
        if (profile.languagesMode != "IP") return profile.language
        val code = profile.proxyCountry.uppercase()
        if (code.length != 2) return profile.language
        return Profile.countrySettings(code).language
    }

    /**
     * The spoof prelude for realms the document-start script never
     * reaches (workers, service workers): navigator identity plus
     * timezone, in one self-contained snippet.
     */
    fun realmPrelude(profile: Profile): String {
        val ua = NovaProfileSession.syncedUserAgent(profile)
        val effLanguage = effectiveLanguage(profile)
        val langBase = effLanguage.substringBefore('-')
        val langChain = listOf(effLanguage, langBase, "en-US", "en").distinct()
            .joinToString(", ") { jsString(it) }
        val effectiveTz = effectiveTimezone(profile)
        // The whole Date surface shifts together, exactly like the
        // page script: a worker comparing getHours() against the
        // Intl zone must see one timezone, not two.
        val tz = if (effectiveTz != "Auto") {
            val off = -java.util.TimeZone.getTimeZone(effectiveTz)
                .getOffset(System.currentTimeMillis()) / 60000
            "try{var _ro=Intl.DateTimeFormat.prototype.resolvedOptions;" +
                "Intl.DateTimeFormat.prototype.resolvedOptions=function(){var o=_ro.apply(this,arguments);o.timeZone=${jsString(effectiveTz)};return o;};" +
                "Date.prototype.getTimezoneOffset=function(){return $off;};" +
                "var _ts=(0 - $off)*60000;" +
                "var _tp=function(n){return (n<10?'0':'')+n;};" +
                "var _tg=function(){var m=$off;var s=m<=0?'+':'-';var a=Math.abs(m);return 'GMT'+s+_tp(Math.floor(a/60))+_tp(a%60);};" +
                "var _tl=function(d){return new Date(d.getTime()+_ts);};" +
                "var _td=['Sun','Mon','Tue','Wed','Thu','Fri','Sat'];" +
                "var _tm=['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'];" +
                "var _tds=function(l){return _td[l.getUTCDay()]+' '+_tm[l.getUTCMonth()]+' '+_tp(l.getUTCDate())+' '+l.getUTCFullYear();};" +
                "var _tts=function(l){return _tp(l.getUTCHours())+':'+_tp(l.getUTCMinutes())+':'+_tp(l.getUTCSeconds());};" +
                "Date.prototype.toString=function(){if(isNaN(this.getTime()))return 'Invalid Date';var l=_tl(this);return _tds(l)+' '+_tts(l)+' '+_tg()+' ('+${jsString(effectiveTz)}+')';};" +
                "Date.prototype.toTimeString=function(){if(isNaN(this.getTime()))return 'Invalid Date';var l=_tl(this);return _tts(l)+' '+_tg()+' ('+${jsString(effectiveTz)}+')';};" +
                "Date.prototype.getHours=function(){return _tl(this).getUTCHours();};" +
                "Date.prototype.getMinutes=function(){return _tl(this).getUTCMinutes();};" +
                "Date.prototype.getSeconds=function(){return _tl(this).getUTCSeconds();};" +
                "Date.prototype.getMilliseconds=function(){return _tl(this).getUTCMilliseconds();};" +
                "Date.prototype.getDate=function(){return _tl(this).getUTCDate();};" +
                "Date.prototype.getDay=function(){return _tl(this).getUTCDay();};" +
                "Date.prototype.getMonth=function(){return _tl(this).getUTCMonth();};" +
                "Date.prototype.getFullYear=function(){return _tl(this).getUTCFullYear();};" +
                "}catch(e){}"
        } else ""
        // userAgentData in a worker realm comes from the engine,
        // not the page metadata, so it is rebuilt from the same
        // values the client hints carry.
        val chromeMajor = Regex("""Chrome/(\d+)""").find(ua)?.groupValues?.get(1)
        val uaData = if (chromeMajor != null) {
            val platform = when (profile.os) {
                "Android" -> "Android"
                "Windows" -> "Windows"
                "macOS" -> "macOS"
                else -> "Linux"
            }
            val model = Regex("""Android [^;]+; ([^)]+)\)""").find(ua)
                ?.groupValues?.get(1)?.substringBefore(" Build/")?.trim() ?: ""
            val platformVersion = Regex("""Android (\d+(?:\.\d+)?)""").find(ua)
                ?.groupValues?.get(1)?.let { "$it.0.0" } ?: ""
            val arch = if (profile.os == "Android") "arm" else "x86"
            val mobile = if (profile.os == "Android") "true" else "false"
            "try{var _brands=[{brand:'Chromium',version:'$chromeMajor'},{brand:'Google Chrome',version:'$chromeMajor'},{brand:'Not?A_Brand',version:'24'}];" +
                "var _full=[{brand:'Chromium',version:'$chromeMajor.0.0.0'},{brand:'Google Chrome',version:'$chromeMajor.0.0.0'},{brand:'Not?A_Brand',version:'24.0.0.0'}];" +
                "var _uad={brands:_brands,mobile:$mobile,platform:${jsString(platform)}," +
                "getHighEntropyValues:function(){return Promise.resolve({architecture:${jsString(arch)},bitness:'64',brands:_brands,fullVersionList:_full,mobile:$mobile,model:${jsString(model)},platform:${jsString(platform)},platformVersion:${jsString(platformVersion)},uaFullVersion:'$chromeMajor.0.0.0',wow64:false});}," +
                "toJSON:function(){return {brands:_brands,mobile:$mobile,platform:${jsString(platform)}};}};" +
                "_d(navigator,'userAgentData',_uad);}catch(e){}"
        } else ""
        // Every def lands on the instance and on its prototype:
        // leak checks read the prototype getter directly.
        return "try{var _d=function(o,p,v){try{Object.defineProperty(o,p,{get:function(){return v;},configurable:true});}catch(e){}try{var _pr=Object.getPrototypeOf(o);if(_pr)Object.defineProperty(_pr,p,{get:function(){return v;},configurable:true});}catch(e){}};" +
            "_d(navigator,'hardwareConcurrency',${profile.hardwareConcurrency});" +
            "_d(navigator,'deviceMemory',${profile.deviceMemory});" +
            "_d(navigator,'language',${jsString(effLanguage)});" +
            "_d(navigator,'languages',[$langChain]);" +
            "_d(navigator,'userAgent',${jsString(ua)});" +
            "_d(navigator,'platform',${jsString(Profile.osPlatform(profile.os))});" +
            "_d(navigator,'webdriver',false);" +
            "_d(navigator,'vendor','Google Inc.');" +
            uaData +
            tz +
            "try{if(self.RTCPeerConnection)self.RTCPeerConnection=function(){throw new Error('WebRTC is disabled for this profile');};}catch(e){}" +
            "}catch(e){}"
    }

    /** Prelude prepended to service worker scripts. */
    fun serviceWorkerPrelude(profile: Profile): String = realmPrelude(profile)

    fun build(profile: Profile, display: DisplayInfo): String {
        val sb = StringBuilder()
        sb.append("(function(){\n")
        sb.append("try{\n")

        // --- navigator overrides ---
        sb.append("var nav = window.navigator;\n")
        sb.append("var _defs = [];\n")
        sb.append("function def(obj, prop, val){ _defs.push([obj, prop, val]); try{ Object.defineProperty(obj, prop, { get: function(){ return val; }, configurable: true }); }catch(e){} }\n")
        // Leak-check sites also call the prototype getter directly
        // (Navigator.prototype.hardwareConcurrency), bypassing an
        // instance-only override. defProtos() mirrors every def
        // onto the prototype so both paths tell the same story.
        sb.append("function defProtos(){ for (var i = 0; i < _defs.length; i++) { try { var p = Object.getPrototypeOf(_defs[i][0]); if (p) { Object.defineProperty(p, _defs[i][1], { get: (function(v){ return function(){ return v; }; })(_defs[i][2]), configurable: true }); } } catch (e) {} } }\n")
        // Patched functions must still report as native code when a
        // page inspects them; leak-check sites test exactly that.
        sb.append(
            """
            var _patched = [];
            function _mark(fn, name){ try { _patched.push([fn, name]); } catch (e) {} return fn; }
            var _origFnToString = Function.prototype.toString;
            Function.prototype.toString = function(){
                for (var i = 0; i < _patched.length; i++) {
                    if (this === _patched[i][0]) return 'function ' + _patched[i][1] + '() { [native code] }';
                }
                return _origFnToString.apply(this, arguments);
            };
            _mark(Function.prototype.toString, 'toString');
            """.trimIndent()
        )
        sb.append("def(nav, 'hardwareConcurrency', ${profile.hardwareConcurrency});\n")
        sb.append("def(nav, 'deviceMemory', ${profile.deviceMemory});\n")
        val effLanguage = effectiveLanguage(profile)
        val langBase = effLanguage.substringBefore('-')
        val langChain = listOf(effLanguage, langBase, "en-US", "en").distinct()
            .joinToString(", ") { jsString(it) }
        sb.append("def(nav, 'languages', [$langChain]);\n")
        sb.append("def(nav, 'language', ${jsString(effLanguage)});\n")
        if (profile.doNotTrack) {
            sb.append("def(nav, 'doNotTrack', '1');\n")
        }
        val ua = NovaProfileSession.syncedUserAgent(profile)
        sb.append("def(nav, 'userAgent', ${jsString(ua)});\n")
        // v2.6: platform follows the profile OS (Android/Windows/macOS/Linux).
        sb.append("def(nav, 'platform', ${jsString(Profile.osPlatform(profile.os))});\n")
        // A real Chrome reports webdriver=false; WebView leaves it
        // undefined, which automation checks treat as a bot signal.
        sb.append("def(nav, 'webdriver', false);\n")
        val touchPoints = if (profile.os == "Android") 5 else 0
        sb.append("def(nav, 'maxTouchPoints', $touchPoints);\n")
        // WebView leaves vendor empty and pdfViewerEnabled false;
        // real Chrome reports "Google Inc." and true. appVersion
        // and productSub must agree with the spoofed UA.
        sb.append("def(nav, 'vendor', 'Google Inc.');\n")
        sb.append("def(nav, 'productSub', '20030107');\n")
        sb.append("def(nav, 'appVersion', ${jsString(ua.removePrefix("Mozilla/"))});\n")
        sb.append("def(nav, 'pdfViewerEnabled', true);\n")

        // --- screen overrides: CSS-pixel size plus a pixel ratio
        // that multiplies back to the physical panel width ---
        val (effScreenW, effScreenH) = effectiveScreen(profile, display)
        sb.append("def(window.screen, 'width', $effScreenW);\n")
        sb.append("def(window.screen, 'height', $effScreenH);\n")
        sb.append("def(window.screen, 'availWidth', $effScreenW);\n")
        // Real mobile Chrome reports availHeight below the full
        // height (status bar); equal values read as spoofed.
        sb.append("def(window.screen, 'availHeight', ${maxOf(effScreenH - 24, 0)});\n")
        sb.append("def(window.screen, 'colorDepth', 24);\n")
        sb.append("def(window.screen, 'pixelDepth', 24);\n")
        sb.append("def(window, 'devicePixelRatio', ${effectiveDpr(profile, display)});\n")

        // --- window.chrome: WebView does not provide it, and leak-check
        // sites flag its absence as "no-chrome" browser automation.
        // Provide the same shape a web page sees in real Chrome:
        // runtime (no extension id), loadTimes, csi and app states.
        sb.append(
            """
            try {
                if (!window.chrome || !window.chrome.runtime) {
                    var _now = Date.now();
                    var _chrome = window.chrome || {};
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
                try {
                var seedBase = ${profile.id + 7919};
                function bitAt(px, ch){ var x = (seedBase + px * 2654435761 + ch * 40503) >>> 0; x = ((x ^ (x >> 13)) * 1274126177) >>> 0; return (x >>> 24) & 1; }
                function noiseData(d, w, h, cw, ox, oy){
                    var src = new Uint8ClampedArray(d.data);
                    function diff(i, j){ return Math.abs(src[j]-src[i])>0 || Math.abs(src[j+1]-src[i+1])>0 || Math.abs(src[j+2]-src[i+2])>0; }
                    for (var r = 0; r < h; r++) {
                        for (var c = 0; c < w; c++) {
                            var i = (r * w + c) * 4;
                            if (src[i+3] === 0) continue;
                            var edge = false;
                            if (c > 0 && src[i-1] !== 0 && diff(i, i-4)) edge = true;
                            if (!edge && c < w - 1 && src[i+7] !== 0 && diff(i, i+4)) edge = true;
                            if (!edge && r > 0 && src[i-w*4+3] !== 0 && diff(i, i-w*4)) edge = true;
                            if (!edge && r < h - 1 && src[i+w*4+3] !== 0 && diff(i, i+w*4)) edge = true;
                            if (!edge) continue;
                            var px = (oy + r) * cw + (ox + c);
                            for (var ch = 0; ch < 3; ch++) {
                                d.data[i + ch] = (d.data[i + ch] & 254) | bitAt(px, ch);
                            }
                        }
                    }
                }
                function patchedGetImageData(orig){
                    return ({ getImageData(x, y, w, h){
                        var cw = this.canvas ? this.canvas.width : w;
                        var ch = this.canvas ? this.canvas.height : h;
                        if (x >= 0 && y >= 0 && w > 0 && h > 0 && x + w <= cw && y + h <= ch) {
                            try {
                                var ex = Math.max(0, x - 1), ey = Math.max(0, y - 1);
                                var ew = Math.min(cw, x + w + 1) - ex, eh = Math.min(ch, y + h + 1) - ey;
                                var big = orig.call(this, ex, ey, ew, eh);
                                noiseData(big, ew, eh, cw, ex, ey);
                                if (ex === x && ey === y && ew === w && eh === h) return big;
                                var out = new ImageData(w, h);
                                for (var r = 0; r < h; r++) {
                                    var si = ((y - ey + r) * ew + (x - ex)) * 4;
                                    out.data.set(big.data.subarray(si, si + w * 4), r * w * 4);
                                }
                                return out;
                            } catch (e) {}
                        }
                        var d = orig.apply(this, arguments);
                        noiseData(d, w, h, cw, x, y);
                        return d;
                    } }).getImageData;
                }
                var origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
                CanvasRenderingContext2D.prototype.getImageData = _mark(patchedGetImageData(origGetImageData), 'getImageData');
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
                HTMLCanvasElement.prototype.toDataURL = _mark(({ toDataURL(){
                    try { return origToDataURL.apply(noisedCopy(this), arguments); }
                    catch (e) { return origToDataURL.apply(this, arguments); }
                } }).toDataURL, 'toDataURL');
                var origToBlob = HTMLCanvasElement.prototype.toBlob;
                if (origToBlob) {
                    HTMLCanvasElement.prototype.toBlob = _mark(({ toBlob(callback){
                        try { return origToBlob.apply(noisedCopy(this), arguments); }
                        catch (e) { return origToBlob.apply(this, arguments); }
                    } }).toBlob, 'toBlob');
                }
                try {
                    if (typeof OffscreenCanvasRenderingContext2D !== 'undefined') {
                        var origOffGetImageData = OffscreenCanvasRenderingContext2D.prototype.getImageData;
                        OffscreenCanvasRenderingContext2D.prototype.getImageData = _mark(patchedGetImageData(origOffGetImageData), 'getImageData');
                    }
                    if (typeof OffscreenCanvas !== 'undefined' && OffscreenCanvas.prototype.convertToBlob) {
                        var origConvertToBlob = OffscreenCanvas.prototype.convertToBlob;
                        OffscreenCanvas.prototype.convertToBlob = _mark(({ convertToBlob(){
                            try {
                                var tmp = new OffscreenCanvas(this.width, this.height);
                                var tctx = tmp.getContext('2d');
                                tctx.drawImage(this, 0, 0);
                                var img = tctx.getImageData(0, 0, tmp.width, tmp.height);
                                tctx.putImageData(img, 0, 0);
                                return origConvertToBlob.apply(tmp, arguments);
                            } catch (e) { return origConvertToBlob.apply(this, arguments); }
                        } }).convertToBlob, 'convertToBlob');
                    }
                } catch (e) {}
                } catch (e) { window.__novaFpErr = 'canvas: ' + (e && e.message ? e.message : e); }
                """.trimIndent()
            )
        }

        // --- WebGL vendor / renderer (v2.6: only when MASKED; REAL
        // reports the device's own GPU, like GoLogin's Real) ---
        if (profile.webglMode == "MASKED") {
            val (gpuVendor, gpuRenderer) = effectiveGpu(profile)
            sb.append(
                """
                try {
                var origGetParameter = WebGLRenderingContext.prototype.getParameter;
                WebGLRenderingContext.prototype.getParameter = _mark(({ getParameter(p){
                    if (p === 0x9245) return ${jsString(gpuVendor)};
                    if (p === 0x9246) return ${jsString(gpuRenderer)};
                    return origGetParameter.apply(this, arguments);
                } }).getParameter, 'getParameter');
                var origGetParameter2 = WebGL2RenderingContext.prototype.getParameter;
                WebGL2RenderingContext.prototype.getParameter = _mark(({ getParameter(p){
                    if (p === 0x9245) return ${jsString(gpuVendor)};
                    if (p === 0x9246) return ${jsString(gpuRenderer)};
                    return origGetParameter2.apply(this, arguments);
                } }).getParameter, 'getParameter');
                // Capability values must belong to the claimed GPU
                // family, and readPixels must not hand back the
                // real GPU's exact pixels next to a spoofed
                // renderer string.
                var _glSeed = ${profile.id + 7919};
                function _glBit(px, ch){ var x = (_glSeed + px * 2654435761 + ch * 40503) >>> 0; x = ((x ^ (x >> 13)) * 1274126177) >>> 0; return (x >>> 24) & 1; }
                function _glCaps(p){
                    switch (p) {
                        case 0x0D33: return 16384; // MAX_TEXTURE_SIZE
                        case 0x851C: return 16384; // MAX_CUBE_MAP_TEXTURE_SIZE
                        case 0x84E8: return 16384; // MAX_RENDERBUFFER_SIZE
                        case 0x0D3A: return new Int32Array([16384, 16384]); // MAX_VIEWPORT_DIMS
                        case 0x8869: return 16; // MAX_VERTEX_ATTRIBS
                        case 0x8872: return 16; // MAX_TEXTURE_IMAGE_UNITS
                        case 0x8B4C: return 16; // MAX_VERTEX_TEXTURE_IMAGE_UNITS
                        case 0x8B4D: return 32; // MAX_COMBINED_TEXTURE_IMAGE_UNITS
                        case 0x8DFC: return 15; // MAX_VARYING_VECTORS
                        default: return undefined;
                    }
                }
                function _patchGl(proto, origParam){
                    proto.getParameter = _mark(({ getParameter(p){
                        if (p === 0x9245) return ${jsString(gpuVendor)};
                        if (p === 0x9246) return ${jsString(gpuRenderer)};
                        var cap = _glCaps(p);
                        if (cap !== undefined) return cap;
                        return origParam.apply(this, arguments);
                    } }).getParameter, 'getParameter');
                    var origReadPixels = proto.readPixels;
                    proto.readPixels = _mark(({ readPixels(x, y, w, h, format, type, pixels){
                        var r = origReadPixels.apply(this, arguments);
                        try {
                            if (pixels && pixels.length >= w * h * 4 && type === 0x1401) {
                                var src = new Uint8Array(pixels);
                                for (var row = 0; row < h; row++) {
                                    for (var col = 0; col < w; col++) {
                                        var i = (row * w + col) * 4;
                                        var edge = false;
                                        if (col > 0 && (src[i] !== src[i-4] || src[i+1] !== src[i-3] || src[i+2] !== src[i-2])) edge = true;
                                        if (!edge && row > 0 && (src[i] !== src[i-w*4] || src[i+1] !== src[i-w*4+1] || src[i+2] !== src[i-w*4+2])) edge = true;
                                        if (!edge) continue;
                                        var px = row * w + col;
                                        for (var ch = 0; ch < 3; ch++) pixels[i + ch] = (pixels[i + ch] & 254) | _glBit(px, ch);
                                    }
                                }
                            }
                        } catch (e) {}
                        return r;
                    } }).readPixels, 'readPixels');
                    var origPrecision = proto.getShaderPrecisionFormat;
                    proto.getShaderPrecisionFormat = _mark(({ getShaderPrecisionFormat(shaderType, precisionType){
                        var adreno = ${if (gpuRenderer.contains("Adreno")) "true" else "false"};
                        var isFloat = precisionType === 0x8DF2 || precisionType === 0x8DF3 || precisionType === 0x8DF4;
                        var prec = 23;
                        if (isFloat && adreno && precisionType !== 0x8DF2) prec = 10;
                        if (!isFloat) return { rangeMin: 31, rangeMax: 30, precision: 0 };
                        return { rangeMin: 127, rangeMax: 127, precision: prec };
                    } }).getShaderPrecisionFormat, 'getShaderPrecisionFormat');
                    var origExts = proto.getSupportedExtensions;
                    proto.getSupportedExtensions = _mark(({ getSupportedExtensions(){
                        var list = origExts.apply(this, arguments) || [];
                        return list.filter(function(e){ return e.indexOf('s3tc') === -1 && e.indexOf('dxt') === -1; });
                    } }).getSupportedExtensions, 'getSupportedExtensions');
                }
                _patchGl(WebGLRenderingContext.prototype, origGetParameter);
                _patchGl(WebGL2RenderingContext.prototype, origGetParameter2);
                } catch (e) { window.__novaFpErr = 'webgl: ' + (e && e.message ? e.message : e); }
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
                    AudioBuffer.prototype.getChannelData = _mark(({ getChannelData(channel){
                        var d = origGetChannelData.apply(this, arguments);
                        var orig = _audioOrig.get(d);
                        if (!orig) { orig = new Float32Array(d); _audioOrig.set(d, orig); }
                        for (var i = 0; i < d.length; i += 97) { d[i] = orig[i] + 0.000001; }
                        return d;
                    } }).getChannelData, 'getChannelData');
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
                    // Font metrics leak through measureText widths:
                    // a family the profile does not claim must
                    // measure like the generic fallback, or the
                    // widths name the device's real fonts.
                    var origMeasureText = CanvasRenderingContext2D.prototype.measureText;
                    CanvasRenderingContext2D.prototype.measureText = _mark(({ measureText(text){
                        try {
                            var f = String(this.font || '');
                            var fam = f.split(',').pop().trim().replace(/["']/g, '').toLowerCase();
                            var known = genericFamilies.indexOf(fam) !== -1;
                            if (!known) {
                                for (var i = 0; i < maskedFonts.length; i++) {
                                    if (fam === maskedFonts[i].toLowerCase()) { known = true; break; }
                                }
                            }
                            if (!known && fam) {
                                var saved = this.font;
                                this.font = f.replace(/[^,]+$/, ' sans-serif');
                                var m = origMeasureText.call(this, text);
                                this.font = saved;
                                return m;
                            }
                        } catch (e) {}
                        return origMeasureText.apply(this, arguments);
                    } }).measureText, 'measureText');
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
                try {
                    var _rtcBlocked = function(){ throw new Error('WebRTC is disabled for this profile'); };
                    try { Object.defineProperty(_rtcBlocked, 'name', { value: 'RTCPeerConnection' }); } catch (e) {}
                    window.RTCPeerConnection = _mark(_rtcBlocked, 'RTCPeerConnection');
                } catch (e) {}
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
        val effectiveTz = effectiveTimezone(profile)
        if (effectiveTz != "Auto") {
            // getTimezoneOffset() returns (UTC - local) in minutes; Java's
            // getOffset() returns (local - UTC) in ms, so negate and convert.
            val tzOffsetMinutes = -java.util.TimeZone.getTimeZone(effectiveTz)
                .getOffset(System.currentTimeMillis()) / 60000
            sb.append(
                """
                try {
                    var origResolved = Intl.DateTimeFormat.prototype.resolvedOptions;
                    Intl.DateTimeFormat.prototype.resolvedOptions = function(){
                        var o = origResolved.apply(this, arguments);
                        o.timeZone = ${jsString(effectiveTz)};
                        return o;
                    };
                    Date.prototype.getTimezoneOffset = function(){ return $tzOffsetMinutes; };
                    var _tzShift = (0 - $tzOffsetMinutes) * 60000;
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
                        return _tzDateStr(l) + ' ' + _tzTimeStr(l) + ' ' + _tzGmt() + ' (' + ${jsString(effectiveTz)} + ')'; };
                    Date.prototype.toTimeString = function(){ if (isNaN(this.getTime())) return 'Invalid Date';
                        var l = _tzLocal(this); return _tzTimeStr(l) + ' ' + _tzGmt() + ' (' + ${jsString(effectiveTz)} + ')'; };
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

        // --- Device APIs that leak the real phone next to a
        // spoofed identity: battery level, network type and
        // speed, speech voices, storage quota, JS heap sizes and
        // the WebGPU adapter. Each gets a stable per-profile
        // value so profiles stay separable and sessions agree.
        val seed = profile.id
        val batteryLevel = 0.55 + (seed % 40) / 100.0
        val downlink = 8.0 + (seed % 5)
        val rtt = 50 + (seed % 8) * 10
        val quota = 2147483648L + (seed % 5) * 536870912L
        val usage = 10485760L + (seed % 40) * 1048576L
        val heapTotal = 20971520L + (seed % 20) * 1048576L
        val heapUsed = 10485760L + (seed % 15) * 1048576L
        val geoState = if (profile.geoMode == "IP") "granted" else "denied"
        sb.append(
            """
            try {
                if (nav.getBattery) {
                    var _battery = {
                        charging: false, chargingTime: Infinity,
                        dischargingTime: ${3600 + (seed % 20) * 600},
                        level: $batteryLevel,
                        addEventListener: function(){}, removeEventListener: function(){},
                        dispatchEvent: function(){ return true; },
                        onchargingchange: null, onchargingtimechange: null,
                        ondischargingtimechange: null, onlevelchange: null
                    };
                    nav.getBattery = _mark(function getBattery(){ return Promise.resolve(_battery); }, 'getBattery');
                }
            } catch (e) {}
            try {
                if (nav.connection) {
                    var _conn = {
                        effectiveType: '4g', downlink: $downlink, rtt: $rtt,
                        saveData: false, type: 'wifi',
                        addEventListener: function(){}, removeEventListener: function(){},
                        dispatchEvent: function(){ return true; }, onchange: null
                    };
                    def(nav, 'connection', _conn);
                }
            } catch (e) {}
            try {
                if (window.speechSynthesis && speechSynthesis.getVoices) {
                    var _voices = [
                        { name: 'Google $effLanguage Voice', lang: ${jsString(effLanguage)}, localService: false, default: true, voiceURI: 'Google $effLanguage Voice' },
                        { name: 'Google US English', lang: 'en-US', localService: false, default: false, voiceURI: 'Google US English' }
                    ];
                    speechSynthesis.getVoices = _mark(function getVoices(){ return _voices.slice(); }, 'getVoices');
                }
            } catch (e) {}
            try {
                if (nav.storage && nav.storage.estimate) {
                    nav.storage.estimate = _mark(function estimate(){
                        return Promise.resolve({ quota: $quota, usage: $usage, usageDetails: {} });
                    }, 'estimate');
                }
            } catch (e) {}
            try {
                if (window.performance && performance.memory) {
                    def(performance.memory, 'jsHeapSizeLimit', 2147483648);
                    def(performance.memory, 'totalJSHeapSize', $heapTotal);
                    def(performance.memory, 'usedJSHeapSize', $heapUsed);
                }
            } catch (e) {}
            try { def(nav, 'gpu', undefined); } catch (e) {}
            try {
                if (nav.permissions && nav.permissions.query) {
                    var origPermQuery = nav.permissions.query.bind(nav.permissions);
                    nav.permissions.query = _mark(function query(desc){
                        try {
                            if (desc && desc.name === 'geolocation') {
                                return Promise.resolve({
                                    state: ${jsString(geoState)}, onchange: null,
                                    addEventListener: function(){}, removeEventListener: function(){},
                                    dispatchEvent: function(){ return true; }
                                });
                            }
                        } catch (e) {}
                        return origPermQuery(desc);
                    }, 'query');
                }
            } catch (e) {}
            """.trimIndent()
        )

        // --- Workers run in a fresh JS realm the document-start
        // script never reaches, so a worker reads the real cores,
        // language and timezone. Wrap Worker and SharedWorker so
        // every worker starts with the same spoofs, then loads
        // the page's own script. Workers are same-origin by
        // spec, so the import always resolves.
        val workerPrelude = realmPrelude(profile)
        sb.append(
            """
            try {
                var _workerPrelude = ${jsString(workerPrelude)};
                function _wrapWorker(Orig, isShared){
                    if (!Orig) return Orig;
                    var Wrapped = function(url, options){
                        try {
                            var abs = new URL(url, location.href).href;
                            var isModule = options && options.type === 'module';
                            var code = isModule
                                ? _workerPrelude + '\nimport(' + JSON.stringify(abs) + ');'
                                : _workerPrelude + '\nimportScripts(' + JSON.stringify(abs) + ');';
                            var blob = new Blob([code], { type: 'text/javascript' });
                            return new Orig(URL.createObjectURL(blob), options);
                        } catch (e) {
                            return new Orig(url, options);
                        }
                    };
                    Wrapped.prototype = Orig.prototype;
                    return _mark(Wrapped, isShared ? 'SharedWorker' : 'Worker');
                }
                if (window.Worker) window.Worker = _wrapWorker(window.Worker, false);
                if (window.SharedWorker) window.SharedWorker = _wrapWorker(window.SharedWorker, true);
            } catch (e) {}
            """.trimIndent()
        )
        sb.append("defProtos();\n")

        sb.append("window.__novaFp = 'ok';\n")
        sb.append("}catch(e){ window.__novaFpErr = 'top: ' + (e && e.message ? e.message : e); }\n")
        sb.append("})();")
        return sb.toString()
    }
}
