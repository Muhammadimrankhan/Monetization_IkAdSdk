package com.monetization.ikadplugin.compose

import android.app.Activity
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.viewinterop.AndroidView
import com.monetization.ikadplugin.ads.NativeViewPopulate
import com.monetization.ikadplugin.ads.banner.AdmobBannerAd
import com.monetization.ikadplugin.ads.collapse.AdmobCollapsibleBannerAd
import com.monetization.ikadplugin.ads.interstitial_ads.AdmobInterstitialAd
import com.monetization.ikadplugin.ads.interstitial_ads.InterstitialControllerListener
import com.monetization.ikadplugin.ads.native_ads.AdmobNativeAd
import com.monetization.ikadplugin.ads.rewarded_interstitial.AdmobRewardedInterstitialAd
import com.monetization.ikadplugin.ads.rewarded_interstitial.RewardedInterstitialControllerListener

// region simple inline wrappers

/**
 * A frame that lives as long as this composable stays in composition. Leaving composition
 * destroys the ad inside it (banners and natives), so nothing leaks.
 */
@Composable
private fun rememberAdFrame(activity: Activity): LinearLayout {
    val frame = remember(activity) {
        LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }
    DisposableEffect(frame) {
        onDispose {
            NativeViewPopulate.clearAdFrame(frame)
            (frame.parent as? ViewGroup)?.removeView(frame)
        }
    }
    return frame
}

@Composable
private fun AdFrameHost(frame: LinearLayout, modifier: Modifier) {
    AndroidView(modifier = modifier, factory = {
        (frame.parent as? ViewGroup)?.removeView(frame)
        frame
    })
}

/**
 * Simple banner: loads once per composition (not on every recomposition) and destroys the
 * banner when it leaves composition. For ads that must survive navigation, scrolling and
 * rotation, use [BannerAdSlot].
 */
@Composable
fun IkComposeBannerAd(
    activity: Activity,
    adReference: String,
    enable: Boolean,
    modifier: Modifier = Modifier,
    isRectangleBanner: Boolean = false,
    loadNewAd: Boolean = false
) {
    if (LocalInspectionMode.current) return
    val frame = rememberAdFrame(activity)
    LaunchedEffect(frame, adReference, enable, isRectangleBanner, loadNewAd) {
        AdmobBannerAd.getInstance().populateBannerAd(
            adReference = adReference,
            context = activity,
            enable = enable,
            isRectangleBanner = isRectangleBanner,
            adLayout = frame,
            loadNewAd = loadNewAd
        )
    }
    AdFrameHost(frame, modifier)
}

/** Simple collapsible banner; see [IkComposeBannerAd]. */
@Composable
fun IkComposeCollapsibleBannerAd(
    activity: Activity,
    adReference: String,
    enable: Boolean,
    modifier: Modifier = Modifier,
    loadNewAd: Boolean = false
) {
    if (LocalInspectionMode.current) return
    val frame = rememberAdFrame(activity)
    LaunchedEffect(frame, adReference, enable, loadNewAd) {
        AdmobCollapsibleBannerAd.getInstance().populateAd(
            adReference = adReference,
            activity = activity,
            enable = enable,
            adFrame = frame,
            loadNewAd = loadNewAd
        )
    }
    AdFrameHost(frame, modifier)
}

/** Simple native ad; see [IkComposeBannerAd]. For lists and navigation use [NativeAdSlot]. */
@Composable
fun IkComposeNativeAd(
    context: Activity,
    adIdNativeReference: String,
    enable: Boolean,
    modifier: Modifier = Modifier,
    adViewType: Int = 1,
    loadNewAd: Boolean = false,
    nativeCtaColorAdPosition: Int = -1
) {
    if (LocalInspectionMode.current) return
    val frame = rememberAdFrame(context)
    LaunchedEffect(frame, adIdNativeReference, enable, adViewType, loadNewAd, nativeCtaColorAdPosition) {
        AdmobNativeAd.getInstance().populateNativeAd(
            adViewType = adViewType,
            adIdNativeReference = adIdNativeReference,
            context = context,
            enable = enable,
            adFrame = frame,
            loadNewAd = loadNewAd,
            nativeCtaColorAdPosition = nativeCtaColorAdPosition
        )
    }
    AdFrameHost(frame, modifier)
}

// endregion

// region interstitial

/**
 * Returns a controller for [adReference]. Nothing is shown automatically: call one of the
 * controller's show methods from a user action (click / back press).
 * @param enable kept for source compatibility; pass `enable` to the show methods instead.
 */
@Composable
fun rememberIkComposeInterstitialAdAssignContext(
    activity: Activity,
    adReference: String,
    @Suppress("UNUSED_PARAMETER") enable: Boolean = false
): IkComposeInterstitialController {
    val controller = remember(adReference) {
        IkComposeInterstitialController(activity, adReference)
    }
    SideEffect { controller.updateActivity(activity) }
    DisposableEffect(controller) {
        onDispose { controller.clear() }
    }
    return controller
}

/** Same controller, preloading an ad when the screen opens (never shows it automatically). */
@Composable
fun rememberIkComposeInterstitialAdPreLoad(
    activity: Activity,
    adReference: String,
    enable: Boolean = false
): IkComposeInterstitialController {
    val controller = rememberIkComposeInterstitialAdAssignContext(activity, adReference)
    LaunchedEffect(activity, adReference, enable) {
        controller.preload(enable)
    }
    return controller
}

@Stable
class IkComposeInterstitialController internal constructor(
    private var activity: Activity?, private val adReference: String,
) {
    internal fun updateActivity(activity: Activity?) {
        this.activity = activity
    }

    fun preload(enable: Boolean = true) {
        if (!enable) return
        val currentActivity = activity ?: return
        AdmobInterstitialAd.getInstance().preLoadAd(adReference, currentActivity)
    }

    private fun listener(
        onAdClosed: () -> Unit,
        onAdLoaded: () -> Unit,
        onSplashAdViewGone: () -> Unit,
        onIapShow: () -> Unit
    ) = object : InterstitialControllerListener {
        override fun onAdClosed() = onAdClosed()
        override fun onAdLoaded() = onAdLoaded()
        override fun onSplashAdViewGone() = onSplashAdViewGone()
        override fun onIapShow() = onIapShow()
    }

    fun showInterstitialCounter(
        enable: Boolean = false,
        onAdClosed: () -> Unit = {},
        onAdLoaded: () -> Unit = {},
        onSplashAdViewGone: () -> Unit = {},
        onIapShow: () -> Unit = {}
    ) {
        val currentActivity = activity ?: return onAdClosed()
        AdmobInterstitialAd.getInstance().showInterstitial(
            adIdString = adReference,
            activity = currentActivity,
            enable = enable,
            interstitialControllerListener = listener(onAdClosed, onAdLoaded, onSplashAdViewGone, onIapShow)
        )
    }

    fun showInterstitialClickOrBackCounter(
        isClickOrBackPress: Boolean,
        enable: Boolean = false,
        onAdClosed: () -> Unit = {},
        onAdLoaded: () -> Unit = {},
        onSplashAdViewGone: () -> Unit = {},
        onIapShow: () -> Unit = {}
    ) {
        val currentActivity = activity ?: return onAdClosed()
        AdmobInterstitialAd.getInstance().showInterstitialClickAndBack(
            isBackPressAdShow = isClickOrBackPress,
            adIdString = adReference,
            activity = currentActivity,
            enable = enable,
            interstitialControllerListener = listener(onAdClosed, onAdLoaded, onSplashAdViewGone, onIapShow)
        )
    }

    fun showInterstitialPreLoad(
        enable: Boolean = false,
        onAdClosed: () -> Unit = {},
        onAdLoaded: () -> Unit = {},
        onSplashAdViewGone: () -> Unit = {},
        onIapShow: () -> Unit = {}
    ) {
        val currentActivity = activity ?: return onAdClosed()
        AdmobInterstitialAd.getInstance().showInterstitialPreLoad(
            adIdString = adReference,
            activity = currentActivity,
            enable = enable,
            interstitialControllerListener = listener(onAdClosed, onAdLoaded, onSplashAdViewGone, onIapShow)
        )
    }

    fun showInterstitialAdEveryClick(
        enable: Boolean = false,
        onAdClosed: () -> Unit = {},
        onAdLoaded: () -> Unit = {},
        onSplashAdViewGone: () -> Unit = {},
        onIapShow: () -> Unit = {}
    ) {
        val currentActivity = activity ?: return onAdClosed()
        AdmobInterstitialAd.getInstance().showInterstitialEveryClick(
            adIdString = adReference,
            activity = currentActivity,
            enableAds = enable,
            interstitialControllerListener = listener(onAdClosed, onAdLoaded, onSplashAdViewGone, onIapShow)
        )
    }

    fun hasAd(): Boolean = AdmobInterstitialAd.getInstance().hasAd()

    internal fun clear() {
        activity = null
    }
}

// endregion

// region rewarded interstitial

@Composable
private fun rememberRewardedController(
    activity: Activity,
    adReference: String,
    onUserEarnedReward: (rewardType: String, rewardAmount: Int) -> Unit
): IkComposeRewardedInterstitialController {
    val controller = remember(adReference) {
        IkComposeRewardedInterstitialController(adReference)
    }
    // Activity and reward callback are set during composition, so a show call made in the very
    // first frame already has them.
    controller.updateActivity(activity)
    SideEffect {
        controller.updateActivity(activity)
        controller.updateRewardCallback(onUserEarnedReward)
    }
    DisposableEffect(controller) {
        onDispose { controller.clear() }
    }
    return controller
}

/**
 * Rewarded interstitial controller that can preload when the screen opens.
 *
 * AdMob policy: show a rewarded interstitial only after an intro screen that explains the reward
 * and lets the user opt out. Call a show method from that opt-in action, never on screen open.
 */
@Composable
fun rememberIkComposeRewardedInterstitialAdPreLoad(
    activity: Activity,
    adReference: String,
    enable: Boolean = false,
    preloadOnStart: Boolean = false,
    onUserEarnedReward: (rewardType: String, rewardAmount: Int) -> Unit = { _, _ -> }
): IkComposeRewardedInterstitialController {
    val controller = rememberRewardedController(activity, adReference, onUserEarnedReward)
    LaunchedEffect(activity, enable, preloadOnStart, adReference) {
        if (preloadOnStart) controller.preload(enable)
    }
    return controller
}

/**
 * Before 0.1.33 this showed a rewarded ad as soon as the screen composed (and again after every
 * rotation), which breaks AdMob's opt-in rule for rewarded ads. It now only returns the
 * controller (preloading when [preloadOnStart]); call
 * [IkComposeRewardedInterstitialController.showRewardedInterstitialAdCounter] from the user's
 * opt-in action.
 */
@Composable
fun rememberIkComposeRewardedInterstitialAdCounter(
    activity: Activity,
    adReference: String,
    enable: Boolean = false,
    preloadOnStart: Boolean = false,
    onUserEarnedReward: (rewardType: String, rewardAmount: Int) -> Unit = { _, _ -> }
): IkComposeRewardedInterstitialController =
    rememberIkComposeRewardedInterstitialAdPreLoad(
        activity, adReference, enable, preloadOnStart, onUserEarnedReward
    )

/**
 * Same as [rememberIkComposeRewardedInterstitialAdCounter]: no longer shows on composition;
 * call [IkComposeRewardedInterstitialController.showRewardedInterstitialAdEveryClick] from the
 * user's opt-in action.
 */
@Composable
fun rememberIkComposeRewardedInterstitialAdShowEveryClick(
    activity: Activity,
    adReference: String,
    enable: Boolean = false,
    preloadOnStart: Boolean = false,
    onUserEarnedReward: (rewardType: String, rewardAmount: Int) -> Unit = { _, _ -> }
): IkComposeRewardedInterstitialController =
    rememberIkComposeRewardedInterstitialAdPreLoad(
        activity, adReference, enable, preloadOnStart, onUserEarnedReward
    )

@Stable
class IkComposeRewardedInterstitialController internal constructor(
    private val adReference: String
) {
    private var activity: Activity? = null
    private var onUserEarnedReward: (rewardType: String, rewardAmount: Int) -> Unit = { _, _ -> }

    internal fun updateActivity(activity: Activity?) {
        this.activity = activity
    }

    internal fun updateRewardCallback(
        onUserEarnedReward: (rewardType: String, rewardAmount: Int) -> Unit
    ) {
        this.onUserEarnedReward = onUserEarnedReward
    }

    /**
     * Preloads an ad. Only [onAdLoaded] / [onAdFailed] are called, for this preload; the other
     * parameters are kept for source compatibility.
     */
    fun preload(
        enable: Boolean = false,
        onAdFailed: () -> Unit = {},
        onAdClosed: () -> Unit = {},
        onAdRewardGranted: (isGranted: Boolean) -> Unit = {},
        onAdLoaded: () -> Unit = {},
        onIapShow: () -> Unit = {}
    ) {
        if (!enable) return
        val currentActivity = activity ?: return
        AdmobRewardedInterstitialAd.getInstance().preLoadAd(
            adIdReferenceName = adReference,
            mContext = currentActivity,
            interstitialControllerListener = rewardedListener(
                onAdClosed = onAdClosed,
                onAdRewardGranted = onAdRewardGranted,
                onAdLoaded = onAdLoaded,
                onAdFailed = onAdFailed,
                onIapShow = onIapShow
            )
        )
    }

    /** Counter-gated show. Call only from the user's opt-in action. */
    fun showRewardedInterstitialAdCounter(
        enable: Boolean = false,
        onAdClosed: () -> Unit = {},
        onAdRewardGranted: (isGranted: Boolean) -> Unit = {},
        onAdLoaded: () -> Unit = {},
        onAdFailed: () -> Unit = {},
        onIapShow: () -> Unit = {}
    ) {
        val currentActivity = activity ?: return onAdFailed()
        AdmobRewardedInterstitialAd.getInstance().showRewardedInterstitial(
            adIdString = adReference,
            activity = currentActivity,
            enable = enable,
            interstitialControllerListener = rewardedListener(
                onAdClosed = onAdClosed,
                onAdRewardGranted = onAdRewardGranted,
                onAdLoaded = onAdLoaded,
                onAdFailed = onAdFailed,
                onIapShow = onIapShow
            )
        )
    }

    /** Shows now (no counter). Call only from the user's opt-in action. */
    fun showRewardedInterstitialAdEveryClick(
        enable: Boolean = false,
        onAdClosed: () -> Unit = {},
        onAdRewardGranted: (isGranted: Boolean) -> Unit = {},
        onAdLoaded: () -> Unit = {},
        onAdFailed: () -> Unit = {},
        onIapShow: () -> Unit = {}
    ) {
        val currentActivity = activity ?: return onAdFailed()
        AdmobRewardedInterstitialAd.getInstance().showRewardedInterstitialEveryClick(
            adIdString = adReference,
            activity = currentActivity,
            enableAds = enable,
            interstitialControllerListener = rewardedListener(
                onAdClosed = onAdClosed,
                onAdRewardGranted = onAdRewardGranted,
                onAdLoaded = onAdLoaded,
                onAdFailed = onAdFailed,
                onIapShow = onIapShow
            )
        )
    }

    fun hasAd(): Boolean = AdmobRewardedInterstitialAd.getInstance().hasAd()

    private fun rewardedListener(
        onAdClosed: () -> Unit,
        onAdRewardGranted: (isGranted: Boolean) -> Unit,
        onAdLoaded: () -> Unit,
        onAdFailed: () -> Unit,
        onIapShow: () -> Unit
    ): RewardedInterstitialControllerListener {
        return object : RewardedInterstitialControllerListener {
            override fun onAdClosed() = onAdClosed()
            override fun onAdRewardGranted(boolean: Boolean) = onAdRewardGranted(boolean)
            override fun onAdLoaded() = onAdLoaded()
            override fun onAdFailed() = onAdFailed()
            override fun onIapShow() = onIapShow()
            override fun onUserEarnedReward(rewardType: String, rewardAmount: Int) {
                this@IkComposeRewardedInterstitialController.onUserEarnedReward(rewardType, rewardAmount)
            }
        }
    }

    internal fun clear() {
        activity = null
    }
}

// endregion
