package com.monetization.ikadplugin.ads.native_ads

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleOwner
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.VideoOptions
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoadResult
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdPreloader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.monetization.ikadplugin.ads.NextGen
import com.monetization.ikadplugin.ads.NextGenPreloader
import com.monetization.ikadplugin.ads.onMain
import com.monetization.ikadplugin.network_instance.IkAdSdk
import com.monetization.ikadplugin.R
import com.monetization.ikadplugin.ads.AdGate
import com.monetization.ikadplugin.ads.FirebaseValue
import com.monetization.ikadplugin.ads.NativeShimmerEffect.addShimmerLayout
import com.monetization.ikadplugin.ads.NativeViewPopulate
import com.monetization.ikadplugin.ads.NativeViewPopulate.findActivity
import com.monetization.ikadplugin.ads_duration_tracker.AdClickDurationTracker
import com.monetization.ikadplugin.ads_duration_tracker.AdRevenueTracker
import com.monetization.ikadplugin.ads_duration_tracker.AdType
import com.monetization.ikadplugin.firebase_value_fetch.FetchConfig
import com.monetization.ikadplugin.pref.AdSharedPreference

/**
 * Native ad controller.
 *
 * Since 0.1.33:
 * - Preloaded ads are cached per placement (a populate call takes the ad of its own placement
 *   first and falls back to any other cached ad, as before).
 * - Every frame gets its own request, so two native slots on one screen both fill.
 * - A frame that asks while a preload is in flight shows the shimmer and receives that ad.
 * - An ad that arrives after its screen was destroyed is destroyed, never shown.
 * - When ads are off (premium, kill switch, no consent, offline) the frame is hidden.
 * - Cached ads expire after one hour.
 *
 * Manual preload (Firebase NATIVE_PRE_LOAD_ENABLE, off by default): after every show one ad is
 * loaded with NativeAdLoader and cached for the next populate call; when nothing is cached the
 * frame loads instantly. preLoadNativeAd(key, enable) fills the same cache.
 *
 * Next-Gen preload (Firebase NEXTGEN_NATIVE_PRE_LOAD_ENABLE, off by default, wins over manual):
 * ads come from the Next-Gen
 * [NativeAdPreloader], which keeps NATIVE_PRELOAD_BUFFER_SIZE ads ready per ad unit and refills
 * itself after every show. A frame with nothing buffered shows the shimmer and gets the next
 * preloaded ad; if the preloader fails or cannot start, it falls back to an instant load.
 * Switching the flag off destroys the preloaders and goes back to instant loading.
 */
class AdmobNativeAd {

    companion object {
        @Volatile
        private var INSTANCE: AdmobNativeAd? = null

        fun getInstance(): AdmobNativeAd {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AdmobNativeAd().also { INSTANCE = it }
            }
        }

        private const val STALE_LOAD_MILLIS = 60_000L

        /** How long a frame waits for the preloader before loading its own ad. */
        private const val PRELOADER_WAIT_MILLIS = 5_000L
    }

    private class CachedAd(val ad: NativeAd, val loadedAt: Long)

    /** Everything needed to put an ad into one frame. */
    private class FrameRequest(
        val adViewType: Int,
        val placement: String,
        val context: Context,
        val enable: Boolean,
        val frame: LinearLayout,
        val loadNewAd: Boolean,
        val ctaColorPosition: Int,
        val lifecycleOwner: LifecycleOwner?,
        val fragmentKey: String?,
        val onResult: ((Boolean) -> Unit)?,
        val token: Any = Any()
    )

    private val cache = LinkedHashMap<String, CachedAd>()
    private val preloadsInFlight = HashMap<String, Long>()
    private val preloadWaiters = HashMap<String, MutableList<FrameRequest>>()
    private var activeFrameLoads = 0

    // region preload mode (Next-Gen preloader)

    /** NEXTGEN_NATIVE_PRE_LOAD_ENABLE: ads come from the Next-Gen preloader API. */
    private val usePreloader: Boolean get() = FirebaseValue.NEXTGEN_NATIVE_PRE_LOAD_ENABLE

    /**
     * NATIVE_PRE_LOAD_ENABLE (and Next-Gen off): after every show one ad is loaded with
     * NativeAdLoader and cached. A failed reload is not retried: the next show loads instantly.
     */
    private val useManualPreload: Boolean
        get() = FirebaseValue.NATIVE_PRE_LOAD_ENABLE && !FirebaseValue.NEXTGEN_NATIVE_PRE_LOAD_ENABLE

    private var bothModesWarned = false

    private fun warnIfBothModes() {
        if (bothModesWarned) return
        if (FirebaseValue.NATIVE_PRE_LOAD_ENABLE && FirebaseValue.NEXTGEN_NATIVE_PRE_LOAD_ENABLE) {
            bothModesWarned = true
            AdGate.logWarn(
                "Native: NATIVE_PRE_LOAD_ENABLE and NEXTGEN_NATIVE_PRE_LOAD_ENABLE are both on; " +
                        "the Next-Gen preloader is used."
            )
        }
    }

    /** Application context for preloader analytics and paid events (no activity is kept). */
    private var preloaderContext: Context? = null

    /** Frames showing the shimmer until the preloader has an ad. */
    private val preloaderWaiters = mutableListOf<FrameRequest>()

    private val preloader = NextGenPreloader("Native", NativeAdPreloader, FetchConfig::getNativeId).also {
        it.listener = object : NextGenPreloader.Listener {
            override fun onPreloaded(placement: String) {
                preloaderContext?.let { ctx ->
                    AdClickDurationTracker.adRequestMatch(
                        ctx, adType = AdType.NATIVE, adIdReferenceName = placement
                    )
                }
                serveWaiters()
            }

            override fun onPreloadFailed(placement: String) {
                preloaderContext?.let { ctx ->
                    AdClickDurationTracker.adRequestFail(
                        ctx, adType = AdType.NATIVE, adIdReferenceName = placement
                    )
                }
                serveWaiters()
                fallbackWaitersToInstant() // nothing buffered: don't leave frames on the shimmer
            }
        }
    }

    /**
     * Keeps the preloader in sync with Firebase: starts it, restarts it on a new buffer size,
     * or stops every preloader when preload mode is off.
     * @return true while preload mode is on.
     */
    private fun syncPreloader(placement: String, context: Context): Boolean {
        warnIfBothModes()
        if (!usePreloader) {
            preloader.stopAll()
            return false
        }
        preloaderContext = context.applicationContext
        val adId = FetchConfig.getNativeId(placement)
        preloader.ensureStarted(
            context, placement, adId, adId, FirebaseValue.NATIVE_PRELOAD_BUFFER_SIZE,
            buildRequest = { nativeRequest(adId) },
            // Posted: a synchronous failure must not run before the caller queued its frame.
            onStartFailed = { NextGen.post { fallbackWaitersToInstant() } }
        )
        return true
    }

    /** A buffered ad for [placement] (its own ad unit first), with its event callbacks set. */
    private fun takePreloaded(placement: String): NativeAd? {
        val (result, _) = preloader.take(placement) ?: return null
        val ad = (result as? NativeAdLoadResult.NativeAdSuccess)?.ad ?: return null
        val context = preloaderContext ?: return ad
        setEventCallback(ad, context, placement, FetchConfig.getNativeId(placement))
        return ad
    }

    private fun serveWaiters() {
        preloaderWaiters.removeAll { !isCurrent(it) }
        while (preloaderWaiters.isNotEmpty()) {
            val request = preloaderWaiters.first()
            val ad = takePreloaded(request.placement) ?: return
            preloaderWaiters.removeAt(0)
            deliver(request, ad)
        }
    }

    private fun fallbackWaitersToInstant() {
        val waiting = preloaderWaiters.filter { isCurrent(it) }
        preloaderWaiters.clear()
        waiting.forEach { loadForFrame(it) }
    }

    // endregion

    // region cache

    private fun putCache(placement: String, ad: NativeAd) {
        cache.remove(placement)?.ad?.destroy()
        cache[placement] = CachedAd(ad, AdGate.now())
    }

    private fun dropExpired() {
        val iterator = cache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!AdGate.isFresh(entry.value.loadedAt)) {
                entry.value.ad.destroy()
                iterator.remove()
            }
        }
    }

    /** The ad cached for [placement], else any cached ad (previous single-slot behaviour). */
    private fun takeCachedAd(placement: String): NativeAd? {
        dropExpired()
        val key = if (cache.containsKey(placement)) placement else cache.keys.firstOrNull()
        return key?.let { cache.remove(it)?.ad }
    }

    private fun preloadInFlightFor(placement: String): String? {
        val now = AdGate.now()
        preloadsInFlight.entries.removeAll { now - it.value > STALE_LOAD_MILLIS }
        return when {
            preloadsInFlight.containsKey(placement) -> placement
            else -> preloadsInFlight.keys.firstOrNull()
        }
    }

    fun hasLargeAdOrLoading(): Boolean {
        return hasLargeAd() || preloadInFlightFor("") != null || activeFrameLoads > 0 ||
            (usePreloader && preloader.isActive)
    }

    fun hasLargeAd(): Boolean {
        dropExpired()
        return cache.isNotEmpty() || (usePreloader && preloader.hasAd())
    }

    /**
     * Native ads shown on screen are destroyed automatically with their screen, so this no
     * longer throws away the preloaded ad meant for the next screen. Use [clearNativeCache]
     * to release preloaded ads explicitly.
     */
    @Suppress("UNUSED_PARAMETER")
    fun onDestroyNativeAd(context: Context) {
        dropExpired()
    }

    /** Destroys every preloaded (not displayed) native ad, including the preloader buffers. */
    fun clearNativeCache() {
        cache.values.forEach { it.ad.destroy() }
        cache.clear()
        preloader.stopAll()
    }

    // endregion

    // region loading

    private fun nativeRequest(adId: String): NativeAdRequest =
        NativeAdRequest.Builder(adId, listOf(NativeAd.NativeAdType.NATIVE))
            .setVideoOptions(VideoOptions.Builder().setStartMuted(true).build())
            .build()

    private fun setEventCallback(nativeAd: NativeAd, context: Context, placement: String, adId: String) {
        nativeAd.adEventCallback = object : NativeAdEventCallback {
            override fun onAdPaid(value: AdValue) {
                AdRevenueTracker.onPaid(
                    context, AdType.NATIVE, placement, adId, value, nativeAd.getResponseInfo()
                )
            }

            override fun onAdClicked() = onMain {
                AdClickDurationTracker.startTracking(
                    context, adType = AdType.NATIVE, adIdReferenceName = placement
                )
            }
        }
    }

    /** Loads one native ad. [onLoaded] / [onFailed] run on the main thread. */
    private fun load(
        placement: String,
        context: Context,
        onLoaded: (NativeAd) -> Unit,
        onFailed: () -> Unit
    ) {
        AdClickDurationTracker.adRequestCalling(
            context, adType = AdType.NATIVE, adIdReferenceName = placement
        )
        val adId = FetchConfig.getNativeId(placement)
        val onLoadFailed = {
            AdClickDurationTracker.adRequestFail(
                context, adType = AdType.NATIVE, adIdReferenceName = placement
            )
            onFailed()
        }
        IkAdSdk.whenSdkReady(context, onUnavailable = onLoadFailed) {
            // Built only once the SDK is initialized (requests built earlier can throw).
            NativeAdLoader.load(nativeRequest(adId), object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    setEventCallback(nativeAd, context, placement, adId)
                    onMain {
                        AdClickDurationTracker.adRequestMatch(
                            context, adType = AdType.NATIVE, adIdReferenceName = placement
                        )
                        onLoaded(nativeAd)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    android.util.Log.w("IkAdSdk", "Native load failed for $placement: ${adError.code} ${adError.message}")
                    onMain(onLoadFailed)
                }
            })
        }
    }

    /**
     * Preloads a native for [adIdNativeReference]. With NEXTGEN_NATIVE_PRE_LOAD_ENABLE on it
     * starts the Next-Gen preloader; otherwise it loads one ad with NativeAdLoader and caches it.
     */
    fun preLoadNativeAd(adIdNativeReference: String, context: Context, enable: Boolean) {
        try {
            if (!enable || !AdGate.canRequestAds(context)) return
            if (syncPreloader(adIdNativeReference, context)) return // the SDK keeps the buffer full
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                context,
                adType = "NATIVE",
                stage = "PRELOAD",
                placement = adIdNativeReference,
                throwable = e,
                message = "Native preload flow failed."
            )
            return
        }
        loadToCache(adIdNativeReference, context)
    }

    /**
     * Manual preload: loads one native with NativeAdLoader and keeps it ready for the next
     * populate call. Never uses the Next-Gen preloader API, whatever the Firebase values are.
     * Nothing is requested when an ad is already cached for [adIDKey] or its load is running.
     * Uses the application context the SDK kept (startSplash / any activity).
     */
    fun preLoadNativeAd(adIDKey: String, enable: Boolean) {
        val context = IkAdSdk.appContext ?: IkAdSdk.getCurrentActivity()?.applicationContext
        if (context == null) {
            AdGate.logWarn("preLoadNativeAd($adIDKey): no context yet; call IkAdSdk.startSplash() first.")
            return
        }
        if (!enable || !AdGate.canRequestAds(context)) return
        loadToCache(adIDKey, context)
    }

    /** One NativeAdLoader request whose ad is cached (or handed to a frame already waiting). */
    private fun loadToCache(adIdNativeReference: String, context: Context) {
        try {
            dropExpired()
            if (cache.containsKey(adIdNativeReference)) return
            if (preloadsInFlight.containsKey(adIdNativeReference)) return
            preloadsInFlight[adIdNativeReference] = AdGate.now()
            load(
                adIdNativeReference, context,
                onLoaded = { ad ->
                    preloadsInFlight.remove(adIdNativeReference)
                    onPreloadLoaded(adIdNativeReference, ad)
                },
                onFailed = {
                    preloadsInFlight.remove(adIdNativeReference)
                    // Frames that waited for this preload load their own ad (instant load and show).
                    preloadWaiters.remove(adIdNativeReference)?.forEach { request ->
                        if (isCurrent(request)) loadForFrame(request)
                    }
                }
            )
        } catch (e: Exception) {
            preloadsInFlight.remove(adIdNativeReference)
            AdClickDurationTracker.error(
                context,
                adType = "NATIVE",
                stage = "PRELOAD",
                placement = adIdNativeReference,
                throwable = e,
                message = "Native preload flow failed."
            )
        }
    }

    /** First frame still waiting gets the ad; other waiting frames start their own request. */
    private fun onPreloadLoaded(placement: String, ad: NativeAd) {
        val waiting = preloadWaiters.remove(placement).orEmpty().filter { isCurrent(it) }
        if (waiting.isEmpty()) {
            putCache(placement, ad)
            return
        }
        deliver(waiting.first(), ad)
        waiting.drop(1).forEach { loadForFrame(it) }
    }

    private fun loadForFrame(request: FrameRequest) {
        try {
            activeFrameLoads++
            load(
                request.placement, request.context,
                onLoaded = { ad ->
                    activeFrameLoads--
                    deliver(request, ad)
                },
                onFailed = {
                    activeFrameLoads--
                    if (isCurrent(request)) hideFrame(request)
                }
            )
        } catch (e: Exception) {
            activeFrameLoads--
            AdClickDurationTracker.error(
                request.context,
                adType = "NATIVE",
                stage = "LOAD_AND_SHOW",
                placement = request.placement,
                throwable = e,
                message = "Native load-and-show flow failed."
            )
            if (isCurrent(request)) hideFrame(request)
        }
    }

    // endregion

    // region frames

    private fun isCurrent(request: FrameRequest): Boolean =
        request.frame.getTag(R.id.ik_ad_request) === request.token

    private fun isScreenGone(context: Context): Boolean {
        val activity = context.findActivity() ?: return false
        return activity.isFinishing || activity.isDestroyed
    }

    private fun hideFrame(request: FrameRequest) {
        request.frame.setTag(R.id.ik_ad_request, null)
        NativeViewPopulate.clearAdFrame(request.frame)
        request.frame.visibility = View.GONE
        request.onResult?.invoke(false)
    }

    /** A loaded ad arrives for [request]: show it, cache it, or destroy it. */
    private fun deliver(request: FrameRequest, ad: NativeAd) {
        when {
            isScreenGone(request.context) -> ad.destroy() // nobody can ever see it
            AdSharedPreference.getInstance(request.context).isAppPurchased || FirebaseValue.ALL_ADS_OFF_ENABLE -> {
                ad.destroy()
                if (isCurrent(request)) hideFrame(request)
            }

            !isCurrent(request) -> putCache(request.placement, ad) // frame moved on; keep for later
            else -> display(request, ad)
        }
    }

    private fun display(request: FrameRequest, ad: NativeAd) {
        try {
            request.frame.setTag(R.id.ik_ad_request, null)
            NativeViewPopulate.addLargeNativeView(
                context = request.context,
                adFrame = request.frame,
                ad = ad,
                adViewType = request.adViewType,
                nativeCtaColorAdPosition = request.ctaColorPosition,
                lifecycleOwner = request.lifecycleOwner
            )
            AdClickDurationTracker.adShow(
                request.context, adType = AdType.NATIVE, adIdReferenceName = request.placement
            )
            request.fragmentKey?.let { shownFragmentAds.add(it) }
            request.onResult?.invoke(true)
            if (useManualPreload) {
                // Manual preload: keep the next native ready. A failed load is not retried here;
                // the next populate loads instantly when nothing is cached.
                AdGate.logInfo("Native manual preload after show: ${request.placement}")
                loadToCache(request.placement, request.context.applicationContext)
            } else if (request.loadNewAd) {
                preLoadNativeAd(request.placement, request.context, request.enable)
            }
        } catch (e: Exception) {
            AdClickDurationTracker.warn(
                request.context,
                adType = "NATIVE",
                stage = "POPULATE",
                placement = request.placement,
                message = "Native populate failed: ${e.message}"
            )
            ad.destroy()
            hideFrame(request)
        }
    }

    /** Shared entry for every populate / load-and-show call. */
    private fun showInFrame(request: FrameRequest) {
        try {
            if (!request.enable || !AdGate.canRequestAds(request.context)) {
                hideFrame(request)
                return
            }
            request.frame.setTag(R.id.ik_ad_request, request.token)

            val cached = takeCachedAd(request.placement)
            if (cached != null) {
                display(request, cached)
                return
            }
            if (syncPreloader(request.placement, request.context)) {
                val preloaded = takePreloaded(request.placement)
                if (preloaded != null) {
                    display(request, preloaded)
                    return
                }
                addShimmerLayout(request.frame, request.adViewType, request.context)
                preloaderWaiters.add(request) // served by onPreloaded, or falls back to instant
                // The SDK refills a used buffer only after a delay (~10 s): don't keep the
                // frame on the shimmer that long.
                NextGen.postDelayed(PRELOADER_WAIT_MILLIS, Runnable {
                    if (preloaderWaiters.remove(request) && isCurrent(request)) loadForFrame(request)
                })
                return
            }
            addShimmerLayout(request.frame, request.adViewType, request.context)
            val preload = preloadInFlightFor(request.placement)
            if (preload != null) {
                preloadWaiters.getOrPut(preload) { mutableListOf() }.add(request)
                return
            }
            loadForFrame(request)
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                request.context,
                adType = "NATIVE",
                stage = "SHOW_IN_FRAME",
                placement = request.placement,
                throwable = e,
                message = "Native show flow failed."
            )
            hideFrame(request)
        }
    }

    // endregion

    // region public API

    /**
     * @param lifecycleOwner optional owner the ad is destroyed with (pass a Fragment's
     * viewLifecycleOwner); defaults to the activity of [context].
     * @param onResult optional: true when an ad is shown in [adFrame], false when the frame
     * was hidden (ads off, no fill, error).
     */
    fun populateNativeAd(
        adViewType: Int,
        adIdNativeReference: String,
        context: Context,
        enable: Boolean,
        adFrame: LinearLayout,
        loadNewAd: Boolean = false,
        nativeCtaColorAdPosition: Int = -1,
        lifecycleOwner: LifecycleOwner? = null,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        showInFrame(
            FrameRequest(
                adViewType, adIdNativeReference, context, enable, adFrame, loadNewAd,
                nativeCtaColorAdPosition, lifecycleOwner, null, onResult
            )
        )
    }

    fun loadAndShowNativeAd(
        adIdNativeReference: String,
        adLayout: LinearLayout,
        context: Context,
        enable: Boolean,
        adViewType: Int,
        loadNewAd: Boolean = false,
        nativeCtaColorAdPosition: Int = -1
    ) {
        populateNativeAd(
            adViewType, adIdNativeReference, context, enable, adLayout, loadNewAd,
            nativeCtaColorAdPosition
        )
    }

    val shownFragmentAds = HashSet<String>()

    fun clearFragmentAdState(fragmentKey: String) {
        shownFragmentAds.remove(fragmentKey)
    }

    fun clearAllFragmentAdStates() {
        shownFragmentAds.clear()
    }

    fun populateNativeAdForFragment(
        adViewType: Int,
        adIdNativeReference: String,
        context: Context,
        enable: Boolean,
        adFrame: LinearLayout,
        loadNewAd: Boolean = false,
        nativeCtaColorAdPosition: Int = -1,
        isFragmentCall: Boolean = false,
        fragmentKey: String? = null,
        lifecycleOwner: LifecycleOwner? = null
    ) {
        val key = if (isFragmentCall && !fragmentKey.isNullOrEmpty()) fragmentKey else null
        if (key != null && shownFragmentAds.contains(key) && AdGate.canRequestAds(context) && enable) {
            return // already shown once for this fragment
        }
        showInFrame(
            FrameRequest(
                adViewType, adIdNativeReference, context, enable, adFrame, loadNewAd,
                nativeCtaColorAdPosition, lifecycleOwner, key, null
            )
        )
    }

    fun loadAndShowNativeAdForFragment(
        adIdNativeReference: String,
        adLayout: LinearLayout,
        context: Context,
        enable: Boolean,
        adViewType: Int,
        loadNewAd: Boolean = false,
        nativeCtaColorAdPosition: Int = -1,
        isFragmentCall: Boolean = false,
        fragmentKey: String? = null,
        lifecycleOwner: LifecycleOwner? = null
    ) {
        populateNativeAdForFragment(
            adViewType, adIdNativeReference, context, enable, adLayout, loadNewAd,
            nativeCtaColorAdPosition, isFragmentCall, fragmentKey, lifecycleOwner
        )
    }

    // endregion
}
