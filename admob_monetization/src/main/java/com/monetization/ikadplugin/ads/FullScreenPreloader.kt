package com.monetization.ikadplugin.ads

import android.content.Context
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.common.Ad
import com.google.android.libraries.ads.mobile.sdk.common.AdPreloader
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.PreloadCallback
import com.google.android.libraries.ads.mobile.sdk.common.PreloadConfiguration
import com.google.android.libraries.ads.mobile.sdk.common.ResponseInfo
import com.monetization.ikadplugin.network_instance.IkAdSdk

/**
 * Wraps a GMA Next-Gen full-screen preloader (interstitial, rewarded interstitial) for the
 * "preload" mode a controller enables from Firebase.
 *
 * - One preloader per ad unit (the preload ID is the ad unit ID), so placements that share an
 *   ad unit share its buffer. The SDK refills the buffer itself after every [take].
 * - The buffer size comes from Firebase; a different size restarts that preloader.
 * - [stopAll] is used when Firebase switches the controller back to instant loading.
 * - Listener calls always run on the main thread *after* the SDK callback returned: the SDK
 *   forbids calling pollAd / start / destroy from inside its preload callbacks.
 *
 * Main thread only.
 */
internal class FullScreenPreloader<T : Ad>(
    private val tag: String,
    private val sdk: AdPreloader<T>,
    /** Ad unit of a placement (the preload ID), from the remote network ID config. */
    private val adUnitFor: (String) -> String
) {

    interface Listener {
        /** An ad became available for [placement]. */
        fun onPreloaded(placement: String)

        /** A preload attempt for [placement] failed (the SDK keeps retrying on its own). */
        fun onPreloadFailed(placement: String)
    }

    /** preload ID (ad unit ID) -> placement that started it. */
    private val placements = LinkedHashMap<String, String>()

    var listener: Listener? = null

    val isActive: Boolean get() = placements.isNotEmpty()

    /**
     * Starts (or restarts, when the buffer size changed) the preloader for [adUnitId].
     * @return false when the SDK refused to start it, so the caller can fall back to a
     * single instant load.
     */
    fun ensureStarted(
        context: Context,
        placement: String,
        adUnitId: String,
        bufferSize: Int,
        onStartFailed: () -> Unit
    ) {
        if (adUnitId.isBlank()) {
            onStartFailed()
            return
        }
        IkAdSdk.whenSdkReady(context, onUnavailable = onStartFailed) {
            val current = sdk.getConfiguration(adUnitId)
            if (current != null && current.bufferSize == bufferSize) {
                placements.putIfAbsent(adUnitId, placement)
                return@whenSdkReady
            }
            if (current != null) sdk.destroy(adUnitId) // buffer size changed remotely
            val config = PreloadConfiguration(AdRequest.Builder(adUnitId).build(), bufferSize)
            val started = sdk.start(adUnitId, config, callback)
            if (started) {
                placements[adUnitId] = placement
                Log.d(TAG, "$tag preloader started: $placement (buffer $bufferSize)")
            } else {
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
     * Polls an ad, preferring [placement]'s own ad unit. Returns the ad and the placement to
     * report the show under: the placement showing it (a buffer is shared by every placement
     * of an ad unit, so the one that started the preloader says nothing about this show).
     */
    fun take(placement: String): Pair<T, String>? {
        if (!IkAdSdk.isSdkReady) return null
        val preferred = placements.entries.firstOrNull { it.value == placement }?.key
            ?: adUnitFor(placement).takeIf { placements.containsKey(it) }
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
