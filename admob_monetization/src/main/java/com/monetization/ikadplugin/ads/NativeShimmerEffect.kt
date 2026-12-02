package com.monetization.ikadplugin.ads

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.material.imageview.ShapeableImageView
import com.monetization.ikadplugin.R
import com.monetization.ikadplugin.ads.NativeAdLayouts.getNativeAdLayout
import com.monetization.ikadplugin.ads.shimmer_effect.ShimmerFrameLayout

object NativeShimmerEffect {

    fun addShimmerLayout(
        adFrame: LinearLayout, displayAdsLayoutPosition: Int, context: Context
    ) {
        val shimmerNewView = getNativeAdLayout(
            displayAdsLayoutPosition, context,
        )
        setShimmerColorOnView(displayAdsLayoutPosition, context, shimmerNewView)
        val shimmerContainer = LayoutInflater.from(context)
            .inflate(R.layout.shimmer_layout, null) as ShimmerFrameLayout
        // The shimmer reuses the real native layout (it contains a NativeAdView); mark it so
        // load detection never mistakes the placeholder for a loaded ad.
        shimmerContainer.setTag(R.id.ik_ad_placeholder, true)
        adFrame.visibility = View.VISIBLE
        try {
            NativeViewPopulate.clearAdFrame(adFrame)
        } catch (e: Exception) {
            AdGate.logWarn("Shimmer frame clear failed", e)
        }
        shimmerContainer.addView(
            shimmerNewView
        )
        adFrame.addView(shimmerContainer)
    }

    /**
     * Banner-shaped placeholder (50dp, or 250dp for a rectangle banner) so the screen does not
     * jump when the real banner replaces a native-sized shimmer.
     */
    private fun adaptiveBannerHeightDp(context: Context): Int = try {
        (context as? android.app.Activity ?: context.let { NativeViewPopulate.run { it.findActivity() } })
            ?.let { NativeViewPopulate.getAdSize(it).height }
            ?.takeIf { it > 0 } ?: 50
    } catch (e: Exception) {
        50
    }

    fun addBannerShimmerLayout(adFrame: LinearLayout, context: Context, isRectangleBanner: Boolean) {
        val shimmerContainer = LayoutInflater.from(context)
            .inflate(R.layout.shimmer_layout, null) as ShimmerFrameLayout
        shimmerContainer.setTag(R.id.ik_ad_placeholder, true)
        // Match the adaptive banner that will replace it, so the layout does not jump.
        val heightDp = if (isRectangleBanner) 250 else adaptiveBannerHeightDp(context)
        val block = View(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.shimmer))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (heightDp * context.resources.displayMetrics.density).toInt()
            )
        }
        shimmerContainer.addView(block)
        adFrame.visibility = View.VISIBLE
        try {
            NativeViewPopulate.clearAdFrame(adFrame)
        } catch (e: Exception) {
            AdGate.logWarn("Shimmer frame clear failed", e)
        }
        adFrame.addView(shimmerContainer)
    }

    /** True when [view] is (or sits inside) a loading placeholder added by this object. */
    internal fun isPlaceholder(view: View): Boolean = view.getTag(R.id.ik_ad_placeholder) == true

    private fun setShimmerColorOnView(
        adViewType: Int, context: Context, shimmerNewView: View
    ) {
        try {
            val shimmerColor = ContextCompat.getColor(context, R.color.shimmer)
            val adButton = shimmerNewView.findViewById<AppCompatButton>(R.id.ad_call_to_action)
            val icon = shimmerNewView.findViewById<ShapeableImageView>(R.id.ad_app_icon)
            val adText = shimmerNewView.findViewById<TextView>(R.id.ads_text_ads)
            val textLayout = shimmerNewView.findViewById<LinearLayout>(R.id.text_layout)
            if (adViewType >= 3) {
                val mediaView = shimmerNewView.findViewById<MediaView>(R.id.ad_media)
                mediaView.setBackgroundColor(shimmerColor)
            }
            if (!FirebaseValue.nativeShimmerBtnColorChange) {
                val color = ContextCompat.getColor(context, R.color.shimmer)
                val colors = intArrayOf(color, color)
                val gd = GradientDrawable()
                gd.orientation = GradientDrawable.Orientation.LEFT_RIGHT
                gd.colors = colors
                gd.shape = GradientDrawable.RECTANGLE
                gd.cornerRadius = 80f
                adButton.background = gd
            } else {
                adButton.background =
                    ContextCompat.getDrawable(context, R.drawable.shimmer_new_ads_btn)
            }
            icon.setBackgroundColor(shimmerColor)
            textLayout.setBackgroundColor(shimmerColor)
            adText.setBackgroundColor(shimmerColor)
        } catch (e: Exception) {
            AdGate.logWarn("Shimmer colouring failed", e)
        }
    }
}