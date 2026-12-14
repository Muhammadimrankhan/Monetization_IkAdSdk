package com.monetization.ikadplugin.compose

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel

/*
 * Home screen ads. Unlike the other inline composables, a home ad that is on screen is kept for
 * the whole life of the activity:
 * - once it shows, coming back to home from any screen (back, popUpTo, another activity), a
 *   full-screen ad, background, rotation and recomposition never request again;
 * - while it is not showing (failed, no fill, timed out) every return to home requests again;
 * - the first visit shows a preloaded ad at once (Firebase preload on), or the shimmer until the
 *   ad loads (instant mode).
 * The ViewModel lives in the activity, not in the navigation entry, so the ad survives the home
 * entry being popped and recreated. Use one call per placement on the home screen.
 */

/** The activity's ViewModelStore when it has one, so home ads outlive the home nav entry. */
@Composable
private fun homeStoreOwner(activity: Activity): ViewModelStoreOwner =
    activity as? ViewModelStoreOwner
        ?: checkNotNull(LocalViewModelStoreOwner.current) { "No ViewModelStoreOwner for home ad" }

/** Home native ad: see the note above. */
@Composable
fun IkComposeHomeNativeAd(
    activity: Activity,
    adIdNativeReference: String,
    enable: Boolean,
    modifier: Modifier = Modifier,
    adViewType: Int = 1,
    loadNewAd: Boolean = false,
    nativeCtaColorAdPosition: Int = -1
) {
    if (LocalInspectionMode.current) return
    val viewModel: NativeAdViewModel = viewModel(
        viewModelStoreOwner = homeStoreOwner(activity),
        key = "ik_home_native_$adIdNativeReference",
    ) {
        NativeAdViewModel(adIdNativeReference).also { it.retryWhenEmpty = true }
    }
    NativeAdSlot(
        activity = activity,
        viewModel = viewModel,
        enable = enable,
        modifier = modifier,
        adViewType = adViewType,
        nativeCtaColorAdPosition = nativeCtaColorAdPosition,
        loadNewAd = loadNewAd,
        refreshOnReturn = false,
    )
}

/** Home banner ad (adaptive, or rectangle with [isRectangleBanner]): see the note above. */
@Composable
fun IkComposeHomeBannerAd(
    activity: Activity,
    adReference: String,
    enable: Boolean,
    modifier: Modifier = Modifier,
    isRectangleBanner: Boolean = false,
    loadNewAd: Boolean = false
) {
    if (LocalInspectionMode.current) return
    val viewModel: BannerAdViewModel = viewModel(
        viewModelStoreOwner = homeStoreOwner(activity),
        key = "ik_home_banner_$adReference",
    ) {
        BannerAdViewModel(adReference, collapsible = false).also { it.retryWhenEmpty = true }
    }
    BannerAdSlot(
        activity = activity,
        viewModel = viewModel,
        enable = enable,
        modifier = modifier,
        isRectangleBanner = isRectangleBanner,
        loadNewAd = loadNewAd,
        refreshOnReturn = false,
    )
}

/** Home collapsible banner: see the note above. */
@Composable
fun IkComposeHomeCollapsibleBannerAd(
    activity: Activity,
    adReference: String,
    enable: Boolean,
    modifier: Modifier = Modifier,
    loadNewAd: Boolean = false
) {
    if (LocalInspectionMode.current) return
    val viewModel: BannerAdViewModel = viewModel(
        viewModelStoreOwner = homeStoreOwner(activity),
        key = "ik_home_collapse_$adReference",
    ) {
        BannerAdViewModel(adReference, collapsible = true).also { it.retryWhenEmpty = true }
    }
    BannerAdSlot(
        activity = activity,
        viewModel = viewModel,
        enable = enable,
        modifier = modifier,
        loadNewAd = loadNewAd,
        refreshOnReturn = false,
    )
}
