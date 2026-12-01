package com.monetization.ikadplugin.compose

import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.monetization.ikadplugin.ads.AdGate
import com.monetization.ikadplugin.ads.NativeShimmerEffect

/**
 * What an inline (native / banner) ad slot is currently doing.
 *
 * [Hidden] means the slot must render nothing at all: the ad was suppressed (ads off, no consent,
 * placement disabled, user purchased, offline) or it failed to fill. The UI collapses to zero
 * height instead of leaving an empty gap.
 */
sealed interface AdSlotState {
    data object Idle : AdSlotState
    data object Loading : AdSlotState
    data object Loaded : AdSlotState
    data object Hidden : AdSlotState
}

val AdSlotState.isVisible: Boolean
    get() = this is AdSlotState.Loading || this is AdSlotState.Loaded

/** The same conditions the ad classes check before requesting an inline ad. */
internal fun canRequestInlineAd(context: Context, enable: Boolean): Boolean =
    enable && AdGate.canRequestAds(context)

/**
 * The real view of type [adViewClass] inside [root], or null when [root] only holds the shimmer
 * placeholder (which reuses the native layout and therefore also contains a NativeAdView).
 */
internal fun findAdView(root: View?, adViewClass: Class<*>): View? {
    if (root == null) return null
    if (NativeShimmerEffect.isPlaceholder(root)) return null
    if (adViewClass.isInstance(root)) return root
    if (root !is ViewGroup) return null
    for (i in 0 until root.childCount) {
        findAdView(root.getChildAt(i), adViewClass)?.let { return it }
    }
    return null
}

internal fun containsAdView(root: View?, adViewClass: Class<*>): Boolean =
    findAdView(root, adViewClass) != null
