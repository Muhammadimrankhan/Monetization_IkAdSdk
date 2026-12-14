package com.monetization.ikadplugin.ads.rewarded_interstitial

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.rewardedinterstitial.RewardedInterstitialAd
import com.google.android.libraries.ads.mobile.sdk.rewardedinterstitial.RewardedInterstitialAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.rewardedinterstitial.RewardedInterstitialAdPreloader
import com.monetization.ikadplugin.ads.NextGenPreloader
import com.monetization.ikadplugin.ads.onMain
import com.monetization.ikadplugin.network_instance.IkAdSdk
import com.monetization.ikadplugin.ads.AdGate
import com.monetization.ikadplugin.ads.AdKeys
import com.monetization.ikadplugin.ads.AdLoadingDialog
import com.monetization.ikadplugin.ads.FirebaseValue
import com.monetization.ikadplugin.ads_duration_tracker.AdClickDurationTracker
import com.monetization.ikadplugin.ads_duration_tracker.AdRevenueTracker
import com.monetization.ikadplugin.ads_duration_tracker.AdType
import com.monetization.ikadplugin.firebase_value_fetch.FetchConfig
import java.lang.ref.WeakReference

/**
 * Rewarded interstitial controller.
 *
 * AdMob policy: a rewarded interstitial must be preceded by an intro screen that tells the
 * user about the reward and lets them opt out. Call the show methods only after the user
 * accepted that screen; never call them automatically when a screen opens.
 *
 * Callback contract since 0.1.33 (per show call, exactly one terminal callback):
 * - ad shown and dismissed: [RewardedInterstitialControllerListener.onAdRewardGranted]
 *   (true when the reward was earned) then [RewardedInterstitialControllerListener.onAdClosed];
 * - skipped by the gate or the frequency counter: onAdClosed;
 * - the user waited but no ad could be loaded or shown (load error, timeout, show error):
 *   [RewardedInterstitialControllerListener.onAdFailed].
 * Background reloads never call the show listener.
 */
class AdmobRewardedInterstitialAd {

    companion object {

        @Volatile
        private var instance: AdmobRewardedInterstitialAd? = null

        fun getInstance(): AdmobRewardedInterstitialAd {
            return instance ?: synchronized(this) {
                instance ?: AdmobRewardedInterstitialAd().also { instance = it }
            }
        }

        private const val ON_DEMAND_TIMEOUT_MILLIS = 6000L
        private const val LOADING_DIALOG_MILLIS = 1000L
        private const val STALE_LOAD_MILLIS = 60_000L
        private const val STALE_SHOW_MILLIS = 30_000L
    }

    private val handlerAd: Handler = Handler(Looper.getMainLooper())

    /** Application context for preloader analytics (no activity is needed or kept). */
    private var preloaderContext: Context? = null

    /** Next-Gen preloader, used while Firebase preload is on (buffer size from Firebase). */
    private val preloader =
        NextGenPreloader("RewardedInterstitial", RewardedInterstitialAdPreloader, FetchConfig::getRewardedInterstitialId).also {
            it.listener = object : NextGenPreloader.Listener {
                override fun onPreloaded(placement: String) {
                    preloaderContext?.let { ctx ->
                        AdClickDurationTracker.adRequestMatch(
                            ctx, adType = AdType.REWARDED_INTERSTITIAL, adIdReferenceName = placement
                        )
                    }
                    preloadListener?.onAdLoaded()
                    preloadListener = null
                    if (pendingShowPlacement != null && isHandlerRunningInstant) {
                        flowListener?.onAdLoaded()
                        deliverOnDemand()
                    }
                }

                override fun onPreloadFailed(placement: String) {
                    preloaderContext?.let { ctx ->
                        AdClickDurationTracker.adRequestFail(
                            ctx, adType = AdType.REWARDED_INTERSTITIAL, adIdReferenceName = placement
                        )
                    }
                    if (hasReadyAd()) return // a refill failed, but an ad is still buffered
                    preloadListener?.onAdFailed()
                    preloadListener = null
                    if (isHandlerRunningInstant) {
                        removeCallBacksInstant()
                        dismissLoading()
                        notifyTerminal(failed = true)
                    }
                }
            }
        }

    private var rewardedAd: RewardedInterstitialAd? = null
    private var adLoadedAt = 0L
    private var adIdReference = ""

    private var isLoading = false
    private var loadStartedAt = 0L
    private var preloadListener: RewardedInterstitialControllerListener? = null

    private var flowListener: RewardedInterstitialControllerListener? = null
    private var canDispatchTerminalCallback = false
    private var activityRef: WeakReference<Activity>? = null
    private var adLoadingDialog: AdLoadingDialog? = null

    private var isHandlerRunningInstant = false
    private var pendingShowPlacement: String? = null

    private var isShowInProgress = false
    private var showStartedAt = 0L

    @Suppress("unused")
    private var isExitAppCall = false

    /** True once the user earned the reward of the ad currently on screen. */
    var isRewardComplete = false

    private val runnableInstant = Runnable {
        if (isHandlerRunningInstant) {
            isHandlerRunningInstant = false
            pendingShowPlacement = null
            dismissLoading()
            notifyTerminal(failed = true)
        }
    }

    // region helpers

    private fun markTerminalPending() {
        canDispatchTerminalCallback = true
    }

    private fun notifyTerminal(failed: Boolean) {
        if (!canDispatchTerminalCallback) return
        canDispatchTerminalCallback = false
        if (failed) flowListener?.onAdFailed() else flowListener?.onAdClosed()
    }

    private fun currentActivity(): Activity? = activityRef?.get()?.takeIf { AdGate.isAlive(it) }

    /** Ad from an instant (single) load, if still fresh. */
    private fun cachedAd(): RewardedInterstitialAd? {
        val ad = rewardedAd ?: return null
        if (!AdGate.isFresh(adLoadedAt)) {
            rewardedAd = null
            adLoadedAt = 0L
            return null
        }
        return ad
    }

    /** Preload mode is the Firebase REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE flag: Next-Gen preloader. */
    private val usePreloader: Boolean get() = FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE

    private fun hasReadyAd(): Boolean = cachedAd() != null || (usePreloader && preloader.hasAd())

    /** Consumes the ad to show (cached instant-load ad first, then the preloader buffer). */
    private fun takeReadyAd(placement: String): Pair<RewardedInterstitialAd, String>? {
        cachedAd()?.let { ad ->
            rewardedAd = null
            adLoadedAt = 0L
            return ad to adIdReference.ifEmpty { placement }
        }
        return if (usePreloader) preloader.take(placement) else null
    }

    private fun isLoadInFlight(): Boolean =
        isLoading && AdGate.now() - loadStartedAt < STALE_LOAD_MILLIS

    private fun isBusy(): Boolean {
        if (isHandlerRunningInstant || FirebaseValue.IS_INTER_SHOWING) return true
        return isShowInProgress && AdGate.now() - showStartedAt < STALE_SHOW_MILLIS
    }

    private fun loadingProgress(activity: Activity) {
        dismissLoading()
        adLoadingDialog = AdLoadingDialog(activity).also { it.showAlertDialog() }
    }

    private fun dismissLoading() {
        adLoadingDialog?.dismissAlertDialog()
        adLoadingDialog = null
    }

    fun hasAd(): Boolean = hasReadyAd()

    @Deprecated("Has no effect; kept for source compatibility.")
    fun isExitAppCall() {
        isExitAppCall = true
    }

    fun android15Support() {
        if (Build.VERSION.SDK_INT >= 35) {
            rewardedAd?.setImmersiveMode(true)
        }
    }

    fun removeCallBacksInstant() {
        isHandlerRunningInstant = false
        pendingShowPlacement = null
        handlerAd.removeCallbacks(runnableInstant)
    }

    // endregion

    // region requests

    private fun requestAd(placement: String, context: Context, onDemand: Boolean) {
        try {
            if (!AdGate.canRequestAds(context)) {
                if (onDemand) {
                    dismissLoading()
                    notifyTerminal(failed = false)
                }
                return
            }
            if (onDemand) startOnDemandWait(context as? Activity, placement)
            preloaderContext = context.applicationContext
            if (usePreloader) {
                // Keeps the preloader in sync with Firebase (starts it, or restarts it when the
                // buffer size changed) even when an ad is already buffered.
                preloader.ensureStarted(
                    context, placement, FetchConfig.getRewardedInterstitialId(placement),
                    FirebaseValue.REWARDED_INTERSTITIAL_PRELOAD_BUFFER_SIZE,
                    onStartFailed = { loadInstant(placement, context) }
                )
            }

            if (hasReadyAd()) {
                if (onDemand) deliverOnDemand()
                return
            }
            // Preload mode: a waiting flow is served by the preloader's onPreloaded callback.
            if (usePreloader) return
            preloader.stopAll() // Firebase switched preload off: back to instant loading
            loadInstant(placement, context)
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                context,
                adType = "REWARDED_INTERSTITIAL",
                stage = "LOAD",
                placement = placement,
                throwable = e,
                message = "Rewarded interstitial request failed."
            )
            preloadListener?.onAdFailed()
            preloadListener = null
            if (isHandlerRunningInstant || onDemand) {
                removeCallBacksInstant()
                dismissLoading()
                notifyTerminal(failed = true)
            }
        }
    }

    /** Instant mode: one single load, shown when the user is waiting for it. */
    private fun loadInstant(placement: String, context: Context) {
        try {
            if (isLoadInFlight()) return

            isLoading = true
            loadStartedAt = AdGate.now()
            AdClickDurationTracker.adRequestCalling(
                context, adType = AdType.REWARDED_INTERSTITIAL, adIdReferenceName = placement
            )
            val adUnitId = FetchConfig.getRewardedInterstitialId(placement)
            val onLoadFailed = {
                isLoading = false
                AdClickDurationTracker.adRequestFail(
                    context, adType = AdType.REWARDED_INTERSTITIAL, adIdReferenceName = placement
                )
                preloadListener?.onAdFailed()
                preloadListener = null
                if (isHandlerRunningInstant) {
                    removeCallBacksInstant()
                    dismissLoading()
                    notifyTerminal(failed = true)
                }
            }
            IkAdSdk.whenSdkReady(context, onUnavailable = onLoadFailed) {
                RewardedInterstitialAd.load(
                    AdRequest.Builder(adUnitId).build(),
                    object : AdLoadCallback<RewardedInterstitialAd> {
                        override fun onAdLoaded(p0: RewardedInterstitialAd) = onMain {
                            isLoading = false
                            rewardedAd = p0
                            adLoadedAt = AdGate.now()
                            adIdReference = placement
                            AdClickDurationTracker.adRequestMatch(
                                context, adType = AdType.REWARDED_INTERSTITIAL, adIdReferenceName = placement
                            )
                            preloadListener?.onAdLoaded()
                            preloadListener = null
                            if (pendingShowPlacement != null && isHandlerRunningInstant) {
                                flowListener?.onAdLoaded()
                                deliverOnDemand()
                            }
                        }

                        override fun onAdFailedToLoad(p0: LoadAdError) = onMain(onLoadFailed)
                    })
            }
        } catch (e: Exception) {
            isLoading = false
            AdClickDurationTracker.error(
                context,
                adType = "REWARDED_INTERSTITIAL",
                stage = "LOAD",
                placement = placement,
                throwable = e,
                message = "Rewarded interstitial load flow failed."
            )
            preloadListener?.onAdFailed()
            preloadListener = null
            if (isHandlerRunningInstant) {
                removeCallBacksInstant()
                dismissLoading()
                notifyTerminal(failed = true)
            }
        }
    }

    private fun startOnDemandWait(activity: Activity?, placement: String) {
        if (isHandlerRunningInstant) return
        pendingShowPlacement = placement
        isHandlerRunningInstant = true
        handlerAd.postDelayed(runnableInstant, ON_DEMAND_TIMEOUT_MILLIS)
        if (activity != null) {
            activityRef = WeakReference(activity)
            loadingProgress(activity)
        }
    }

    private fun deliverOnDemand() {
        val placement = pendingShowPlacement ?: return
        removeCallBacksInstant()
        val activity = currentActivity()
        if (activity == null) {
            dismissLoading()
            notifyTerminal(failed = false)
            return
        }
        isShowInProgress = true
        showStartedAt = AdGate.now()
        showFullScreen(activity, placement)
    }

    /**
     * Preloads an ad. [interstitialControllerListener] only receives onAdLoaded / onAdFailed
     * for this preload request; it never affects a show flow.
     */
    fun preLoadAd(
        adIdReferenceName: String,
        mContext: Activity,
        interstitialControllerListener: RewardedInterstitialControllerListener
    ) {
        wantedPreloadPlacement = adIdReferenceName
        wantedPreloadContext = mContext.applicationContext
        if (hasReadyAd()) {
            interstitialControllerListener.onAdLoaded()
            return
        }
        if (!AdGate.canRequestAds(mContext)) {
            interstitialControllerListener.onAdFailed()
            return
        }
        preloadListener = interstitialControllerListener
        requestAd(adIdReferenceName, mContext, onDemand = false)
    }

    /** Last placement the app asked to preload, retried when ads become available again. */
    private var wantedPreloadPlacement: String? = null
    private var wantedPreloadContext: Context? = null

    /** Ads became requestable after an offline start: redo the preload that was refused. */
    internal fun onAdsAvailable() {
        val placement = wantedPreloadPlacement ?: return
        val context = wantedPreloadContext ?: return
        if (hasReadyAd() || isLoadInFlight()) return
        requestAd(placement, context, onDemand = false)
    }

    // endregion

    // region public show calls

    private fun beginFlow(
        activity: Activity, listener: RewardedInterstitialControllerListener, call: String
    ): Boolean {
        if (isBusy()) {
            AdGate.logWarn("Rewarded interstitial $call ignored: an ad is already being shown.")
            return false
        }
        flowListener = listener
        markTerminalPending()
        activityRef = WeakReference(activity)
        return true
    }

    /**
     * Counter-gated show for transition-style rewarded interstitials. Uses its own counter
     * ([FirebaseValue.rewardedInterstitialAdCount]) with the interstitial threshold, so it no
     * longer changes interstitial pacing. For a "watch an ad to get X" button use
     * [showRewardedInterstitialEveryClick].
     */
    fun showRewardedInterstitial(
        adIdString: String,
        activity: Activity,
        enable: Boolean,
        interstitialControllerListener: RewardedInterstitialControllerListener
    ) {
        if (!beginFlow(activity, interstitialControllerListener, "showRewardedInterstitial")) return
        if (!enable || !AdGate.canShowFullScreen(activity)) {
            if (enable) FirebaseValue.rewardedInterstitialAdCount++
            notifyTerminal(failed = false)
            return
        }
        val count = FirebaseValue.rewardedInterstitialAdCount
        val threshold = FirebaseValue.allAppInterstitialAdCountChange
        val splashCounter = FirebaseValue.interstitialCounterStartSplash
        val due = if (splashCounter) count >= threshold else (count == 0 || count >= threshold)
        if (due) {
            FirebaseValue.rewardedInterstitialAdCount = if (splashCounter) 0 else 1
            showOrLoad(activity, adIdString)
        } else {
            FirebaseValue.rewardedInterstitialAdCount++
            notifyTerminal(failed = false)
            if (FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE) {
                requestAd(adIdString, activity, onDemand = false)
            }
        }
    }

    /** Shows a rewarded interstitial now (no counter). Use after the user opted in. */
    fun showRewardedInterstitialEveryClick(
        adIdString: String,
        activity: Activity,
        enableAds: Boolean,
        interstitialControllerListener: RewardedInterstitialControllerListener
    ) {
        if (!beginFlow(activity, interstitialControllerListener, "showRewardedInterstitialEveryClick")) return
        if (!enableAds || !AdGate.canShowFullScreen(activity)) {
            notifyTerminal(failed = false)
            return
        }
        showOrLoad(activity, adIdString)
    }

    private fun showOrLoad(activity: Activity, placement: String) {
        when {
            hasReadyAd() -> showReadyAd(activity, placement)
            FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE -> {
                // Preload mode: the user is told no ad is ready instead of waiting.
                notifyTerminal(failed = true)
                requestAd(placement, activity, onDemand = false)
            }

            else -> requestAd(placement, activity, onDemand = true)
        }
    }

    // endregion

    // region show

    private fun showReadyAd(activity: Activity, placement: String) {
        isShowInProgress = true
        showStartedAt = AdGate.now()
        if (FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE && !FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_PROGRESS_ENABLE) {
            showFullScreen(activity, placement)
        } else {
            loadingProgress(activity)
            handlerAd.postDelayed({ showFullScreen(activity, placement) }, LOADING_DIALOG_MILLIS)
        }
    }

    private fun showFullScreen(activity: Activity, reloadPlacement: String) {
        dismissLoading()
        if (!AdGate.canShowFullScreenNow(activity)) {
            isShowInProgress = false
            notifyTerminal(failed = false)
            return
        }
        val (ad, trackedPlacement) = takeReadyAd(reloadPlacement) ?: run {
            isShowInProgress = false
            notifyTerminal(failed = false)
            return
        }
        isRewardComplete = false

        if (Build.VERSION.SDK_INT >= 35) ad.setImmersiveMode(true)
        ad.adEventCallback = object : RewardedInterstitialAdEventCallback {
            // One impression = one paid event: the SDK has been seen reporting it twice.
            private val paidReported = java.util.concurrent.atomic.AtomicBoolean(false)

            override fun onAdPaid(value: AdValue) {
                if (!paidReported.compareAndSet(false, true)) return
                AdRevenueTracker.onPaid(
                    activity, AdType.REWARDED_INTERSTITIAL, trackedPlacement, ad.adUnitId, value, ad.getResponseInfo()
                )
            }

            override fun onAdClicked() = onMain {
                AdClickDurationTracker.startTracking(
                    activity, adType = AdType.REWARDED_INTERSTITIAL, adIdReferenceName = trackedPlacement
                )
            }

            override fun onAdShowedFullScreenContent() = onMain {
                FirebaseValue.IS_INTER_SHOWING = true
                dismissLoading()
            }

            override fun onAdDismissedFullScreenContent() = onMain {
                AdGate.noteFullScreenAdClosed()
                FirebaseValue.IS_INTER_SHOWING = false
                isShowInProgress = false
                dismissLoading()
                if (canDispatchTerminalCallback) {
                    flowListener?.onAdRewardGranted(isRewardComplete)
                }
                notifyTerminal(failed = false)
                if (AdKeys.iapScreenShow) {
                    AdKeys.iapScreenShow = false
                    flowListener?.onIapShow()
                }
                if (FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE) {
                    requestAd(reloadPlacement, activity, onDemand = false)
                }
            }

            override fun onAdFailedToShowFullScreenContent(p0: FullScreenContentError) = onMain {
                AdGate.noteFullScreenAdClosed()
                AdClickDurationTracker.adShowFail(
                    activity, AdType.REWARDED_INTERSTITIAL, trackedPlacement, p0.message
                )
                FirebaseValue.IS_INTER_SHOWING = false
                isShowInProgress = false
                dismissLoading()
                notifyTerminal(failed = true)
                if (FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE) {
                    requestAd(reloadPlacement, activity, onDemand = false)
                }
            }
        }
        try {
            AdGate.noteFullScreenAdShow()
            ad.show(activity) { rewardItem -> onMain {
                isRewardComplete = true
                flowListener?.onUserEarnedReward(rewardItem.type, rewardItem.amount)
                AdClickDurationTracker.userEarnedRewardedValue(
                    activity, rewardItem.type, rewardItem.amount
                )
            } }
            AdClickDurationTracker.adShow(
                activity, adType = AdType.REWARDED_INTERSTITIAL, adIdReferenceName = trackedPlacement
            )
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                activity,
                adType = "REWARDED_INTERSTITIAL",
                stage = "SHOW",
                placement = trackedPlacement,
                throwable = e,
                message = "Rewarded interstitial show failed."
            )
            FirebaseValue.IS_INTER_SHOWING = false
            isShowInProgress = false
            notifyTerminal(failed = true)
        }
    }

    // endregion
}
