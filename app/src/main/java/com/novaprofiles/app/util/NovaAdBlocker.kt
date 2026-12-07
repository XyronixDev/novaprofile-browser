package com.novaprofiles.app.util

import android.content.Context
import android.net.Uri

/**
 * NovaProfile ad blocker: blocks ad and tracker requests by domain
 * (bundled list) and by common ad URL patterns, and hides leftover
 * ad elements with injected CSS. Enabled by default; the Settings
 * toggle writes the same preference this reads.
 */
object NovaAdBlocker {

    private const val PREFS = "novaprofile_adblock"
    private const val KEY_ENABLED = "enabled"
    private const val ASSET = "adblock_domains.txt"

    @Volatile
    private var domains: Set<String>? = null

    // URL fragments that only appear on ad-serving endpoints. Kept
    // narrow so first-party content paths are not caught.
    private val urlPatterns = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.",
        "/pagead/",
        "adsbygoogle",
        "amazon-adsystem.com",
        "adnxs.com",
        "/adserver/",
        "adserver.",
        "/popunder",
        "popads",
        "popcash",
        "propellerads",
        "adsterra",
        "exoclick",
        "juicyads",
        "trafficjunky",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "criteo.net",
        "moatads.com",
        "adsrvr.org",
        "adform.net",
        "smartadserver",
        "/prebid",
        "prebid.js",
        "/afs/ads",
        "safeframe.googlesyndication",
        "ad-delivery",
        "/adsense/",
        ".media.net/",
        "//media.net/",
        "mgid.com",
        "revcontent",
        "content.ad/",
        "//content.ad/",
        "zergnet",
        "bidvertiser",
        "clickadu",
        "hilltopads",
        "evadav",
        "push.house",
        "richpush",
        "ad-maven",
        "admaven",
        "yllix",
        "bidvertiser",
        "adcash",
        "clicksor",
        "infolinks",
        "viglink",
        "skimresources",
        "sovrn.com",
        "lijit.com",
        "indexww.com",
        "casalemedia",
        "rubiconproject",
        "pubmatic",
        "openx.net",
        "sharethrough",
        "triplelift",
        "teads.tv",
        "spotxchange",
        "springserve",
        "innovid",
        "flashtalking",
        "sizmek",
        "mediamath",
        ".turn.com",
        "//turn.com",
        "quantserve",
        "scorecardresearch",
        "comscore",
        "hotjar.com",
        "fullstory.com",
        "mouseflow",
        "clarity.ms",
        "yandex.ru/metrika",
        "mc.yandex",
        "statcounter",
        "histats.com",
        "addthis.com",
        "sharethis.com",
        "onesignal.com",
        "pushwoosh",
        "sailthru",
        "branch.io",
        "adjust.com",
        "appsflyer",
        "kochava",
        "singular.net",
        "tenjin",
        "chartbeat",
        "parsely",
        "newrelic",
        "nr-data.net",
        "bugsnag",
        "sentry.io",
        "loggly",
        "segment.io",
        "segment.com",
        "mixpanel",
        "amplitude.com",
        "heap.io",
        "fullstory",
        "logrocket",
        "smartlook",
        "sessioncam",
        "crazyegg",
        "optimizely",
        "abtasty",
        "vwo.com",
        "kameleoon",
        "adroll.com",
        "adroll",
        "quantcast",
        "bluekai",
        "krxd.net",
        "demdex.net",
        "omtrdc.net",
        "2o7.net",
        "everesttech",
        ".turn.com",
        "//turn.com",
        "mathtag.com",
        "rlcdn.com",
        "tapad.com",
        "eyeota",
        "lotame",
        "crwdcntrl",
        "agkn.com",
        "exelator",
        "bkrtx.com",
        "adsymptotic",
        "rfihub",
        "simpli.fi",
        "adacado",
        "bidswitch",
        "iponweb",
        "districtm",
        "smaato",
        "inmobi",
        "mopub.com",
        "fyber",
        "vungle",
        "unityads",
        "applovin",
        "ironsrc",
        "chartboost",
        "adcolony",
        "tapjoy",
        "mintegral",
        "pangle",
    )

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    private fun loadDomains(context: Context): Set<String> {
        domains?.let { return it }
        synchronized(this) {
            domains?.let { return it }
            val loaded = try {
                context.assets.open(ASSET).bufferedReader().useLines { lines ->
                    lines.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toHashSet()
                }
            } catch (e: Exception) {
                emptySet()
            }
            domains = loaded
            return loaded
        }
    }

    private fun hostMatches(host: String, set: Set<String>): Boolean {
        var candidate = host
        while (true) {
            if (candidate in set) return true
            val dot = candidate.indexOf('.')
            if (dot < 0) return false
            candidate = candidate.substring(dot + 1)
            if (!candidate.contains('.')) return candidate in set
        }
    }

    fun shouldBlock(context: Context, url: Uri, documentUri: Uri?): Boolean {
        if (!isEnabled(context)) return false
        val host = url.host?.lowercase() ?: return false
        val documentHost = documentUri?.host?.lowercase()
        // First-party requests are only blocked by strong URL patterns,
        // never by the domain list, so a site cannot break itself.
        val firstParty = documentHost != null && (host == documentHost || host.endsWith(".$documentHost"))
        if (!firstParty && hostMatches(host, loadDomains(context))) return true
        val urlString = url.toString().lowercase()
        return urlPatterns.any { urlString.contains(it) }
    }

    fun cosmeticJs(): String = COSMETIC_JS

    private const val COSMETIC_JS = """
(function(){
  try{
    var css = [
      'ins.adsbygoogle','div[id^="google_ads"]','div[id*="adslot"]','div[class*="ad-banner"]',
      'div[class*="ad-container"]','div[class*="advert"]','aside[class*="ad-"]','section[class*="ad-"]',
      'iframe[src*="doubleclick"]','iframe[src*="googlesyndication"]','iframe[src*="adservice"]',
      'iframe[src*="amazon-adsystem"]','iframe[id^="google_ads"]','a[href*="doubleclick"]',
      'div[data-ad]','div[data-ad-slot]','div[id^="div-gpt-ad"]','div[class*="gpt-ad"]',
      '.taboola','.outbrain','div[id^="taboola"]','div[class*="OUTBRAIN"]','div[id*="mgid"]',
      'div[class*="mgid"]','div[id*="revcontent"]','div[class*="sponsored"]','div[class*="promoted"]',
      'div[class*="popunder"]','div[id*="popunder"]','div[class*="interstitial-ad"]',
      'div[id*="sticky-ad"]','div[class*="sticky-ad"]','div[class*="anchor-ad"]',
      'div[id*="banner-ad"]','div[class*="banner_ad"]','div[id*="ad_banner"]',
      'div[class*="adsbox"]','div[class*="ad-box"]','div[id*="adsense"]','div[class*="adsense"]',
      'div[id*="ad-wrapper"]','div[class*="ad-wrapper"]','div[class*="ad-unit"]',
      'div[class*="ad-slot"]','div[id*="ad-slot"]','div[class*="dfp-ad"]','div[id*="dfp"]',
      'div[class*="teads"]','div[id*="teads"]','div[class*="connatix"]','div[class*="primis"]',
      'div[class*="exo-native"]','div[class*="ts-ad"]','div[id*="adnxs"]','div[class*="criteo"]',
      'div[class*="adform"]','div[class*="smartad"]','div[id*="smartad"]','div[class*="infolinks"]',
      'div[class*="viglink"]','div[class*="skimlinks"]','div[class*="adblade"]','div[class*="contentad"]',
      'div[id*="contentad"]','div[class*="zergnet"]','div[id*="zergnet"]','div[class*="bidvertiser"]',
      'div[class*="clickadu"]','div[class*="hilltop"]','div[class*="evadav"]','div[class*="push-house"]',
      'div[class*="richpush"]','div[class*="admaven"]','div[class*="yllix"]','div[class*="adcash"]',
      'div[class*="clicksor"]','div[class*="exoclick"]','div[class*="juicyads"]','div[class*="trafficjunky"]',
      'div[class*="adsterra"]','div[class*="propeller"]','div[id*="propeller"]','div[class*="popads"]',
      'div[class*="popcash"]','div[class*="ad-maven"]','div[class*="media-net"]','div[id*="media-net"]',
      'div[class*="sovrn"]','div[class*="lijit"]','div[class*="casale"]','div[class*="rubicon"]',
      'div[class*="pubmatic"]','div[class*="openx"]','div[class*="sharethrough"]','div[class*="triplelift"]',
      'div[class*="spotx"]','div[class*="innovid"]','div[class*="flashtalking"]','div[class*="sizmek"]',
      'div[class*="mediamath"]','div[class*="quantcast"]','div[class*="adroll"]','div[class*="inmobi"]',
      'div[class*="mopub"]','div[class*="fyber"]','div[class*="vungle"]','div[class*="unityads"]',
      'div[class*="applovin"]','div[class*="ironsrc"]','div[class*="chartboost"]','div[class*="adcolony"]',
      'div[class*="tapjoy"]','div[class*="mintegral"]','div[class*="pangle"]'
    ].join(',');
    if (document.getElementById('nova-adblock-style')) return;
    var style = document.createElement('style');
    style.id = 'nova-adblock-style';
    style.textContent = css + '{display:none!important;visibility:hidden!important;height:0!important;max-height:0!important;overflow:hidden!important;}';
    (document.head || document.documentElement).appendChild(style);
    function clean(){
      try{
        var frames = document.querySelectorAll('iframe');
        for (var i = 0; i < frames.length; i++) {
          var src = (frames[i].src || '').toLowerCase();
          if (src.indexOf('doubleclick') > -1 || src.indexOf('googlesyndication') > -1 ||
              src.indexOf('adservice') > -1 || src.indexOf('amazon-adsystem') > -1 ||
              src.indexOf('adnxs') > -1 || src.indexOf('criteo') > -1 ||
              src.indexOf('taboola') > -1 || src.indexOf('outbrain') > -1 ||
              src.indexOf('exoclick') > -1 || src.indexOf('popads') > -1 ||
              src.indexOf('adsterra') > -1 || src.indexOf('propeller') > -1) {
            frames[i].style.display = 'none';
          }
        }
      } catch(e) {}
    }
    clean();
    var obs = new MutationObserver(function(){ clean(); });
    if (document.body) obs.observe(document.body, {childList:true, subtree:true});
    setTimeout(function(){ try{ obs.disconnect(); }catch(e){} }, 15000);
  } catch(e) {}
})();
"""
}
