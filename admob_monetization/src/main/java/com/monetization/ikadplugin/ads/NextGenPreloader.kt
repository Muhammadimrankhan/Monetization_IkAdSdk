package com.monetization.ikadplugin.ads

import android.content.Context
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.common.AdPreloader
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.PreloadCallback
import com.google.android.libraries.ads.mobile.sdk.common.PreloadConfiguration
import com.google.android.libraries.ads.mobile.sdk.common.ResponseInfo
import com.monetization.ikadplugin.network_instance.IkAdSdk

/**
 * Wraps a GMA Next-Gen preloader (interstitial, rewarded interstitial, native, banner) for the
 * "preload" mode a controller enables from Firebase.
 *
 * - One preloader per preload ID. Full-screen and native formats use the ad unit ID; banners
 *   prefix it with the banner size kind. Placements that share an ID share its buffer, and the
 *   SDK refills the buffer itself after every [take].
 * - The buffer size comes from Firebase; a different size (or a different request, such as a
 *   new banner width) restarts that preloader.
 * - [stopAll] is used when Firebase switches the controller back to instant loading.
 * - Listener calls always run on the main thread *after* the SDK callback returned: the SDK
 *   forbids calling pollAd / start / destroy from inside its preload callbacks.
 *
 * Main thread only.
 */
internal class NextGenPreloader<T : Any>(
    private val tag: String,
    private val sdk: AdPreloader<T>,
    /** Preload ID of a placement (ad unit, from the remote network ID config). */
    private val preloadIdFor: (String) -> String
) {

    interface Listener {
        /** An ad became available for [placement]. */
        fun onPreloaded(placement: String)

        /** A preload attempt for [placement] failed (the SDK keeps retrying on its own). */
        fun onPreloadFailed(placement: String)
    }

    /** preload ID -> placement that started it. */
    private val placements = LinkedHashMap<String, String>()

    var listener: Listener? = null

    val isActive: Boolean get() = placements.isNotEmpty()

    /** Full-screen formats: the preload ID is the ad unit ID and the request is a plain one. */
    fun ensureStarted(
        context: Context,
        placement: String,
        adUnitId: String,
        bufferSize: Int,
        onStartFailed: () -> Unit
    ) = ensureStarted(
        context, placement, adUnitId, adUnitId, bufferSize,
        buildRequest = { AdRequest.Builder(adUnitId).build() },
        onStartFailed = onStartFailed
    )

    /**
     * Starts the preloader for [preloadId], or restarts it when the buffer size changed or
     * [sameRequest] says the running request no longer fits (e.g. another banner width).
     * [buildRequest] runs only after the SDK is initialized. [onStartFailed] runs when the
     * SDK is unavailable or refused to start, so the caller can fall back to an instant load.
     */
    fun ensureStarted(
        context: Context,
        placement: String,
        preloadId: String,
        adUnitId: String,
        bufferSize: Int,
        buildRequest: () -> AdRequest,
        sameRequest: (AdRequest) -> Boolean = { true },
        onStartFailed: () -> Unit
    ) {
        if (adUnitId.isBlank()) {
            onStartFailed()
            return
        }
        IkAdSdk.whenSdkReady(context, onUnavailable = onStartFailed) {
            val current = safe(null) { sdk.getConfiguration(preloadId) }
            if (current != null && current.bufferSize == bufferSize && sameRequest(current.request)) {
                placements.putIfAbsent(preloadId, placement)
                return@whenSdkReady
            }
            if (current != null) safe(false) { sdk.destroy(preloadId) } // changed remotely
            val started = safe(false) {
                sdk.start(preloadId, PreloadConfiguration(buildRequest(), bufferSize), callback)
            }
            if (started) {
                placements[preloadId] = placement
                Log.d(TAG, "$tag preloader started: $placement (buffer $bufferSize)")
            } else {
                placements.remove(preloadId)
                Log.w(TAG, "$tag preloader refused to start for $placement")
                onStartFailed()
            }
        }
    }

    /** True when any running preloader has an ad buffered. */
    fun hasAd(): Boolean {
        if (!IkAdSdk.isSdkReady) return false
        return placements.keys.any { safe(false) { sdk.isAdAvailable(it) } }
    }

    /**
     * Polls an ad, preferring [placement]'s own preload ID. Returns the ad and the placement to
     * report the show under: the placement showing it (a buffer is shared by every placement
     * of an ad unit, so the one that started the preloader says nothing about this show).
     */
    fun take(placement: String): Pair<T, String>? {
        if (!IkAdSdk.isSdkReady) return null
        val preferred = placements.entries.firstOrNull { it.value == placement }?.key
            ?: preloadIdFor(placement).takeIf { placements.containsKey(it) }
        val order = listOfNotNull(preferred) + placements.keys.filter { it != preferred }
        for (id in order) {
            val ad = safe(null) { sdk.pollAd(id) } ?: continue
            return ad to placement
        }
        return null
    }

    fun stopAll() {
        if (placements.isEmpty()) return
        placements.keys.forEach { id -> safe(false) { sdk.destroy(id) } }
        Log.d(TAG, "$tag preloaders stopped (instant mode)")
        placements.clear()
    }

    private val callback = object : PreloadCallback {
        override fun onAdPreloaded(preloadId: String, responseInfo: ResponseInfo) {
            NextGen.post { placements[preloadId]?.let { listener?.onPreloaded(it) } }
        }

        override fun onAdFailedToPreload(preloadId: String, adError: LoadAdError) {
            Log.w(TAG, "$tag preload failed for $preloadId: ${adError.code} ${adError.message}")
            NextGen.post { placements[preloadId]?.let { listener?.onPreloadFailed(it) } }
        }
    }

    private inline fun <R> safe(fallback: R, block: () -> R): R = try {
        block()
    } catch (e: Exception) {
        Log.w(TAG, "$tag preloader call failed", e)
        fallback
    }

    private companion object {
        const val TAG = "IkAdSdk"
    }
}
