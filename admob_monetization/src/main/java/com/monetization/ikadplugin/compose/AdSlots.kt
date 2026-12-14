package com.monetization.ikadplugin.compose

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import java.util.UUID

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
    if (refreshOnReturn) {
        // The token lives in rememberSaveable: it is kept across LazyColumn scroll out / in,
        // rotation and a back-stack entry coming back, and is new when the slot enters the screen
        // afresh (screens switched with if / when, where the screen lifecycle never stops). A new
        // token makes the next load() request a fresh ad. Runs during composition, so before the
        // slot's LaunchedEffect calls load().
        val token = rememberSaveable { UUID.randomUUID().toString() }
        remember(viewModel, token) { viewModel.onSlotEntered(token) }
    }
    SideEffect {
        viewModel.refreshOnReturn = refreshOnReturn
        if (refreshOnReturn || viewModel.retryWhenEmpty) viewModel.watchScreen(lifecycleOwner, activity)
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
 * When the screen shows, a preloaded (or cached) ad is shown at once; otherwise the slot shows
 * the shimmer on the screen until the ad loads. Recomposition, scrolling a LazyColumn item out
 * and back, and rotating show the *same* loaded ad again: the view lives in the ViewModel, so
 * there is no shimmer and no new ad request. If the last attempt failed, coming back requests a
 * fresh ad. While the slot is hidden (suppressed or unfilled) nothing is emitted, so it takes up
 * no height. In a Compose preview nothing is rendered and no ad is requested.
 *
 * @param refreshOnReturn true (default): returning to the screen after visiting another one
 * requests a fresh ad. false: leaving the screen and returning shows the same ad. A full-screen ad
 * closing back onto this screen, or the app coming back from background, does not count as a
 * return. The screen is the NavBackStackEntry with Navigation Compose, else the activity; a slot
 * that leaves composition and enters it afresh (screens switched with if / when) also counts as a
 * return, while LazyColumn scroll out / in does not.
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
    refreshOnReturn: Boolean = true,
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
    refreshOnReturn: Boolean = true,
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
