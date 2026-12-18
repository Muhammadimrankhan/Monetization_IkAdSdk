package com.monetization.ikadplugin.ads

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.monetization.ikadplugin.consent_sdk.GoogleMobileAdsConsentManager
import com.monetization.ikadplugin.internetController.InternetController
import com.monetization.ikadplugin.pref.AdSharedPreference

/**
 * Single place for the checks every ad request and every ad show must pass.
 *
 * Before this existed each format repeated the gate by hand and several load paths
 * (app open fetch, interstitial / rewarded preload, collapsible preload) skipped the
 * consent and kill-switch checks.
 */
internal object AdGate {

    private const val TAG = "IkAdSdk"

    /** Interstitial, rewarded and native ads should be shown within an hour of loading. */
    const val FULL_SCREEN_AD_TTL_MILLIS = 60 * 60 * 1000L

    /**
     * True when the SDK may send an ad request: remote kill switch off, consent allows ads,
     * user has not bought "remove ads", and the device is online.
     */
    fun canRequestAds(context: Context): Boolean {
        return try {
            !FirebaseValue.ALL_ADS_OFF_ENABLE &&
                    GoogleMobileAdsConsentManager.getInstance(context).canRequestAds &&
                    !AdSharedPreference.getInstance(context).isAppPurchased &&
                    InternetController.getInstance(context).isInternetConnected
        } catch (e: Exception) {
            Log.w(TAG, "canRequestAds check failed", e)
            false
        }
    }

    /** [canRequestAds] plus the app-state checks a full-screen ad needs. */
    fun canShowFullScreen(context: Context): Boolean {
        return canRequestAds(context) && !AdKeys.IS_APP_PAUSE && !AdKeys.isShowingOpenAd
    }

    /**
     * Showing an ad that is already loaded: same as [canShowFullScreen] but does not need the
     * network (the ad is already on the device).
     */
    fun canShowCachedFullScreen(context: Context): Boolean {
        return try {
            !FirebaseValue.ALL_ADS_OFF_ENABLE &&
                    GoogleMobileAdsConsentManager.getInstance(context).canRequestAds &&
                    !AdSharedPreference.getInstance(context).isAppPurchased &&
                    !AdKeys.IS_APP_PAUSE && !AdKeys.isShowingOpenAd
        } catch (e: Exception) {
            Log.w(TAG, "canShowCachedFullScreen check failed", e)
            false
        }
    }

    /** Real process foreground state, independent of the host-written [AdKeys.IS_APP_PAUSE]. */
    fun isAppInForeground(): Boolean {
        return try {
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        } catch (e: Exception) {
            true
        }
    }

    /** Final check right before calling show() on a full-screen ad. */
    fun canShowFullScreenNow(activity: Activity): Boolean {
        return isAlive(activity) && canShowCachedFullScreen(activity) && isAppInForeground()
    }

    /** True when the activity can still host a dialog or a full-screen ad. */
    fun isAlive(activity: Activity?): Boolean {
        return activity != null && !activity.isFinishing && !activity.isDestroyed
    }

    fun isFresh(loadedAtMillis: Long, ttlMillis: Long = FULL_SCREEN_AD_TTL_MILLIS): Boolean {
        return loadedAtMillis > 0L && SystemClock.elapsedRealtime() - loadedAtMillis < ttlMillis
    }

    fun now(): Long = SystemClock.elapsedRealtime()

    /**
     * Last time a full-screen ad (interstitial, rewarded, app open) was about to show. Inline
     * slots use it to tell "the screen was covered by an ad" apart from "the user went to another
     * screen".
     */
    @Volatile
    var lastFullScreenAdShowAt: Long = 0L
        private set

    /** Last time a full-screen ad was dismissed or failed to show. */
    @Volatile
    var lastFullScreenAdClosedAt: Long = 0L
        private set

    fun noteFullScreenAdShow() {
        lastFullScreenAdShowAt = now()
    }

    fun noteFullScreenAdClosed() {
        lastFullScreenAdClosedAt = now()
    }

    /** A full-screen ad is on screen right now. */
    fun isFullScreenAdShowing(): Boolean =
        FirebaseValue.IS_INTER_SHOWING || AdKeys.isShowingOpenAd

    fun logInfo(message: String) {
        Log.d(TAG, message)
    }

    fun logWarn(message: String, throwable: Throwable? = null) {
        Log.w(TAG, message, throwable)
    }
}
