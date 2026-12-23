package com.monetization.ikadplugin.firebase_value_fetch

data class AdsConfig(
    val allAppInterstitialAdCountChange: Int = 3,
    val splashTime: Long = 13,
    val colorNativeCTR1: String = "#E74625",
    val colorNativeCTR2: String = "#E74625",
    val colorNativeBg: String = "#EDEDED",
    val colorNativeBgDarkTheme: String = "#505050",
    val colorNativeBgBorderStokes: String = "#505050",
    val colorAdsAttribNative: String = "#000000",
    val interstitialCounterStartSplash: Boolean = true,
    val nativeShimmerBtnColorChange: Boolean = true,
    val nativeButtonThemeColorChange: Boolean = false,
    val nativeAdsAttributionColorChange: Boolean = false,
    val nativeAdsBgColorChange: Boolean = false,
    val nativeButtonRectangle: Boolean = false,
    val allAdsOffEnable: Boolean = false,
    val splashInterstitialCallEnable: Boolean = false,
    val progressLoadingOpenAppEnable: Boolean = true,
    val interstitialPreloadEnable: Boolean = false,
    val interstitialPreloadProgressEnable: Boolean = false,
    val rewardedInterstitialPreloadEnable: Boolean = false,
    val rewardedInterstitialPreloadProgressEnable: Boolean = false,
    val everyNativeCtaColorChangeEnable: Boolean = false,
    val everyNativeCtaColor: List<GradientColors> = emptyList(),
    val darkTheme: Boolean = false,
    val openAdBeforeActivityShowEnable: Boolean = false,
    // New fields go last so positional AdsConfig(...) calls in host apps keep compiling.
    /** Ads the Next-Gen preloader keeps ready per interstitial ad unit (preload mode only). */
    val interstitialPreloadBufferSize: Int = 1,
    /** Ads the Next-Gen preloader keeps ready per rewarded interstitial ad unit (preload mode only). */
    val rewardedInterstitialPreloadBufferSize: Int = 1,
    /** true: manual native preload (one ad loaded and cached after every show). false (default): instant loading. */
    val nativePreloadEnable: Boolean = false,
    /** Native ads the Next-Gen preloader keeps ready per ad unit (nextGenNativePreloadEnable only). */
    val nativePreloadBufferSize: Int = 1,
    /** true: banners (anchored, rectangle, collapsible) come from the Next-Gen preloader. false (default): instant loading. */
    val bannerPreloadEnable: Boolean = false,
    /** Banners the preloader keeps ready per ad unit and banner size (preload mode only). */
    val bannerPreloadBufferSize: Int = 1,
    /** true: interstitials come from the Next-Gen preloader (wins over interstitialPreloadEnable). */
    val nextGenInterstitialPreloadEnable: Boolean = false,
    /** true: natives come from the Next-Gen preloader (wins over nativePreloadEnable). */
    val nextGenNativePreloadEnable: Boolean = false,
    /** true (default): dismissing an app open ad restarts the interstitial counter. false: the counter carries on. */
    val resetInterstitialCounterAfterOpenAdEnable: Boolean = true
)
