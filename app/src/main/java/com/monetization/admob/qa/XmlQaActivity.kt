package com.monetization.admob.qa

import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.monetization.ikadplugin.ads.interstitial_ads.InterstitialControllerListener
import com.monetization.ikadplugin.ads.rewarded_interstitial.RewardedInterstitialControllerListener
import com.monetization.ikadplugin.network_instance.IkAdSdk
import com.monetization.ikadplugin.pref.AdSharedPreference
import com.monetization.ikadplugin.ads.FirebaseValue
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdPreloader
import com.google.android.libraries.ads.mobile.sdk.rewardedinterstitial.RewardedInterstitialAdPreloader

/** Debug-only screen that drives every XML ad path; results go to [QaLog]. */
class XmlQaActivity : AppCompatActivity() {

    private lateinit var logView: TextView
    private val logListener: (String) -> Unit = { text -> runOnUiThread { logView.text = text } }

    private fun interListener(tag: String) = object : InterstitialControllerListener {
        override fun onAdClosed() = QaLog.log("[$tag] onAdClosed")
        override fun onAdLoaded() = QaLog.log("[$tag] onAdLoaded")
        override fun onSplashAdViewGone() = QaLog.log("[$tag] onSplashAdViewGone (ad on screen)")
        override fun onIapShow() = QaLog.log("[$tag] onIapShow")
    }

    private fun rewardedListener(tag: String) = object : RewardedInterstitialControllerListener {
        override fun onAdClosed() = QaLog.log("[$tag] onAdClosed")
        override fun onAdRewardGranted(boolean: Boolean) = QaLog.log("[$tag] onAdRewardGranted($boolean)")
        override fun onAdLoaded() = QaLog.log("[$tag] onAdLoaded")
        override fun onAdFailed() = QaLog.log("[$tag] onAdFailed")
        override fun onIapShow() = QaLog.log("[$tag] onIapShow")
        override fun onUserEarnedReward(rewardType: String, rewardAmount: Int) =
            QaLog.log("[$tag] onUserEarnedReward($rewardType, $rewardAmount)")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 96, 24, 24)
        }
        logView = TextView(this).apply { textSize = 11f; setTextIsSelectable(true) }
        val frames = List(4) { i ->
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                tag = "frame$i"
            }
        }

        fun button(text: String, action: () -> Unit) {
            root.addView(Button(this).apply {
                this.text = text
                setOnClickListener {
                    QaLog.log("--- $text")
                    action()
                }
            })
        }

        val inter = IkAdSdk.interstitialController
        val rewarded = IkAdSdk.rewardedInterstitialController

        button("1. Splash interstitial (initAdMobSplash)") {
            inter.initAdMobSplash("splash", this, true, interListener("splash"))
        }
        button("2. Preload interstitial") {
            inter.preLoadAd("home", this)
            QaLog.log("preLoadAd called, hasAd=${inter.hasAd()}")
        }
        button("3. Interstitial counter (showInterstitial)") {
            inter.showInterstitial("home", this, true, interListener("counter"))
        }
        button("4. Interstitial every click") {
            inter.showInterstitialEveryClick("home", this, true, interListener("everyClick"))
        }
        button("5. Double tap (2 calls at once)") {
            inter.showInterstitialEveryClick("home", this, true, interListener("tap1"))
            inter.showInterstitialEveryClick("home", this, true, interListener("tap2"))
        }
        button("6. Rewarded every click") {
            rewarded.showRewardedInterstitialEveryClick("home", this, true, rewardedListener("rewarded"))
        }
        button("7. Two natives in two frames") {
            IkAdSdk.nativeController.populateNativeAd(1, "home_native", this, true, frames[0]) {
                QaLog.log("native frame0 onResult=$it")
            }
            IkAdSdk.nativeController.populateNativeAd(4, "details_native", this, true, frames[1]) {
                QaLog.log("native frame1 onResult=$it")
            }
        }
        button("8. Banner + collapsible banner") {
            IkAdSdk.bannerController.populateBannerAd(
                "home_banner", this, true, false, frames[2]
            ) { QaLog.log("banner onResult=$it") }
            IkAdSdk.collapseBannerController.populateAd(
                "collapse_banner", this, true, frames[3]
            ) { QaLog.log("collapsible onResult=$it") }
        }
        button("9. Toggle 'purchased' (premium)") {
            val pref = AdSharedPreference.getInstance(this)
            pref.appAdPurchased = !pref.appAdPurchased
            QaLog.log("appAdPurchased=${pref.appAdPurchased}")
        }
        // Simulate the Firebase preload values (interstitial + rewarded together).
        button("10. Toggle preload mode (Firebase)") {
            val on = !FirebaseValue.INTERSTITIAL_PRE_LOAD_ENABLE
            FirebaseValue.INTERSTITIAL_PRE_LOAD_ENABLE = on
            FirebaseValue.REWARDED_INTERSTITIAL_PRE_LOAD_ENABLE = on
            QaLog.log("preload mode=${if (on) "NEXT-GEN PRELOADER" else "INSTANT"}")
        }
        button("11. Toggle buffer size 1/2 (Firebase)") {
            val size = if (FirebaseValue.INTERSTITIAL_PRELOAD_BUFFER_SIZE == 1) 2 else 1
            FirebaseValue.INTERSTITIAL_PRELOAD_BUFFER_SIZE = size
            FirebaseValue.REWARDED_INTERSTITIAL_PRELOAD_BUFFER_SIZE = size
            QaLog.log("buffer size=$size")
        }
        button("12. Preload status") {
            val inter = runCatching {
                InterstitialAdPreloader.getNumAdsAvailable(QaTestIds.INTERSTITIAL)
            }.getOrDefault(-1)
            val rewarded = runCatching {
                RewardedInterstitialAdPreloader.getNumAdsAvailable(QaTestIds.REWARDED_INTERSTITIAL)
            }.getOrDefault(-1)
            val interCfg = runCatching {
                InterstitialAdPreloader.getConfiguration(QaTestIds.INTERSTITIAL)?.bufferSize
            }.getOrNull()
            QaLog.log(
                "mode=${if (FirebaseValue.INTERSTITIAL_PRE_LOAD_ENABLE) "preload" else "instant"} " +
                    "inter buffered=$inter (preloader buffer=$interCfg) rewarded buffered=$rewarded"
            )
        }

        frames.forEach { root.addView(it) }
        root.addView(logView)
        setContentView(ScrollView(this).apply {
            addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
        QaLog.addListener(logListener)
    }

    override fun onDestroy() {
        QaLog.removeListener(logListener)
        super.onDestroy()
    }
}
