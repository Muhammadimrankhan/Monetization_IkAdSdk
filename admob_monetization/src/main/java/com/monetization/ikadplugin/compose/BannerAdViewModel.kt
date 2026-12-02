package com.monetization.ikadplugin.compose

import android.app.Activity
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.monetization.ikadplugin.ads.banner.AdmobBannerAd
import com.monetization.ikadplugin.ads.collapse.AdmobCollapsibleBannerAd

/**
 * Owns the state and the cached ad view of one banner placement, identified by [placementKey]
 * (e.g. `main_collapse_banner`).
 *
 * [collapsible] picks the underlying ad class: the collapsible banner (anchored, with the collapse
 * arrow; `isRectangleBanner` does not apply) or the plain adaptive / rectangle banner.
 */
class BannerAdViewModel(
    placementKey: String,
    private val collapsible: Boolean,
) : InlineAdViewModel(placementKey, AdView::class.java) {

    fun load(
        activity: Activity,
        enable: Boolean,
        isRectangleBanner: Boolean = false,
        loadNewAd: Boolean = false,
    ) {
        val requestKey = listOf(enable, isRectangleBanner, loadNewAd)
        requestLoad(
            requestKey = requestKey,
            activity = activity,
            allowed = canRequestInlineAd(activity, enable),
        ) { adFrame, onResult ->
            if (collapsible) {
                AdmobCollapsibleBannerAd.getInstance().populateAd(
                    adReference = placementKey,
                    activity = activity,
                    enable = enable,
                    adFrame = adFrame,
                    loadNewAd = loadNewAd,
                    lifecycleOwner = slotLifecycleOwner,
                    onResult = onResult,
                )
            } else {
                AdmobBannerAd.getInstance().populateBannerAd(
                    adReference = placementKey,
                    context = activity,
                    enable = enable,
                    isRectangleBanner = isRectangleBanner,
                    adLayout = adFrame,
                    loadNewAd = loadNewAd,
                    lifecycleOwner = slotLifecycleOwner,
                    onResult = onResult,
                )
            }
        }
    }
    // No onCleared override any more: destroying the shared collapsible cache here used to
    // delete a banner another screen had preloaded. This slot's own banner is destroyed by
    // InlineAdViewModel.onCleared.
}
