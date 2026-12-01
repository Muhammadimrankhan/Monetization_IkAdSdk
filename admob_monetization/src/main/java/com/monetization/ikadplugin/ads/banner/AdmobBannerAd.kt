package com.monetization.ikadplugin.ads.banner

import android.app.Activity
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleOwner

/**
 * Anchored adaptive / medium-rectangle banner. See [BannerEngine] for caching and lifecycle.
 */
class AdmobBannerAd {

    companion object {
        @Volatile
        private var INSTANCE: AdmobBannerAd? = null

        fun getInstance(): AdmobBannerAd {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AdmobBannerAd().also { INSTANCE = it }
            }
        }
    }

    private val engine = BannerEngine(collapsible = false)

    fun hasBannerOrLoading(): Boolean = engine.hasAdOrLoading()

    fun hasBanner(): Boolean = engine.hasAd()

    /** Preloads a banner for [adReference]. */
    fun loadBannerAd(
        adReference: String,
        context: Activity,
        enable: Boolean,
        isRectangleBanner: Boolean
    ) {
        engine.preload(adReference, context, enable, isRectangleBanner)
    }

    /**
     * Shows a banner in [adLayout]: the preloaded one when available, otherwise loads one
     * behind a banner-sized shimmer. The frame is hidden when ads are off or nothing fills.
     * @param loadNewAd preload the next banner once this one is shown.
     * @param lifecycleOwner optional owner the banner pauses / resumes / is destroyed with
     * (pass a Fragment's viewLifecycleOwner); defaults to the activity.
     * @param onResult optional: true when a banner is shown, false when the frame was hidden.
     */
    fun populateBannerAd(
        adReference: String,
        context: Activity,
        enable: Boolean,
        isRectangleBanner: Boolean,
        adLayout: LinearLayout,
        loadNewAd: Boolean = false,
        lifecycleOwner: LifecycleOwner? = null,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        engine.show(
            adReference, context, enable, isRectangleBanner, adLayout, loadNewAd,
            lifecycleOwner, onResult
        )
    }

    fun loadAndShowBannerAd(
        adReference: String,
        context: Activity,
        enable: Boolean,
        isRectangleBanner: Boolean,
        adLayout: LinearLayout,
        loadNewAd: Boolean = false
    ) {
        populateBannerAd(adReference, context, enable, isRectangleBanner, adLayout, loadNewAd)
    }

    /** Destroys preloaded (not displayed) banners. Displayed banners die with their screen. */
    fun clearCache() {
        engine.clearCache()
    }
}
