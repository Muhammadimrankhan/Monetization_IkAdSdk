package com.monetization.ikadplugin.firebase_value_fetch

import com.monetization.ikadplugin.ads.FirebaseValue
import com.monetization.ikadplugin.ads_id.NetworkIdConfig
import com.monetization.ikadplugin.pref.OneTimePurchaseConfig
import com.monetization.ikadplugin.subscription.SubscriptionConfig
import com.monetization.ikadplugin.subscription.SubscriptionConstant.MONTHLY_SUBSCRIPTION_ID
import com.monetization.ikadplugin.subscription.SubscriptionConstant.PRODUCT_ID
import com.monetization.ikadplugin.subscription.SubscriptionConstant.WEEKLY_SUBSCRIPTION_ID
import com.monetization.ikadplugin.subscription.SubscriptionConstant.YEARLY_SUBSCRIPTION_ID
import com.monetization.ikadplugin.subscription.SubscriptionConstant.isDebug

object FetchConfig {
    /** Upper bound for remote buffer sizes: every buffered ad is a live request and memory. */
    private const val MAX_PRELOAD_BUFFER = 5

    fun assignRemoteConfigValues(adsConfig: AdsConfig) {
        FirebaseValue.everyNativeCtaColorList.clear()
        FirebaseValue.allAppInterstitialAdCountChange = adsConfig.allAppInterstitialAdCountChange
        FirebaseValue.SPLASH_TIME = adsConfig.splashTime
        FirebaseValue.colorNativeCTR1 = adsConfig.colorNativeCTR1
        FirebaseValue.colorNativeCTR2 = adsConfig.colorNativeCTR2
        FirebaseValue.colorNativeBg = adsConfig.colorNativeBg
        FirebaseValue.colorNativeBgDarkTheme = adsConfig.colorNativeBgDarkTheme
        FirebaseValue.colorNativeBgBorderStokes = adsConfig.colorNativeBgBorderStokes
        FirebaseValue.colorAdsAttribNative = adsConfig.colorAdsAttribNative
        FirebaseValue.interstitialCounterStartSplash = adsConfig.interstitialCounterStartSplash
        FirebaseValue.RESET_INTERSTITIAL_COUNTER_AFTER_OPEN_AD_ENABLE =
            adsConfig.resetInterstitialCounterAfterOpenAdEnable
        FirebaseValue.nativeShimmerBtnColorChange = adsConfig.nativeShimmerBtnColorChange
        FirebaseValue.nativeButtonThemeColorChange = adsConfig.nativeButtonThemeColorChange
        FirebaseValue.nativeAdsAttributionColorChange = adsConfig.nativeAdsAttributionColorChange
        FirebaseValue.nativeAdsBgColorChange = adsConfig.nativeAdsBgColorChange
        FirebaseValue.nativeButtonRectangle = adsConfig.nativeButtonRectangle
        FirebaseValue.ALL_ADS_OFF_ENABLE = adsConfig.allAdsOffEnable
        FirebaseValue.PROGRESS_LOADING_OPEN_AP_ENABLE = adsConfig.progressLoadingOpenAppEnable
        FirebaseValue.OPEN_AD_BEFORE_ACTIVITY_SHOW_ENABLE =
            adsConfig.openAdBeforeActivityShowEnable
        FirebaseValue.SPLASH_INTERSTITIAL_CALL_ENABLE = adsConfig.splashInterstitialCallEnable
        FirebaseValue.INTERSTITIAL_PRE_LOAD_ENABLE = adsConfig.interstitialPreloadEnable
        FirebaseValue.NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE = adsConfig.nextGenInterstitialPreloadEnable
        FirebaseValue.INTERSTITIAL_PRE_LOAD_PROGRESS_ENABLE =
            adsConfig.interstitialPreloadProgressEnable
        FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE =
            adsConfig.rewardedInterstitialPreloadEnable
        FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_PROGRESS_ENABLE =
            adsConfig.rewardedInterstitialPreloadProgressEnable
        FirebaseValue.INTERSTITIAL_PRELOAD_BUFFER_SIZE =
            adsConfig.interstitialPreloadBufferSize.coerceIn(1, MAX_PRELOAD_BUFFER)
        FirebaseValue.REWARDED_INTERSTITIAL_PRELOAD_BUFFER_SIZE =
            adsConfig.rewardedInterstitialPreloadBufferSize.coerceIn(1, MAX_PRELOAD_BUFFER)
        FirebaseValue.NATIVE_PRE_LOAD_ENABLE = adsConfig.nativePreloadEnable
        FirebaseValue.NEXTGEN_NATIVE_PRE_LOAD_ENABLE = adsConfig.nextGenNativePreloadEnable
        FirebaseValue.NATIVE_PRELOAD_BUFFER_SIZE =
            adsConfig.nativePreloadBufferSize.coerceIn(1, MAX_PRELOAD_BUFFER)
        FirebaseValue.BANNER_PRE_LOAD_ENABLE = adsConfig.bannerPreloadEnable
        FirebaseValue.BANNER_PRELOAD_BUFFER_SIZE =
            adsConfig.bannerPreloadBufferSize.coerceIn(1, MAX_PRELOAD_BUFFER)
        FirebaseValue.everyNativeCtaColorChangeEnable = adsConfig.everyNativeCtaColorChangeEnable
        FirebaseValue.everyNativeCtaColorList.addAll(adsConfig.everyNativeCtaColor)
        FirebaseValue.darkTheme = adsConfig.darkTheme

    }

    fun assignBuildConfig(isDebugValue: Boolean) {
        isDebug = isDebugValue
    }

    fun assignOneTimeRemoveAdsConfig(oneTimePurchaseConfig: OneTimePurchaseConfig) {
        PRODUCT_ID = oneTimePurchaseConfig.productKey
    }

    fun assignSubscriptionRemoveAdsConfig(subscriptionConfig: SubscriptionConfig) {
        WEEKLY_SUBSCRIPTION_ID = subscriptionConfig.sub_week_Key
        MONTHLY_SUBSCRIPTION_ID = subscriptionConfig.sub_monthly_Key
        YEARLY_SUBSCRIPTION_ID = subscriptionConfig.sub_yearly_Key
    }

    private var networkIdConfig: NetworkIdConfig = NetworkIdConfig(
        interstitialAds = emptyMap(),
        rewardedInterstitialAds = emptyMap(),
        nativeAdId = emptyMap(),
        bannerAdId = emptyMap(),
        openAppAdId = emptyMap()
    )
//    private  var networkIdConfig: NetworkIdConfig? = null

    fun initializeNetWorkId(networkId: NetworkIdConfig) {
        networkIdConfig = networkId
    }

    fun getInterstitialId(referenceName: String): String {
        return networkIdConfig.interstitialAds[referenceName]
            ?: networkIdConfig.interstitialAds["default"] ?: ""
    }


    fun getRewardedInterstitialId(referenceName: String): String {
        return networkIdConfig.rewardedInterstitialAds[referenceName]
            ?: networkIdConfig.rewardedInterstitialAds["default"] ?: ""
    }

    fun getNativeId(referenceName: String): String {
        return networkIdConfig.nativeAdId[referenceName] ?: networkIdConfig.nativeAdId["default"]
        ?: ""
    }

    fun getBannerId(referenceName: String): String {
        return networkIdConfig.bannerAdId[referenceName] ?: networkIdConfig.bannerAdId["default"]
        ?: ""
    }

    fun getOpenAppAdId(referenceName: String): String {
        return networkIdConfig.openAppAdId[referenceName] ?: networkIdConfig.openAppAdId["default"]
        ?: ""
    }

}
