package com.monetization.ikadplugin.network_instance

import android.app.Activity
import android.content.Context
import com.facebook.ads.AudienceNetworkAds
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.monetization.ikadplugin.BuildConfig
import com.monetization.ikadplugin.ads.banner.AdmobBannerAd
import com.monetization.ikadplugin.ads.collapse.AdmobCollapsibleBannerAd
import com.monetization.ikadplugin.ads.interstitial_ads.AdmobInterstitialAd
import com.monetization.ikadplugin.ads.native_ads.AdmobNativeAd
import com.monetization.ikadplugin.ads.open_ap_ads.AdmobOpenAppAd
import com.monetization.ikadplugin.ads.rewarded_interstitial.AdmobRewardedInterstitialAd
import com.monetization.ikadplugin.consent_sdk.GoogleMobileAdsConsentManager
import com.monetization.ikadplugin.internetController.InternetController
import com.monetization.ikadplugin.one_time_purchase.ProductsPurchaseHelper
import com.monetization.ikadplugin.pref.AdSharedPreference
import com.monetization.ikadplugin.subscription.SubscriptionConstant.isDebug
import com.monetization.ikadplugin.subscription.SubscriptionHelper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

object IkAdSdk {
    private var activityRef: WeakReference<Activity>? = null

    fun setCurrentActivity(activity: Activity?) {
        activityRef = if (activity != null) {
            WeakReference(activity)
        } else {
            null   // clear reference
        }
    }

    fun getCurrentActivity(): Activity? {
        return activityRef?.get()
    }

    val nativeController: AdmobNativeAd by lazy {
        AdmobNativeAd.getInstance()
    }

    val interstitialController by lazy {
        AdmobInterstitialAd.getInstance()
    }

    val rewardedInterstitialController by lazy {
        AdmobRewardedInterstitialAd.getInstance()
    }

    val bannerController by lazy {
        AdmobBannerAd.getInstance()
    }

    val collapseBannerController by lazy {
        AdmobCollapsibleBannerAd.getInstance()
    }

    val oneTimePurchaseController by lazy {
        ProductsPurchaseHelper.getInstance()
    }

    val subscriptionController by lazy {
        SubscriptionHelper.getInstance()
    }


    val openAppAdController by lazy {
        AdmobOpenAppAd.getInstance()
    }

    var isConsentCheck = false
    fun startSplash(
        context: Activity, consentVerifyID: String = "", consentCallback: (Any) -> Unit
    ) {

        val consentManager = GoogleMobileAdsConsentManager.getInstance(context)
        if (isConsentCheck) {
            consentCallback.invoke(consentManager.canRequestAds)
            return
        }
        // Test-device configuration must be in place before the SDK initializes or loads.
        if (isDebug && consentVerifyID.isNotEmpty()) {
            MobileAds.setRequestConfiguration(
                RequestConfiguration.Builder().setTestDeviceIds(listOf(consentVerifyID)).build()
            )
        }
        if (!AdSharedPreference.getInstance(context).isAppPurchased && InternetController.getInstance(context).isInternetConnected
        ) {
            consentManager.gatherConsent(context) { _ ->
                if (context.isFinishing || context.isDestroyed) return@gatherConsent
                initMobileSdk(context.applicationContext)
                if (consentManager.canRequestAds) {
                    isConsentCheck = true
                }
                consentCallback.invoke(consentManager.canRequestAds)
            }
        } else {
            initMobileSdk(context.applicationContext)
            consentCallback.invoke(consentManager.canRequestAds)
        }

    }

    private val sdkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isSdkInitialized = AtomicBoolean(false)

    /** Initializes Google Mobile Ads and Meta Audience Network once, off the main thread. */
    fun initMobileSdk(context: Context) {
        if (!GoogleMobileAdsConsentManager.getInstance(context).canRequestAds) return
        if (!isSdkInitialized.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        sdkScope.launch {
            try {
                MobileAds.initialize(appContext)
            } catch (e: Exception) {
                Log.e(TAG, "MobileAds.initialize failed", e)
                isSdkInitialized.set(false)
            } catch (e: LinkageError) {
                // Missing / incompatible ads classes (e.g. stripped by R8): never crash the app.
                Log.e(TAG, "MobileAds classes unavailable", e)
                isSdkInitialized.set(false)
            }
            try {
                AudienceNetworkAds.initialize(appContext)
            } catch (e: Exception) {
                Log.e(TAG, "AudienceNetworkAds.initialize failed", e)
            } catch (e: LinkageError) {
                Log.e(TAG, "Audience Network classes unavailable", e)
            }
        }
    }

    private const val TAG = "IkAdSdk"
}