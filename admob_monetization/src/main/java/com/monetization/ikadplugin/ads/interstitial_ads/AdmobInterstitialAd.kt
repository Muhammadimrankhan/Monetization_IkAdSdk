package com.monetization.ikadplugin.ads.interstitial_ads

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
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdPreloader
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
 * Interstitial controller (XML and Compose share this singleton).
 *
 * Flow guarantees since 0.1.33:
 * - Every public show call ends in exactly one [InterstitialControllerListener.onAdClosed].
 * - The splash flow always ends within [FirebaseValue.SPLASH_TIME] seconds, even when a
 *   preload is already in flight, and an ad that loads after the splash gave up is only
 *   cached, never shown late.
 * - A tap while an ad is on its way (dialog showing / ad on screen) is ignored instead of
 *   showing the same ad twice.
 * - Every request checks consent and the remote kill switch; every show re-checks purchase,
 *   app foreground state and that the activity is still alive.
 */
class AdmobInterstitialAd {

    companion object {

        @Volatile
        private var instance: AdmobInterstitialAd? = null

        fun getInstance(): AdmobInterstitialAd {
            return instance ?: synchronized(this) {
                instance ?: AdmobInterstitialAd().also { instance = it }
            }
        }

        private const val ON_DEMAND_TIMEOUT_MILLIS = 6000L
        private const val LOADING_DIALOG_MILLIS = 1000L
        private const val STALE_LOAD_MILLIS = 60_000L
        private const val STALE_SHOW_MILLIS = 30_000L
        private const val DEFAULT_SPLASH_SECONDS = 13L
    }

    private val handlerAd: Handler = Handler(Looper.getMainLooper())

    /** Application context for preloader analytics (no activity is needed or kept). */
    private var preloaderContext: Context? = null

    /** Next-Gen preloader, used while Firebase preload is on (buffer size from Firebase). */
    private val preloader = NextGenPreloader("Interstitial", InterstitialAdPreloader, FetchConfig::getInterstitialId).also {
        it.listener = object : NextGenPreloader.Listener {
            override fun onPreloaded(placement: String) {
                preloaderContext?.let { ctx ->
                    AdClickDurationTracker.adRequestMatch(
                        ctx, adType = AdType.INTERSTITIAL, adIdReferenceName = placement
                    )
                }
                onSplashAdAvailable()
                if (pendingShowPlacement != null && isHandlerRunningInstant) deliverOnDemand()
            }

            override fun onPreloadFailed(placement: String) {
                preloaderContext?.let { ctx ->
                    AdClickDurationTracker.adRequestFail(
                        ctx, adType = AdType.INTERSTITIAL, adIdReferenceName = placement
                    )
                }
                if (hasReadyAd()) return // a refill failed, but an ad is still buffered
                onSplashAdFailed()
                if (isHandlerRunningInstant) {
                    removeCallBacksInstant()
                    dismissLoading()
                    notifyAdClosedOnce()
                }
            }
        }
    }

    // Cached ad
    private var admobInterAd: InterstitialAd? = null
    private var adLoadedAt = 0L
    private var adIdReference = ""

    // In-flight request
    private var isLoading = false
    private var loadStartedAt = 0L

    // Current flow
    private var mInterstitialControllerListener: InterstitialControllerListener? = null
    private var canDispatchTerminalCallback = false
    private var activityRef: WeakReference<Activity>? = null
    private var adLoadingDialog: AdLoadingDialog? = null

    // Splash flow
    private var isHandlerRunning = false
    private var isSplashWaiting = false
    private var isPauseDone = false

    // On-demand flow (dialog up while the ad loads)
    private var isHandlerRunningInstant = false
    private var pendingShowPlacement: String? = null

    // Show in progress (between the show decision and dismiss)
    private var isShowInProgress = false
    private var showStartedAt = 0L

    @Suppress("unused")
    private var isExitAppCall = false

    private val runnableInstant = Runnable {
        if (isHandlerRunningInstant) {
            isHandlerRunningInstant = false
            pendingShowPlacement = null
            dismissLoading()
            notifyAdClosedOnce()
        }
    }

    private val runnable = Runnable {
        if (isHandlerRunning) {
            isHandlerRunning = false
            isSplashWaiting = false
            dismissLoading()
            notifyAdClosedOnce()
            currentActivity()?.let {
                AdClickDurationTracker.adRequestDurationEnd(
                    it, adType = AdType.INTERSTITIAL, adIdReferenceName = "Splash"
                )
            }
        }
    }

    // region terminal callback

    private fun markTerminalPending() {
        canDispatchTerminalCallback = true
    }

    private fun notifyAdClosedOnce() {
        if (!canDispatchTerminalCallback) return
        canDispatchTerminalCallback = false
        mInterstitialControllerListener?.onAdClosed()
    }

    private fun closeHandler(delay: Long) {
        handlerAd.postDelayed({ notifyAdClosedOnce() }, delay)
    }

    // endregion

    // region state helpers

    private fun currentActivity(): Activity? = activityRef?.get()?.takeIf { AdGate.isAlive(it) }

    /** Ad from an instant (single) load, if still fresh. */
    private fun cachedAd(): InterstitialAd? {
        val ad = admobInterAd ?: return null
        if (!AdGate.isFresh(adLoadedAt)) {
            // Interstitials must be shown within an hour of loading.
            admobInterAd = null
            adLoadedAt = 0L
            return null
        }
        return ad
    }

    /** NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE: ads come from the Next-Gen preloader API. */
    private val usePreloader: Boolean get() = FirebaseValue.NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE

    /**
     * INTERSTITIAL_PRE_LOAD_ENABLE (and Next-Gen off): one ad is loaded with InterstitialAd.load()
     * after every show and kept ready; a failed reload is retried one call before the counter.
     */
    private val useManualPreload: Boolean
        get() = FirebaseValue.INTERSTITIAL_PRE_LOAD_ENABLE && !FirebaseValue.NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE

    /** Either preload mode: a missing ad skips the turn instead of loading with a dialog. */
    private val isPreloadMode: Boolean
        get() = FirebaseValue.INTERSTITIAL_PRE_LOAD_ENABLE || FirebaseValue.NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE

    private var bothModesWarned = false

    private fun warnIfBothModes() {
        if (bothModesWarned) return
        if (FirebaseValue.INTERSTITIAL_PRE_LOAD_ENABLE && FirebaseValue.NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE) {
            bothModesWarned = true
            AdGate.logWarn(
                "Interstitial: INTERSTITIAL_PRE_LOAD_ENABLE and NEXTGEN_INTERSTITIAL_PRE_LOAD_ENABLE " +
                        "are both on; the Next-Gen preloader is used."
            )
        }
    }

    private fun hasReadyAd(): Boolean = cachedAd() != null || (usePreloader && preloader.hasAd())

    /**
     * Consumes the ad to show: a cached instant-load ad first, then the preloader buffer
     * (preferring [placement]'s ad unit). Returns the ad and the placement it was loaded for.
     */
    private fun takeReadyAd(placement: String): Pair<InterstitialAd, String>? {
        cachedAd()?.let { ad ->
            admobInterAd = null
            adLoadedAt = 0L
            return ad to adIdReference.ifEmpty { placement }
        }
        return if (usePreloader) preloader.take(placement) else null
    }

    private fun isLoadInFlight(): Boolean {
        return isLoading && AdGate.now() - loadStartedAt < STALE_LOAD_MILLIS
    }

    private fun isBusy(): Boolean {
        if (isHandlerRunningInstant || FirebaseValue.IS_INTER_SHOWING) return true
        return isShowInProgress && AdGate.now() - showStartedAt < STALE_SHOW_MILLIS
    }

    private fun splashTimeoutMillis(): Long {
        val seconds = if (FirebaseValue.SPLASH_TIME > 0) FirebaseValue.SPLASH_TIME else DEFAULT_SPLASH_SECONDS
        return seconds * 1000L
    }

    private fun loadingProgress(activity: Activity) {
        dismissLoading()
        adLoadingDialog = AdLoadingDialog(activity).also { it.showAlertDialog() }
    }

    private fun dismissLoading() {
        adLoadingDialog?.dismissAlertDialog()
        adLoadingDialog = null
    }

    // endregion

    // region splash

    fun resetSplash() {
        isExitAppCall = false
        mInterstitialControllerListener = null
        isPauseDone = false
        isSplashWaiting = false
        removeCallBacks()
    }

    fun hasAd(): Boolean = hasReadyAd()

    fun pauseAd() {
        isPauseDone = true
        removeCallBacks()
    }

    /** Stops the splash timeout. */
    fun removeCallBacks() {
        isHandlerRunning = false
        handlerAd.removeCallbacks(runnable)
    }

    fun onDestroy() {
        removeCallBacks()
        isSplashWaiting = false
        dismissLoading()
    }

    private fun startHandler() {
        removeCallBacks()
        isHandlerRunning = true
        handlerAd.postDelayed(runnable, splashTimeoutMillis())
    }

    fun resumeAd(activity: Activity, enable: Boolean) {
        if (!isPauseDone || FirebaseValue.IS_INTER_SHOWING) return
        isPauseDone = false
        // Only the splash flow resumes; a plain resume after the splash finished never shows an ad.
        if (!isSplashWaiting) return
        activityRef = WeakReference(activity)
        when {
            hasReadyAd() -> handlerAd.postDelayed({
                showSplashInterstitial(activity, enable)
            }, LOADING_DIALOG_MILLIS)

            isLoadInFlight() -> startHandler()
            else -> {
                isSplashWaiting = false
                notifyAdClosedOnce()
            }
        }
    }

    fun initAdMobSplash(
        adId: String,
        context: Activity,
        enable: Boolean,
        interstitialControllerListener: InterstitialControllerListener
    ) {
        mInterstitialControllerListener = interstitialControllerListener
        markTerminalPending()
        if (!enable || !AdGate.canRequestAds(context)) {
            isSplashWaiting = false
            closeHandler(1000)
            return
        }
        isExitAppCall = false
        isPauseDone = false
        activityRef = WeakReference(context)
        adIdReference = adId
        isSplashWaiting = true

        if (hasReadyAd()) {
            interstitialControllerListener.onAdLoaded()
            showSplashInterstitial(context, true)
            return
        }
        // The timeout starts before anything else, so the splash always ends even when the
        // request below is skipped because another load is already in flight.
        startHandler()
        requestAd(adId, context, onDemand = false)
    }

    /** Called when a request finishes while the splash may be waiting for it. */
    private fun onSplashAdAvailable() {
        if (!isSplashWaiting) return // splash already gave up: keep the ad cached, never show it late
        if (isPauseDone) return // resumeAd() shows it
        val activity = currentActivity()
        if (activity == null) {
            isSplashWaiting = false
            removeCallBacks()
            notifyAdClosedOnce()
            return
        }
        mInterstitialControllerListener?.onAdLoaded()
        showSplashInterstitial(activity, true)
    }

    private fun onSplashAdFailed() {
        if (!isSplashWaiting || isPauseDone) return
        isSplashWaiting = false
        removeCallBacks()
        notifyAdClosedOnce()
    }

    fun showSplashInterstitial(activity: Activity, enable: Boolean) {
        removeCallBacks()
        isSplashWaiting = false
        if (isPauseDone || !enable || isBusy() || !AdGate.canShowCachedFullScreen(activity)) {
            notifyAdClosedOnce()
            return
        }
        if (!hasReadyAd()) {
            notifyAdClosedOnce()
            return
        }
        activityRef = WeakReference(activity)
        isShowInProgress = true
        showStartedAt = AdGate.now()
        loadingProgress(activity)
        handlerAd.postDelayed({ showFullScreen(activity, adIdReference) }, LOADING_DIALOG_MILLIS)
    }

    // endregion

    // region requests

    /**
     * Single request path.
     * @param onDemand true when the user is waiting for this ad: a loading dialog and a
     * [ON_DEMAND_TIMEOUT_MILLIS] timeout are shown, and the ad is shown as soon as it loads.
     * If a request is already in flight the flow attaches to it instead of being dropped.
     */
    private fun requestAd(placement: String, context: Context, onDemand: Boolean) {
        try {
            if (!AdGate.canRequestAds(context)) {
                if (onDemand) {
                    dismissLoading()
                    isShowInProgress = false
                    notifyAdClosedOnce()
                }
                return
            }
            warnIfBothModes()
            if (onDemand) startOnDemandWait(context as? Activity, placement)
            preloaderContext = context.applicationContext
            if (usePreloader) {
                // Keeps the preloader in sync with Firebase (starts it, or restarts it when the
                // buffer size changed) even when an ad is already buffered.
                preloader.ensureStarted(
                    context, placement, FetchConfig.getInterstitialId(placement),
                    FirebaseValue.INTERSTITIAL_PRELOAD_BUFFER_SIZE,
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
                adType = "INTERSTITIAL",
                stage = "LOAD",
                placement = placement,
                throwable = e,
                message = "Interstitial request failed."
            )
            onSplashAdFailed()
            if (isHandlerRunningInstant || onDemand) {
                removeCallBacksInstant()
                dismissLoading()
                isShowInProgress = false
                notifyAdClosedOnce()
            }
        }
    }

    /** Instant mode: one single load, shown when the user (or splash) is waiting for it. */
    private fun loadInstant(placement: String, context: Context) {
        try {
            if (isLoadInFlight()) return // its callback serves this flow too

            isLoading = true
            loadStartedAt = AdGate.now()
            AdClickDurationTracker.adRequestCalling(
                context, adType = AdType.INTERSTITIAL, adIdReferenceName = placement
            )
            val adUnitId = FetchConfig.getInterstitialId(placement)
            val onLoadFailed = {
                isLoading = false
                AdClickDurationTracker.adRequestFail(
                    context, adType = AdType.INTERSTITIAL, adIdReferenceName = placement
                )
                onSplashAdFailed()
                if (isHandlerRunningInstant) {
                    removeCallBacksInstant()
                    dismissLoading()
                    notifyAdClosedOnce()
                }
            }
            IkAdSdk.whenSdkReady(context, onUnavailable = onLoadFailed) {
                InterstitialAd.load(
                    AdRequest.Builder(adUnitId).build(),
                    object : AdLoadCallback<InterstitialAd> {
                        override fun onAdLoaded(ad: InterstitialAd) = onMain {
                            isLoading = false
                            admobInterAd = ad
                            adLoadedAt = AdGate.now()
                            adIdReference = placement
                            AdClickDurationTracker.adRequestMatch(
                                context, adType = AdType.INTERSTITIAL, adIdReferenceName = placement
                            )
                            onSplashAdAvailable()
                            if (pendingShowPlacement != null && isHandlerRunningInstant) {
                                deliverOnDemand()
                            }
                        }

                        override fun onAdFailedToLoad(adError: LoadAdError) = onMain(onLoadFailed)
                    })
            }
        } catch (e: Exception) {
            isLoading = false
            AdClickDurationTracker.error(
                context,
                adType = "INTERSTITIAL",
                stage = "LOAD",
                placement = placement,
                throwable = e,
                message = "Interstitial load flow failed."
            )
            onSplashAdFailed()
            if (isHandlerRunningInstant) {
                removeCallBacksInstant()
                dismissLoading()
                isShowInProgress = false
                notifyAdClosedOnce()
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
            notifyAdClosedOnce()
            return
        }
        isShowInProgress = true
        showStartedAt = AdGate.now()
        showFullScreen(activity, placement)
    }

    fun preLoadAd(adIdReferenceName: String, mContext: Activity) {
        wantedPreloadPlacement = adIdReferenceName
        wantedPreloadContext = mContext.applicationContext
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

    fun removeCallBacksInstant() {
        isHandlerRunningInstant = false
        pendingShowPlacement = null
        handlerAd.removeCallbacks(runnableInstant)
    }

    // endregion

    // region counter

    fun resetInterstitialCounter() {
        FirebaseValue.allAppInterstitialAdCount = 0
    }

    /**
     * An app open ad was dismissed: restart the counter as if an interstitial had just been shown.
     * In main mode (interstitialCounterStartSplash = false) that value is 1, because 0 means
     * "show on the next call" there.
     */
    internal fun onAppOpenAdDismissed() {
        val before = FirebaseValue.allAppInterstitialAdCount
        if (FirebaseValue.RESET_INTERSTITIAL_COUNTER_AFTER_OPEN_AD_ENABLE) {
            FirebaseValue.allAppInterstitialAdCount =
                if (FirebaseValue.interstitialCounterStartSplash) 0 else 1
        }
        AdGate.logInfo(
            "App open ad dismissed: interstitial counter $before -> ${FirebaseValue.allAppInterstitialAdCount}"
        )
    }

    fun counterUpdateInterstitialCounter(counterEnable: Boolean) {
        if (counterEnable) {
            FirebaseValue.allAppInterstitialAdCount++
        }
    }

    /**
     * @param splashCounter true: show when count >= threshold and reset to 0 (the
     * interstitialCounterStartSplash mode); false: show on the first call and then every
     * threshold calls, resetting to 1.
     * @param waitForMissingAd true: when no ad is cached, load one with a dialog and show it;
     * false: skip this turn and preload in the background.
     */
    private fun runCounter(
        activity: Activity, placement: String, splashCounter: Boolean, waitForMissingAd: Boolean
    ) {
        val count = FirebaseValue.allAppInterstitialAdCount
        val threshold = FirebaseValue.allAppInterstitialAdCountChange
        val due = if (splashCounter) count >= threshold else (count == 0 || count >= threshold)
        if (due) {
            FirebaseValue.allAppInterstitialAdCount = if (splashCounter) 0 else 1
            when {
                hasReadyAd() -> showReadyAd(activity, placement)
                waitForMissingAd -> requestAd(placement, activity, onDemand = true)
                else -> {
                    notifyAdClosedOnce()
                    requestAd(placement, activity, onDemand = false)
                }
            }
        } else {
            FirebaseValue.allAppInterstitialAdCount++
            notifyAdClosedOnce()
            when {
                // Keeps the Next-Gen preloader running; it refills its buffer itself.
                usePreloader -> requestAd(placement, activity, onDemand = false)
                // Manual preload: the next call shows an ad, so make sure one is ready (or
                // loading). This retries a reload that failed after the last show.
                useManualPreload && FirebaseValue.allAppInterstitialAdCount >= threshold -> {
                    val ready = hasReadyAd()
                    AdGate.logInfo("Interstitial manual preload check before counter: ready=$ready")
                    if (!ready) requestAd(placement, activity, onDemand = false)
                }
            }
        }
    }

    // endregion

    // region public show calls

    /** Returns false (and logs) when another interstitial flow is already running. */
    private fun beginFlow(
        activity: Activity, listener: InterstitialControllerListener, call: String
    ): Boolean {
        if (isBusy()) {
            AdGate.logWarn("Interstitial $call ignored: another interstitial is already being shown.")
            return false
        }
        mInterstitialControllerListener = listener
        markTerminalPending()
        activityRef = WeakReference(activity)
        return true
    }

    fun showInterstitial(
        adIdString: String,
        activity: Activity,
        enable: Boolean,
        interstitialControllerListener: InterstitialControllerListener
    ) {
        if (!beginFlow(activity, interstitialControllerListener, "showInterstitial")) return
        if (!enable || !AdGate.canShowFullScreen(activity)) {
            if (enable) FirebaseValue.allAppInterstitialAdCount++
            notifyAdClosedOnce()
            return
        }
        runCounter(
            activity, adIdString,
            splashCounter = FirebaseValue.interstitialCounterStartSplash,
            waitForMissingAd = !isPreloadMode
        )
    }

    fun showInterstitialPreLoad(
        adIdString: String,
        activity: Activity,
        enable: Boolean,
        interstitialControllerListener: InterstitialControllerListener
    ) {
        if (!beginFlow(activity, interstitialControllerListener, "showInterstitialPreLoad")) return
        if (!enable || !AdGate.canShowFullScreen(activity)) {
            if (enable) FirebaseValue.allAppInterstitialAdCount++
            notifyAdClosedOnce()
            return
        }
        runCounter(
            activity, adIdString,
            splashCounter = FirebaseValue.interstitialCounterStartSplash,
            waitForMissingAd = true
        )
    }

    fun showInterstitialClickAndBack(
        isBackPressAdShow: Boolean,
        adIdString: String,
        activity: Activity,
        enable: Boolean,
        interstitialControllerListener: InterstitialControllerListener
    ) {
        if (!beginFlow(activity, interstitialControllerListener, "showInterstitialClickAndBack")) return
        if (!isBackPressAdShow || !enable || !AdGate.canShowFullScreen(activity)) {
            notifyAdClosedOnce()
            return
        }
        runCounter(
            activity, adIdString,
            splashCounter = FirebaseValue.interstitialCounterStartSplash,
            waitForMissingAd = !isPreloadMode
        )
    }

    fun showInterstitialEveryClick(
        adIdString: String,
        activity: Activity,
        enableAds: Boolean,
        interstitialControllerListener: InterstitialControllerListener
    ) {
        if (!beginFlow(activity, interstitialControllerListener, "showInterstitialEveryClick")) return
        if (!enableAds || !AdGate.canShowFullScreen(activity)) {
            notifyAdClosedOnce()
            return
        }
        when {
            hasReadyAd() -> showReadyAd(activity, adIdString)
            isPreloadMode -> {
                notifyAdClosedOnce()
                requestAd(adIdString, activity, onDemand = false)
            }

            else -> requestAd(adIdString, activity, onDemand = true)
        }
    }

    fun showInterstitialIfSplashFail(
        adIdString: String,
        activity: Activity,
        enableAds: Boolean,
        interstitialControllerListener: InterstitialControllerListener
    ) {
        if (!beginFlow(activity, interstitialControllerListener, "showInterstitialIfSplashFail")) return
        if (!enableAds || !AdGate.canShowFullScreen(activity) || !hasReadyAd()) {
            notifyAdClosedOnce()
            return
        }
        showReadyAd(activity, adIdString)
    }

    @Deprecated("Has no effect; kept for source compatibility.")
    fun isExitAppCall() {
        isExitAppCall = true
    }

    fun android15Support() {
        if (Build.VERSION.SDK_INT >= 35) {
            admobInterAd?.setImmersiveMode(true)
        }
    }

    // endregion

    // region show

    /** A cached ad is ready: optionally show the 1 s loading dialog, then show it. */
    private fun showReadyAd(activity: Activity, placement: String) {
        isShowInProgress = true
        showStartedAt = AdGate.now()
        if (isPreloadMode && !FirebaseValue.INTERSTITIAL_PRE_LOAD_PROGRESS_ENABLE) {
            showFullScreen(activity, placement)
        } else {
            loadingProgress(activity)
            handlerAd.postDelayed({ showFullScreen(activity, placement) }, LOADING_DIALOG_MILLIS)
        }
    }

    /**
     * @param reloadPlacement placement used for the background reload after this ad closes.
     */
    private fun showFullScreen(activity: Activity, reloadPlacement: String) {
        dismissLoading()
        // Re-check everything after the loading delay: the user may have bought premium,
        // left the app, or closed this screen in the meantime. Only then consume an ad.
        if (!AdGate.canShowFullScreenNow(activity)) {
            isShowInProgress = false
            notifyAdClosedOnce()
            return
        }
        // Consumed before show(): a second show() can never reuse it.
        val (ad, trackedPlacement) = takeReadyAd(reloadPlacement) ?: run {
            isShowInProgress = false
            notifyAdClosedOnce()
            return
        }

        if (Build.VERSION.SDK_INT >= 35) ad.setImmersiveMode(true)
        ad.adEventCallback = object : InterstitialAdEventCallback {
            // One impression = one paid event: the SDK has been seen reporting it twice.
            private val paidReported = java.util.concurrent.atomic.AtomicBoolean(false)

            override fun onAdPaid(value: AdValue) {
                if (!paidReported.compareAndSet(false, true)) return
                AdRevenueTracker.onPaid(
                    activity, AdType.INTERSTITIAL, trackedPlacement, ad.adUnitId, value, ad.getResponseInfo()
                )
            }

            override fun onAdClicked() = onMain {
                AdClickDurationTracker.startTracking(
                    activity, adType = AdType.INTERSTITIAL, adIdReferenceName = trackedPlacement
                )
            }

            override fun onAdShowedFullScreenContent() = onMain {
                FirebaseValue.IS_INTER_SHOWING = true
                dismissLoading()
                mInterstitialControllerListener?.onSplashAdViewGone()
            }

            override fun onAdDismissedFullScreenContent() = onMain {
                finishShow()
                if (AdKeys.iapScreenShow) {
                    AdKeys.iapScreenShow = false
                    mInterstitialControllerListener?.onIapShow()
                }
                if (isPreloadMode) {
                    requestAd(reloadPlacement, activity, onDemand = false)
                }
            }

            override fun onAdFailedToShowFullScreenContent(
                fullScreenContentError: FullScreenContentError
            ) = onMain {
                AdClickDurationTracker.adShowFail(
                    activity, AdType.INTERSTITIAL, trackedPlacement, fullScreenContentError.message
                )
                finishShow()
                if (isPreloadMode) {
                    requestAd(reloadPlacement, activity, onDemand = false)
                }
            }
        }
        try {
            AdGate.noteFullScreenAdShow()
            ad.show(activity)
            AdClickDurationTracker.adShow(
                activity, adType = AdType.INTERSTITIAL, adIdReferenceName = trackedPlacement
            )
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                activity,
                adType = "INTERSTITIAL",
                stage = "SHOW",
                placement = trackedPlacement,
                throwable = e,
                message = "Interstitial show failed."
            )
            finishShow()
        }
    }

    private fun finishShow() {
        AdGate.noteFullScreenAdClosed()
        FirebaseValue.IS_INTER_SHOWING = false
        isShowInProgress = false
        dismissLoading()
        notifyAdClosedOnce()
    }

    // endregion
}
