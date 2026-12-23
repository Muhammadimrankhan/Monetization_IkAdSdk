package com.monetization.ikadplugin.ads

import com.monetization.ikadplugin.firebase_value_fetch.GradientColors

object FirebaseValue {

    var REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE = false
    var REWARDED_INTERSTITIAL_PRE_LOAD_PROGRESS_ENABLE = true
    /** Manual interstitial preload: one ad loaded with InterstitialAd.load() and kept ready. */
    var INTERSTITIAL_PRE_LOAD_ENABLE = false

    /** Next-Gen preloader API for interstitials. Wins over INTERSTITIAL_PRE_LOAD_ENABLE when both are on. */
    var NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE = false
    var INTERSTITIAL_PRE_LOAD_PROGRESS_ENABLE = true

    /** Next-Gen preloader buffer sizes (used only while the matching PRE_LOAD flag is on). */
    var INTERSTITIAL_PRELOAD_BUFFER_SIZE = 1
    var REWARDED_INTERSTITIAL_PRELOAD_BUFFER_SIZE = 1

    /** Manual native preload: after every show one ad is loaded with NativeAdLoader and cached. */
    var NATIVE_PRE_LOAD_ENABLE = false

    /** Next-Gen preloader API for natives. Wins over NATIVE_PRE_LOAD_ENABLE when both are on. */
    var NEXTGEN_NATIVE_PRE_LOAD_ENABLE = false
    var NATIVE_PRELOAD_BUFFER_SIZE = 1

    /** Banner preload mode: anchored, rectangle and collapsible banners. Off = instant (default). */
    var BANNER_PRE_LOAD_ENABLE = false
    var BANNER_PRELOAD_BUFFER_SIZE = 1
    var everyNativeCtaColorChangeEnable = false
    var everyNativeCtaColorList = mutableListOf<GradientColors>()
    var ALL_ADS_OFF_ENABLE = false

    var interstitialCounterStartSplash = true
    var nativeShimmerBtnColorChange = true
    var nativeButtonThemeColorChange = false
    var nativeAdsAttributionColorChange = false
    var nativeAdsBgColorChange = false
    var SPLASH_INTERSTITIAL_CALL_ENABLE = false
    var PROGRESS_LOADING_OPEN_AP_ENABLE = true
    var OPEN_AD_BEFORE_ACTIVITY_SHOW_ENABLE = false
    var nativeButtonRectangle = false
    var colorNativeCTR1 = "#E74625"
    var colorNativeCTR2 = "#E74625"
    var colorNativeBg = "#EDEDED"
    var colorNativeBgDarkTheme = "#505050"
    var colorNativeBgBorderStokes = "#505050"
    var colorAdsAttribNative = "#000000"
    @Volatile
    var IS_INTER_SHOWING = false
    var allAppInterstitialAdCount: Int = 0

    /**
     * true (default): dismissing an app open ad restarts the interstitial counter, so the next
     * interstitial needs the full threshold again. false: the counter carries on, so an
     * interstitial that is due can show right after the app open ad.
     */
    var RESET_INTERSTITIAL_COUNTER_AFTER_OPEN_AD_ENABLE = true

    /** Counter for [com.monetization.ikadplugin.ads.rewarded_interstitial.AdmobRewardedInterstitialAd.showRewardedInterstitial]; kept apart from the interstitial counter. */
    var rewardedInterstitialAdCount: Int = 0
    var allAppInterstitialAdCountChange: Int = 2
    var SPLASH_TIME = 13L
    var darkTheme = false

}
