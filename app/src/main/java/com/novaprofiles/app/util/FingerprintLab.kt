package com.novaprofiles.app.util

import org.json.JSONObject

/**
 * Fingerprint Lab (v2.0 Pro): runs a live fingerprint check for a profile
 * inside a WebView and reports what a site would actually see.
 *
 * The lab JS runs AFTER the profile's FingerprintJs injection, so the
 * values it reads are the spoofed ones. The screen compares them with the
 * device's real values (real UA, real screen, real timezone, real locale)
 * and marks each row "Spoofed" (detected != real) or "Exposed"
 * (detected == real). Canvas is read twice: different hashes mean the
 * noise injection is working.
 *
 * Results arrive via the NovaLab JavascriptInterface (the WebRTC ICE
 * gather is async, so a plain evaluateJavascript return cannot carry it).
 */
object FingerprintLab {

    data class LabResult(
        val userAgent: String = "",
        val language: String = "",
        val timezone: String = "",
        val tzOffset: String = "",
        val dateString: String = "",
        val screen: String = "",
        val deviceMemory: String = "",
        val hardwareConcurrency: String = "",
        val platform: String = "",
        val doNotTrack: String = "",
        val canvasHash1: String = "",
        val canvasHash2: String = "",
        val webglVendor: String = "",
        val webglRenderer: String = "",
        val webrtcLeak: String = "", // "none" or the leaked local IP
        val touchPoints: String = "",
        val scriptStatus: String = "",
        val vendor: String = "",
        val battery: String = "",
        val connection: String = "",
        val voices: String = "",
        val storageQuota: String = "",
        val webgpu: String = "",
        val workerInfo: String = "",
        val protoCheck: String = "",
        val gradientHash: String = ""
    ) {
        val canvasNoisy: Boolean get() = canvasHash1.isNotBlank() && canvasHash1 != canvasHash2
    }

    /** JS: gathers everything, then posts JSON to window.NovaLab.postResult. */
    fun script(): String = """
        (function() {
          function hash(s) {
            var h = 5381;
            for (var i = 0; i < s.length; i++) { h = ((h << 5) + h + s.charCodeAt(i)) | 0; }
            return (h >>> 0).toString(16);
          }
          function canvasHash() {
            try {
              var c = document.createElement('canvas');
              c.width = 200; c.height = 50;
              var x = c.getContext('2d');
              x.fillStyle = '#f60'; x.fillRect(0, 0, 200, 50);
              x.fillStyle = '#069'; x.font = '16px Arial';
              x.fillText('NovaProfile lab 123', 4, 30);
              x.fillStyle = 'rgba(0,0,0,0.3)';
              x.fillRect(10, 10, 80, 20);
              return hash(c.toDataURL());
            } catch (e) { return 'error'; }
          }
          function webglInfo() {
            try {
              var c = document.createElement('canvas');
              var gl = c.getContext('webgl') || c.getContext('experimental-webgl');
              if (!gl) return { vendor: 'none', renderer: 'none' };
              var ext = gl.getExtension('WEBGL_debug_renderer_info');
              if (!ext) return { vendor: 'hidden', renderer: 'hidden' };
              return {
                vendor: gl.getParameter(ext.UNMASKED_VENDOR_WEBGL) || '',
                renderer: gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) || ''
              };
            } catch (e) { return { vendor: 'error', renderer: 'error' }; }
          }
          function iceLeak() {
            return new Promise(function(resolve) {
              var leak = 'none';
              try {
                var pc = new (window.RTCPeerConnection || window.webkitRTCPeerConnection)({
                  iceServers: []
                });
                pc.createDataChannel('lab');
                pc.onicecandidate = function(e) {
                  if (e.candidate) {
                    var m = e.candidate.candidate.match(
                      /(192\.168\.\d+\.\d+|10\.\d+\.\d+\.\d+|172\.(1[6-9]|2\d|3[0-1])\.\d+\.\d+)/);
                    if (m) leak = m[0];
                  }
                };
                pc.createOffer().then(function(o) { return pc.setLocalDescription(o); })
                  .catch(function() {});
                setTimeout(function() { try { pc.close(); } catch (e) {} resolve(leak); }, 2000);
              } catch (e) { resolve('blocked'); }
            });
          }
          function gradientHash() {
            try {
              var c = document.createElement('canvas');
              c.width = 200; c.height = 50;
              var x = c.getContext('2d');
              var g = x.createLinearGradient(0, 0, 200, 50);
              g.addColorStop(0, '#123456'); g.addColorStop(0.5, '#789abc'); g.addColorStop(1, '#fedcba');
              x.fillStyle = g; x.fillRect(0, 0, 200, 50);
              return hash(c.toDataURL());
            } catch (e) { return 'error'; }
          }
          function protoCheck() {
            try {
              var d = Object.getOwnPropertyDescriptor(Navigator.prototype, 'hardwareConcurrency');
              if (!d || !d.get) return 'no-getter';
              return String(d.get.call(navigator));
            } catch (e) { return 'error'; }
          }
          function workerInfo() {
            return new Promise(function(resolve) {
              try {
                var code = "postMessage(navigator.hardwareConcurrency + '|' + navigator.language + '|' + new Date().getTimezoneOffset());";
                var w = new Worker(URL.createObjectURL(new Blob([code], { type: 'text/javascript' })));
                var done = false;
                w.onmessage = function(e) { if (!done) { done = true; try { w.terminate(); } catch (x) {} resolve(String(e.data)); } };
                w.onerror = function() { if (!done) { done = true; resolve('error'); } };
                setTimeout(function() { if (!done) { done = true; resolve('timeout'); } }, 3000);
              } catch (e) { resolve('error'); }
            });
          }
          var gl = webglInfo();
          var base = {
            userAgent: navigator.userAgent || '',
            language: navigator.language || '',
            timezone: (Intl.DateTimeFormat().resolvedOptions().timeZone) || '',
            tzOffset: '' + new Date().getTimezoneOffset(),
            dateString: new Date().toString(),
            screen: screen.width + 'x' + screen.height + 'x' + screen.colorDepth,
            deviceMemory: String(navigator.deviceMemory || ''),
            hardwareConcurrency: String(navigator.hardwareConcurrency || ''),
            platform: navigator.platform || '',
            doNotTrack: navigator.doNotTrack || '',
            canvasHash1: canvasHash(),
            canvasHash2: canvasHash(),
            webglVendor: gl.vendor,
            webglRenderer: gl.renderer,
            touchPoints: String(navigator.maxTouchPoints || 0),
            scriptStatus: (window.__novaFp || 'missing') + (window.__novaFpErr ? ' err:' + window.__novaFpErr : ''),
            vendor: navigator.vendor || '',
            connection: (navigator.connection ? (navigator.connection.effectiveType + ' ' + navigator.connection.downlink + 'Mbps ' + navigator.connection.rtt + 'ms') : 'none'),
            voices: (window.speechSynthesis ? (speechSynthesis.getVoices().length + '|' + ((speechSynthesis.getVoices()[0] || {}).name || '')) : 'none'),
            webgpu: (navigator.gpu ? 'exposed' : 'hidden'),
            protoCheck: protoCheck(),
            gradientHash: gradientHash()
          };
          var pending = [];
          if (navigator.getBattery) {
            pending.push(navigator.getBattery().then(function(b) {
              base.battery = Math.round(b.level * 100) + '% ' + (b.charging ? 'charging' : 'discharging');
            }).catch(function() { base.battery = 'error'; }));
          } else { base.battery = 'none'; }
          if (navigator.storage && navigator.storage.estimate) {
            pending.push(navigator.storage.estimate().then(function(s) {
              base.storageQuota = Math.round((s.quota || 0) / 1048576) + ' MB';
            }).catch(function() { base.storageQuota = 'error'; }));
          } else { base.storageQuota = 'none'; }
          pending.push(workerInfo().then(function(info) { base.workerInfo = info; }));
          pending.push(iceLeak().then(function(leak) { base.webrtcLeak = leak; }));
          Promise.all(pending).then(function() {
            try { window.NovaLab.postResult(JSON.stringify(base)); }
            catch (e) { window.NovaLab.postResult('{"error":"' + e.message + '"}'); }
          });
        })();
    """.trimIndent()

    fun parse(json: String): LabResult {
        return try {
            val o = JSONObject(json)
            LabResult(
                userAgent = o.optString("userAgent"),
                language = o.optString("language"),
                timezone = o.optString("timezone"),
                tzOffset = o.optString("tzOffset"),
                dateString = o.optString("dateString"),
                screen = o.optString("screen"),
                deviceMemory = o.optString("deviceMemory"),
                hardwareConcurrency = o.optString("hardwareConcurrency"),
                platform = o.optString("platform"),
                doNotTrack = o.optString("doNotTrack"),
                canvasHash1 = o.optString("canvasHash1"),
                canvasHash2 = o.optString("canvasHash2"),
                webglVendor = o.optString("webglVendor"),
                webglRenderer = o.optString("webglRenderer"),
                webrtcLeak = o.optString("webrtcLeak"),
                touchPoints = o.optString("touchPoints"),
                scriptStatus = o.optString("scriptStatus"),
                vendor = o.optString("vendor"),
                battery = o.optString("battery"),
                connection = o.optString("connection"),
                voices = o.optString("voices"),
                storageQuota = o.optString("storageQuota"),
                webgpu = o.optString("webgpu"),
                workerInfo = o.optString("workerInfo"),
                protoCheck = o.optString("protoCheck"),
                gradientHash = o.optString("gradientHash")
            )
        } catch (e: Exception) {
            LabResult()
        }
    }
}
