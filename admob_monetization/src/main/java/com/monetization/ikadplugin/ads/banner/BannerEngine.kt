package com.monetization.ikadplugin.ads.banner

import android.app.Activity
import android.content.MutableContextWrapper
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRefreshCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.monetization.ikadplugin.ads.onMain
import com.monetization.ikadplugin.network_instance.IkAdSdk
import com.monetization.ikadplugin.R
import com.monetization.ikadplugin.ads.AdGate
import com.monetization.ikadplugin.ads.FirebaseValue
import com.monetization.ikadplugin.ads.NativeShimmerEffect
import com.monetization.ikadplugin.ads.NativeViewPopulate
import com.monetization.ikadplugin.ads_duration_tracker.AdClickDurationTracker
import com.monetization.ikadplugin.ads_duration_tracker.AdRevenueTracker
import com.monetization.ikadplugin.ads_duration_tracker.AdType
import com.monetization.ikadplugin.firebase_value_fetch.FetchConfig
import com.monetization.ikadplugin.pref.AdSharedPreference
import java.lang.ref.WeakReference

/**
 * Shared banner logic for [AdmobBannerAd] and the collapsible banner.
 *
 * - Preloaded banners are cached per placement and size; a frame takes its own placement first,
 *   then any cached banner of the same size.
 * - Every AdView is built on a [MutableContextWrapper]: while cached it never pins the activity
 *   that preloaded it, and it is re-pointed to the activity that shows it.
 * - A displayed banner is destroyed with its screen (Next-Gen pauses and resumes it itself).
 * - Auto-refresh of a displayed banner never puts it back into the cache.
 */
internal class BannerEngine(private val collapsible: Boolean) {

    private class Cached(val adView: AdView, val loadedAt: Long)

    private class FrameRequest(
        val placement: String,
        val activity: Activity,
        val enable: Boolean,
        val isRectangle: Boolean,
        val frame: LinearLayout,
        val loadNewAd: Boolean,
        val lifecycleOwner: LifecycleOwner?,
        val onResult: ((Boolean) -> Unit)?,
        val token: Any = Any()
    )

    private val cache = LinkedHashMap<String, Cached>()
    private val preloadsInFlight = HashMap<String, Long>()
    private val preloadWaiters = HashMap<String, MutableList<FrameRequest>>()
    private var activeFrameLoads = 0

    private val adType = AdType.BANNER

    // region keys and cache

    private fun sizeKind(isRectangle: Boolean): String = when {
        collapsible -> "collapsible"
        isRectangle -> "rect"
        else -> "adaptive"
    }

    private fun key(placement: String, isRectangle: Boolean) = "${sizeKind(isRectangle)}|$placement"

    private fun dropExpired() {
        val iterator = cache.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (!AdGate.isFresh(entry.value.loadedAt)) {
                entry.value.adView.destroy()
                iterator.remove()
            }
        }
        val now = AdGate.now()
        preloadsInFlight.entries.removeAll { now - it.value > STALE_LOAD_MILLIS }
    }

    private fun takeCached(placement: String, isRectangle: Boolean): AdView? {
        dropExpired()
        val exact = key(placement, isRectangle)
        val prefix = "${sizeKind(isRectangle)}|"
        val found = if (cache.containsKey(exact)) exact else cache.keys.firstOrNull { it.startsWith(prefix) }
        return found?.let { cache.remove(it)?.adView }
    }

    private fun preloadInFlightFor(placement: String, isRectangle: Boolean): String? {
        dropExpired()
        val exact = key(placement, isRectangle)
        val prefix = "${sizeKind(isRectangle)}|"
        return if (preloadsInFlight.containsKey(exact)) exact
        else preloadsInFlight.keys.firstOrNull { it.startsWith(prefix) }
    }

    private fun putCache(key: String, adView: AdView, creator: Activity) {
        cache.remove(key)?.adView?.destroy()
        cache[key] = Cached(adView, AdGate.now())
        releaseWhenCreatorDies(adView, creator)
    }

    fun hasAd(): Boolean {
        dropExpired()
        return cache.isNotEmpty()
    }

    fun hasAdOrLoading(): Boolean = hasAd() || preloadsInFlight.isNotEmpty() || activeFrameLoads > 0

    /** Destroys every cached (not displayed) banner. */
    fun clearCache() {
        cache.values.forEach { it.adView.destroy() }
        cache.clear()
    }

    // endregion

    // region creating banners

    private fun bannerSize(activity: Activity, isRectangle: Boolean): AdSize =
        if (!collapsible && isRectangle) AdSize.MEDIUM_RECTANGLE else NativeViewPopulate.getAdSize(activity)

    /**
     * Builds and loads an AdView. [onLoaded] / [onFailed] fire for the first load only:
     * auto-refresh results arrive on [BannerAd.bannerAdRefreshCallback] and are not re-reported.
     * Both callbacks run on the main thread.
     */
    private fun createAndLoad(
        activity: Activity,
        placement: String,
        isRectangle: Boolean,
        onLoaded: (AdView) -> Unit,
        onFailed: (AdView?) -> Unit
    ) {
        val appContext = activity.applicationContext
        val adId = FetchConfig.getBannerId(placement)
        AdClickDurationTracker.adRequestCalling(
            appContext, adType = adType, adIdReferenceName = placement
        )
        val onUnavailable = {
            AdClickDurationTracker.adRequestFail(
                appContext, adType = adType, adIdReferenceName = placement
            )
            onFailed(null)
        }
        // Every SDK object is created only once the SDK is initialized: AdView and requests
        // built earlier can throw in the Next-Gen SDK.
        IkAdSdk.whenSdkReady(appContext, onUnavailable = onUnavailable) {
            val adView = AdView(MutableContextWrapper(activity))
            val requestBuilder = BannerAdRequest.Builder(adId, bannerSize(activity, isRectangle))
            if (collapsible) {
                requestBuilder.setGoogleExtrasBundle(Bundle().apply { putString("collapsible", "bottom") })
            }
            adView.loadAd(requestBuilder.build(), object : AdLoadCallback<BannerAd> {
                override fun onAdLoaded(ad: BannerAd) {
                    // A banner already on screen keeps auto-refreshing: stop it once the user is
                    // premium (or ads are switched off) instead of serving ads until the screen closes.
                    ad.bannerAdRefreshCallback = object : BannerAdRefreshCallback {
                        override fun onAdRefreshed() = onMain { removeIfAdsOff(adView) }
                    }
                    ad.adEventCallback = object : BannerAdEventCallback {
                        override fun onAdPaid(value: AdValue) {
                            AdRevenueTracker.onPaid(
                                appContext, adType, placement, adId, value, ad.getResponseInfo()
                            )
                        }

                        override fun onAdClicked() = onMain {
                            AdClickDurationTracker.startTracking(
                                appContext, adType = adType, adIdReferenceName = placement
                            )
                        }
                    }
                    onMain {
                        AdClickDurationTracker.adRequestMatch(
                            appContext, adType = adType, adIdReferenceName = placement
                        )
                        onLoaded(adView)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) = onMain {
                    AdClickDurationTracker.adRequestFail(
                        appContext, adType = adType, adIdReferenceName = placement
                    )
                    onFailed(adView)
                }
            })
        }
    }

    private fun removeIfAdsOff(adView: AdView) {
        if (!AdSharedPreference.getInstance(adView.context).isAppPurchased && !FirebaseValue.ALL_ADS_OFF_ENABLE) return
        val frame = adView.parent as? ViewGroup
        frame?.removeView(adView)
        NativeViewPopulate.destroyBannerView(adView)
        frame?.visibility = View.GONE
    }

    // endregion

    // region lifecycle

    /** While cached, a banner must not keep the activity that preloaded it alive. */
    private fun releaseWhenCreatorDies(adView: AdView, creator: Activity) {
        val owner = creator as? LifecycleOwner ?: return
        val adViewRef = WeakReference(adView)
        val appContext = creator.applicationContext
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                owner.lifecycle.removeObserver(this)
                val view = adViewRef.get() ?: return
                if (view.parent == null) {
                    (view.context as? MutableContextWrapper)?.baseContext = appContext
                }
            }
        })
    }

    /** A displayed banner is destroyed together with its screen. */
    private fun bindToScreen(adView: AdView, owner: LifecycleOwner?) {
        owner ?: return
        val lifecycle = owner.lifecycle
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
            NativeViewPopulate.destroyBannerView(adView)
            return
        }
        val observer = BannerScreenObserver(lifecycle, adView)
        adView.setTag(R.id.ik_native_observer, observer)
        lifecycle.addObserver(observer)
    }

    internal class BannerScreenObserver(
        private val lifecycle: Lifecycle,
        adView: AdView
    ) : DefaultLifecycleObserver, NativeViewPopulate.Detachable {
        private val adViewRef = WeakReference(adView)

        override fun onDestroy(owner: LifecycleOwner) {
            adViewRef.get()?.let { view ->
                (view.parent as? ViewGroup)?.removeView(view)
                NativeViewPopulate.destroyBannerView(view)
            }
            detach()
        }

        override fun detach() {
            try {
                lifecycle.removeObserver(this)
            } catch (e: Exception) {
                AdGate.logWarn("Banner observer remove failed", e)
            }
        }
    }

    // endregion

    // region frames

    private fun isCurrent(request: FrameRequest): Boolean =
        request.frame.getTag(R.id.ik_ad_request) === request.token

    private fun hideFrame(request: FrameRequest) {
        request.frame.setTag(R.id.ik_ad_request, null)
        NativeViewPopulate.clearAdFrame(request.frame)
        request.frame.visibility = View.GONE
        request.onResult?.invoke(false)
    }

    private fun deliver(request: FrameRequest, adView: AdView) {
        val activity = request.activity
        when {
            !AdGate.isAlive(activity) -> {
                adView.destroy() // its screen is gone: nobody can see it
                if (isCurrent(request)) hideFrame(request)
            }
            AdSharedPreference.getInstance(activity).isAppPurchased || FirebaseValue.ALL_ADS_OFF_ENABLE -> {
                adView.destroy()
                if (isCurrent(request)) hideFrame(request)
            }

            !isCurrent(request) -> putCache(key(request.placement, request.isRectangle), adView, activity)
            else -> attach(request, adView)
        }
    }

    private fun attach(request: FrameRequest, adView: AdView) {
        try {
            (adView.context as? MutableContextWrapper)?.baseContext = request.activity
            (adView.parent as? ViewGroup)?.removeView(adView)
            request.frame.setTag(R.id.ik_ad_request, null)
            NativeViewPopulate.clearAdFrame(request.frame)
            request.frame.visibility = View.VISIBLE
            request.frame.addView(adView)
            bindToScreen(adView, request.lifecycleOwner ?: request.activity as? LifecycleOwner)
            AdClickDurationTracker.adShow(
                request.activity, adType = adType, adIdReferenceName = request.placement
            )
            request.onResult?.invoke(true)
            if (request.loadNewAd) {
                preload(request.placement, request.activity, request.enable, request.isRectangle)
            }
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                request.activity,
                adType = "BANNER",
                stage = "ATTACH",
                placement = request.placement,
                throwable = e,
                message = "Banner attach failed."
            )
            adView.destroy()
            hideFrame(request)
        }
    }

    private fun loadForFrame(request: FrameRequest) {
        activeFrameLoads++
        createAndLoad(
            request.activity, request.placement, request.isRectangle,
            onLoaded = { adView ->
                activeFrameLoads--
                deliver(request, adView)
            },
            onFailed = { adView ->
                activeFrameLoads--
                adView?.destroy()
                if (isCurrent(request)) hideFrame(request)
            }
        )
    }

    // endregion

    // region public entry points

    fun preload(placement: String, activity: Activity, enable: Boolean, isRectangle: Boolean) {
        try {
            if (!enable || !AdGate.canRequestAds(activity)) return
            dropExpired()
            val key = key(placement, isRectangle)
            if (cache.containsKey(key) || preloadsInFlight.containsKey(key)) return
            preloadsInFlight[key] = AdGate.now()
            createAndLoad(
                activity, placement, isRectangle,
                onLoaded = { adView ->
                    preloadsInFlight.remove(key)
                    val waiting = preloadWaiters.remove(key).orEmpty().filter { isCurrent(it) }
                    if (waiting.isEmpty()) {
                        if (AdGate.isAlive(activity)) putCache(key, adView, activity) else adView.destroy()
                    } else {
                        deliver(waiting.first(), adView)
                        waiting.drop(1).forEach { loadForFrame(it) }
                    }
                },
                onFailed = { adView ->
                    preloadsInFlight.remove(key)
                    adView?.destroy()
                    preloadWaiters.remove(key)?.forEach { if (isCurrent(it)) hideFrame(it) }
                }
            )
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                activity,
                adType = "BANNER",
                stage = "PRELOAD",
                placement = placement,
                throwable = e,
                message = "Banner preload failed."
            )
        }
    }

    fun show(
        placement: String,
        activity: Activity,
        enable: Boolean,
        isRectangle: Boolean,
        frame: LinearLayout,
        loadNewAd: Boolean,
        lifecycleOwner: LifecycleOwner? = null,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        val request = FrameRequest(
            placement, activity, enable, isRectangle, frame, loadNewAd, lifecycleOwner, onResult
        )
        try {
            if (!enable || !AdGate.canRequestAds(activity)) {
                hideFrame(request)
                return
            }
            frame.setTag(R.id.ik_ad_request, request.token)
            val cached = takeCached(placement, isRectangle)
            if (cached != null) {
                attach(request, cached)
                return
            }
            NativeShimmerEffect.addBannerShimmerLayout(frame, activity, !collapsible && isRectangle)
            val preload = preloadInFlightFor(placement, isRectangle)
            if (preload != null) {
                preloadWaiters.getOrPut(preload) { mutableListOf() }.add(request)
                return
            }
            loadForFrame(request)
        } catch (e: Exception) {
            AdClickDurationTracker.error(
                activity,
                adType = "BANNER",
                stage = "SHOW",
                placement = placement,
                throwable = e,
                message = "Banner show failed."
            )
            hideFrame(request)
        }
    }

    // endregion

    private companion object {
        const val STALE_LOAD_MILLIS = 60_000L
    }
}
