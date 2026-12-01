package com.monetization.ikadplugin.ads.collapse

import android.app.Activity
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleOwner
import com.monetization.ikadplugin.ads.banner.BannerEngine

/**
 * Collapsible (bottom) banner. Shares caching and lifecycle handling with the regular banner
 * through [BannerEngine]; every request now also checks consent.
 */
class AdmobCollapsibleBannerAd {

    companion object {

        @Volatile
        private var INSTANCE: AdmobCollapsibleBannerAd? = null

        fun getInstance(): AdmobCollapsibleBannerAd {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AdmobCollapsibleBannerAd().also { INSTANCE = it }
            }
        }
    }

    private val engine = BannerEngine(collapsible = true)

    fun hasAd(): Boolean = engine.hasAd()

    fun hasAdOrLoading(): Boolean = engine.hasAdOrLoading()

    /** Preloads a collapsible banner for [adReference]. */
    fun loadAd(adReference: String, activity: Activity, enable: Boolean) {
        engine.preload(adReference, activity, enable, isRectangle = false)
    }

    /**
     * Shows a collapsible banner in [adFrame] (preloaded one first, else loads one).
     * @param loadNewAd preload the next banner once this one is shown.
     */
    fun populateAd(
        adReference: String,
        activity: Activity,
        enable: Boolean,
        adFrame: LinearLayout,
        loadNewAd: Boolean = false,
        lifecycleOwner: LifecycleOwner? = null,
        onResult: ((Boolean) -> Unit)? = null
    ) {
        engine.show(
            adReference, activity, enable, isRectangle = false, frame = adFrame,
            loadNewAd = loadNewAd, lifecycleOwner = lifecycleOwner, onResult = onResult
        )
    }

    /**
     * Destroys preloaded (not displayed) collapsible banners. A displayed banner is destroyed
     * automatically with its screen.
     */
    fun destroy() {
        engine.clearCache()
    }
}
