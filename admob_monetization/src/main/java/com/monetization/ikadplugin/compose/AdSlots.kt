package com.monetization.ikadplugin.compose

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * One [NativeAdViewModel] per placement, scoped to the current ViewModelStoreOwner (screen /
 * navigation entry).
 */
@Composable
fun rememberNativeAdViewModel(placementKey: String): NativeAdViewModel =
    viewModel(key = "ik_native_$placementKey") { NativeAdViewModel(placementKey) }

/** One [BannerAdViewModel] per placement, scoped to the current ViewModelStoreOwner. */
@Composable
fun rememberBannerAdViewModel(placementKey: String, collapsible: Boolean = false): BannerAdViewModel =
    viewModel(key = "ik_banner_${collapsible}_$placementKey") {
        BannerAdViewModel(placementKey, collapsible)
    }

/**
 * Forwards the screen's pause / resume to the slot (banners stop refreshing while paused) and
 * tells the ViewModel when the slot leaves composition. With [refreshOnReturn] the ViewModel
 * also follows the screen's lifecycle to notice when the user comes back to it.
 */
@Composable
private fun BindSlotLifecycle(viewModel: InlineAdViewModel, activity: Activity, refreshOnReturn: Boolean) {
    val lifecycleOwner = LocalLifecycleOwner.current
    SideEffect {
        viewModel.refreshOnReturn = refreshOnReturn
        if (refreshOnReturn) viewModel.watchScreen(lifecycleOwner, activity)
    }
    DisposableEffect(viewModel, lifecycleOwner) {
        val lifecycle = lifecycleOwner.lifecycle
        val observer = LifecycleEventObserver { _, event ->
            viewModel.onScreenState(event.targetState)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            viewModel.onSlotDetached()
        }
    }
}

/**
 * Renders the native ad owned by [viewModel].
 *
 * Recomposition, scrolling a LazyColumn item out and back, and rotating show the *same* loaded
 * ad again: the view lives in the ViewModel, so there is no shimmer and no new ad request. If the
 * last attempt failed, coming back requests a fresh ad. While the slot is hidden (suppressed or
 * unfilled) nothing is emitted, so it takes up no height. In a Compose preview nothing is
 * rendered and no ad is requested.
 *
 * @param refreshOnReturn false (default): leaving the screen and returning shows the same ad.
 * true: returning to the screen after visiting another one requests a fresh ad. A full-screen ad
 * closing back onto this screen, or the app coming back from background, does not count as a
 * return. The screen is the NavBackStackEntry with Navigation Compose, else the activity.
 */
@Composable
fun NativeAdSlot(
    activity: Activity,
    viewModel: NativeAdViewModel,
    enable: Boolean,
    modifier: Modifier = Modifier,
    adViewType: Int = 1,
    nativeCtaColorAdPosition: Int = -1,
    loadNewAd: Boolean = false,
    refreshOnReturn: Boolean = false,
) {
    if (LocalInspectionMode.current) return
    val state by viewModel.state.collectAsState()
    val refreshTick by viewModel.refreshTick.collectAsState()
    BindSlotLifecycle(viewModel, activity, refreshOnReturn)

    LaunchedEffect(activity, enable, adViewType, nativeCtaColorAdPosition, loadNewAd, refreshTick) {
        viewModel.load(
            activity = activity,
            enable = enable,
            adViewType = adViewType,
            nativeCtaColorAdPosition = nativeCtaColorAdPosition,
            loadNewAd = loadNewAd,
        )
    }

    if (state.isVisible) {
        AndroidView(
            modifier = modifier,
            factory = { viewModel.frameToAttach(activity) },
        )
    }
}

/**
 * Renders the banner ad owned by [viewModel]. Same reuse and [refreshOnReturn] rules as
 * [NativeAdSlot]; the banner is paused while its screen is paused or the slot is off screen.
 */
@Composable
fun BannerAdSlot(
    activity: Activity,
    viewModel: BannerAdViewModel,
    enable: Boolean,
    modifier: Modifier = Modifier,
    isRectangleBanner: Boolean = false,
    loadNewAd: Boolean = false,
    refreshOnReturn: Boolean = false,
) {
    if (LocalInspectionMode.current) return
    val state by viewModel.state.collectAsState()
    val refreshTick by viewModel.refreshTick.collectAsState()
    BindSlotLifecycle(viewModel, activity, refreshOnReturn)

    LaunchedEffect(activity, enable, isRectangleBanner, loadNewAd, refreshTick) {
        viewModel.load(
            activity = activity,
            enable = enable,
            isRectangleBanner = isRectangleBanner,
            loadNewAd = loadNewAd,
        )
    }

    if (state.isVisible) {
        AndroidView(
            modifier = modifier,
            factory = { viewModel.frameToAttach(activity) },
        )
    }
}
