package com.monetization.ikadplugin.ads

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.DisplayMetrics
import android.view.View
import android.view.ViewGroup
import android.view.WindowMetrics
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.toColorInt
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import java.lang.ref.WeakReference
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView
import com.monetization.ikadplugin.R
import com.monetization.ikadplugin.ads.FirebaseValue.everyNativeCtaColorList
import com.monetization.ikadplugin.ads.FirebaseValue.nativeAdsAttributionColorChange
import com.monetization.ikadplugin.ads.FirebaseValue.nativeAdsBgColorChange
import com.monetization.ikadplugin.ads.FirebaseValue.nativeButtonRectangle
import com.monetization.ikadplugin.ads.NativeAdLayouts.getNativeAdLayout

object NativeViewPopulate {
    private fun populateUnifiedNativeAdView(
        nativeAd: NativeAd,
        adView: NativeAdView,
        adViewType: Int,
        nativeCtaColorAdPosition: Int
    ) {
        val mediaView: MediaView? =
            if (adViewType >= 3) adView.findViewById(R.id.ad_media) else null
        if (mediaView != null) {
            mediaView.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) {
                    try {
                        if (child !is ImageView) {
                            return
                        }
                        child.adjustViewBounds = true
                        child.scaleType = ImageView.ScaleType.CENTER_CROP
                    } catch (e: Exception) {
                        AdGate.logWarn("Native media scale failed", e)
                    }
                }

                override fun onChildViewRemoved(parent: View?, child: View?) {
                }

            })

        }
        adView.headlineView = adView.findViewById(R.id.ad_headline)
        adView.bodyView = adView.findViewById(R.id.ad_body)
        val button = adView.findViewById<Button>(R.id.ad_call_to_action)
        val adText = adView.findViewById<TextView>(R.id.ads_text_ads)
        if (nativeAdsAttributionColorChange) {
            adText.setTextColor(FirebaseValue.colorAdsAttribNative.toColorInt())
        }
//        adView.callToActionView = button
        adView.iconView = adView.findViewById(R.id.ad_app_icon)
        adView.callToActionView = button
        if (FirebaseValue.everyNativeCtaColorChangeEnable) {
            val gradient = when {
                everyNativeCtaColorList.isEmpty() -> null
                nativeCtaColorAdPosition >= 0 -> everyNativeCtaColorList[nativeCtaColorAdPosition % everyNativeCtaColorList.size]
                else -> everyNativeCtaColorList.randomOrNull()
            }
            if (gradient != null) {
                val colors = intArrayOf(gradient.start, gradient.end)
                val gd = GradientDrawable().apply {
                    orientation = GradientDrawable.Orientation.LEFT_RIGHT
                    this.colors = colors
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = if (nativeButtonRectangle) 10f else 80f
                }
                button.background = gd
            }
        } else {
            if (FirebaseValue.nativeButtonThemeColorChange) {
                val color = FirebaseValue.colorNativeCTR1.toColorInt()
                val color2 = FirebaseValue.colorNativeCTR2.toColorInt()
                val colors = intArrayOf(color, color2)
                val gd = GradientDrawable()
                gd.orientation = GradientDrawable.Orientation.LEFT_RIGHT
                gd.colors = colors
                gd.shape = GradientDrawable.RECTANGLE
                if (nativeButtonRectangle) {
                    gd.cornerRadius = 10f
                } else {
                    gd.cornerRadius = 80f
                }
                button.background = gd
            }
        }

        val headline = adView.headlineView as TextView
        val body = adView.bodyView as TextView?

        if (FirebaseValue.darkTheme) {
            headline.setTextColor(Color.WHITE)
            body?.setTextColor(Color.WHITE)
            adText.setTextColor(Color.WHITE)
        }


        headline.text = nativeAd.headline
        if (nativeAd.body == null) {
            adView.bodyView?.visibility = View.GONE
        } else {
            adView.bodyView?.visibility = View.VISIBLE
            body?.text = nativeAd.body
        }
        if (nativeAd.callToAction == null) {
            adView.callToActionView?.visibility = View.GONE
        } else {
            adView.callToActionView?.visibility = View.VISIBLE
            (adView.callToActionView as Button).text = nativeAd.callToAction
        }
        if (nativeAd.icon == null) {
            adView.iconView?.visibility = View.GONE
        } else {
            (adView.iconView as ImageView).setImageDrawable(
                nativeAd.icon?.drawable
            )
            adView.iconView?.visibility = View.VISIBLE
        }
        adView.registerNativeAd(nativeAd, mediaView)
        adView.setTag(R.id.ik_native_ad, nativeAd)
    }

    internal fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    /**
     * Destroys the [NativeAd] shown in [adView] (if any) and the view itself, and removes the
     * screen-lifecycle observer that was waiting to do it. Safe to call twice.
     */
    internal fun destroyNativeAdView(adView: NativeAdView) {
        try {
            (adView.getTag(R.id.ik_native_observer) as? Detachable)?.detach()
            adView.setTag(R.id.ik_native_observer, null)
            (adView.getTag(R.id.ik_native_ad) as? NativeAd)?.destroy()
            adView.setTag(R.id.ik_native_ad, null)
            adView.destroy()
        } catch (e: Exception) {
            AdGate.logWarn("Native ad view destroy failed", e)
        }
    }

    /** A screen-lifecycle observer stored on an ad view's tag that can unregister itself. */
    internal interface Detachable {
        fun detach()
    }

    /**
     * Destroys a banner [AdView] and removes its screen observer. Does not remove it from its
     * parent (callers clearing a frame remove all children afterwards). Safe to call twice.
     */
    internal fun destroyBannerView(adView: AdView) {
        try {
            (adView.getTag(R.id.ik_native_observer) as? Detachable)?.detach()
            adView.setTag(R.id.ik_native_observer, null)
            adView.destroy()
        } catch (e: Exception) {
            AdGate.logWarn("Banner view destroy failed", e)
        }
    }

    /** Lifecycle observer that destroys one native ad view, and can remove itself. */
    private class ScreenObserver(
        private val lifecycle: Lifecycle,
        adView: NativeAdView
    ) : DefaultLifecycleObserver, Detachable {
        private val adViewRef = WeakReference(adView)

        override fun onDestroy(owner: LifecycleOwner) {
            adViewRef.get()?.let { destroyNativeAdView(it) }
            detach()
        }

        override fun detach() {
            try {
                lifecycle.removeObserver(this)
            } catch (e: Exception) {
                AdGate.logWarn("Native ad observer remove failed", e)
            }
        }
    }

    /**
     * Destroys every native ad and banner inside [root]. Call before removing an ad frame's
     * children.
     */
    internal fun destroyNativeAdsIn(root: View?) {
        when (root) {
            is NativeAdView -> destroyNativeAdView(root)
            is AdView -> destroyBannerView(root)
            is ViewGroup -> for (i in 0 until root.childCount) {
                destroyNativeAdsIn(root.getChildAt(i))
            }
        }
    }

    /** Empties an ad frame, destroying any native ad it was showing. */
    internal fun clearAdFrame(frame: ViewGroup) {
        destroyNativeAdsIn(frame)
        frame.removeAllViews()
    }

    /**
     * Destroys [adView]'s ad when [lifecycleOwner] (or, when null, the activity of [context]) is
     * destroyed. Pass a Fragment's viewLifecycleOwner so the ad dies with the fragment's view.
     * The observer removes itself when the ad view is destroyed earlier, so observers no longer
     * pile up in single-activity apps.
     */
    private fun destroyWithScreen(
        context: Context, adView: NativeAdView, lifecycleOwner: LifecycleOwner?
    ) {
        val owner = lifecycleOwner ?: context.findActivity() as? LifecycleOwner ?: return
        val lifecycle = owner.lifecycle
        if (lifecycle.currentState == Lifecycle.State.DESTROYED) {
            // The screen is already gone: nothing will ever show this ad.
            destroyNativeAdView(adView)
            return
        }
        val observer = ScreenObserver(lifecycle, adView)
        adView.setTag(R.id.ik_native_observer, observer)
        lifecycle.addObserver(observer)
    }

    fun addLargeNativeView(
        context: Context,
        adFrame: LinearLayout,
        ad: NativeAd,
        adViewType: Int,
        nativeCtaColorAdPosition: Int = -1,
        lifecycleOwner: LifecycleOwner? = null
    ) {
        val adView = getNativeAdLayout(
            adViewType, context
        )
        (adView.parent as? ViewGroup)?.removeView(adView)

        val bg = adView.findViewById<LinearLayout>(R.id.bg_native)
        if (FirebaseValue.darkTheme) {
            val colors = intArrayOf(
                FirebaseValue.colorNativeBgDarkTheme.toColorInt(),
                FirebaseValue.colorNativeBgDarkTheme.toColorInt()
            )
            val gd = GradientDrawable()
            gd.orientation = GradientDrawable.Orientation.LEFT_RIGHT
            gd.colors = colors
            gd.shape = GradientDrawable.RECTANGLE
            gd.cornerRadius = 20f
            gd.setStroke(2, FirebaseValue.colorNativeBgBorderStokes.toColorInt())
            bg.background = gd
        } else {
            if (nativeAdsBgColorChange) {
                val colors = intArrayOf(
                    FirebaseValue.colorNativeBg.toColorInt(),
                    FirebaseValue.colorNativeBg.toColorInt()
                )
                val gd = GradientDrawable()
                gd.orientation = GradientDrawable.Orientation.LEFT_RIGHT
                gd.colors = colors
                gd.shape = GradientDrawable.RECTANGLE
                gd.cornerRadius = 20f
                gd.setStroke(2, FirebaseValue.colorNativeBgBorderStokes.toColorInt())
                bg.background = gd
            }
        }

        val nativeAdView = adView.findViewById<NativeAdView>(R.id.ad_view)
        populateUnifiedNativeAdView(
            ad,
            nativeAdView,
            adViewType,
            nativeCtaColorAdPosition
        )

        adFrame.visibility = View.VISIBLE
        try {
            destroyNativeAdsIn(adFrame)
            adFrame.removeAllViews()
        } catch (e: Exception) {
            AdGate.logWarn("Native ad frame clear failed", e)
        }
        adFrame.addView(adView)
        destroyWithScreen(context, nativeAdView, lifecycleOwner)
    }

    fun getAdSize(activity: Activity): AdSize {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowMetrics: WindowMetrics = activity.windowManager.currentWindowMetrics
            val bounds: Rect = windowMetrics.bounds
            val adWidthPixels = bounds.width()
            val density: Float = activity.resources.displayMetrics.density
            val adWidth = (adWidthPixels / density).toInt()
            return AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, adWidth)
        } else {
            val display = activity.windowManager.defaultDisplay
            val outMetrics = DisplayMetrics()
            display.getMetrics(outMetrics)
            val widthPixels = outMetrics.widthPixels.toFloat()
            val density = outMetrics.density
            val adWidth = (widthPixels / density).toInt()
            return AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, adWidth)
        }
    }
}
