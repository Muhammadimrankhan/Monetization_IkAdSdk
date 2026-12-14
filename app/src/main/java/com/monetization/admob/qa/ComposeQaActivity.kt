package com.monetization.admob.qa

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.monetization.ikadplugin.compose.BannerAdSlot
import com.monetization.ikadplugin.compose.IkComposeBannerAd
import com.monetization.ikadplugin.compose.IkComposeNativeAd
import com.monetization.ikadplugin.compose.NativeAdSlot
import com.monetization.ikadplugin.compose.rememberBannerAdViewModel
import com.monetization.ikadplugin.compose.rememberIkComposeInterstitialAdPreLoad
import com.monetization.ikadplugin.compose.rememberIkComposeRewardedInterstitialAdShowEveryClick
import com.monetization.ikadplugin.compose.rememberNativeAdViewModel

/**
 * Debug-only Compose QA screen. A plain ComponentActivity on purpose: preload used to be a
 * silent no-op unless the activity was an AppCompatActivity.
 */
class ComposeQaActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { QaScreen(this) }
    }
}

@Composable
private fun QaButton(text: String, onClick: () -> Unit) {
    BasicText(
        text = text,
        style = TextStyle(color = Color.White, fontSize = 15.sp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(Color(0xFF3949AB))
            .clickable {
                QaLog.log("--- $text")
                onClick()
            }
            .padding(12.dp)
    )
}

@Composable
private fun QaScreen(activity: ComponentActivity) {
    var log by remember { mutableStateOf(QaLog.text()) }
    DisposableEffect(Unit) {
        val listener: (String) -> Unit = { log = it }
        QaLog.addListener(listener)
        onDispose { QaLog.removeListener(listener) }
    }
    var showSlots by rememberSaveable { mutableStateOf(true) }
    var screen by rememberSaveable { mutableStateOf("home") }

    val nativeVm1 = rememberNativeAdViewModel("home_native")
    val nativeVm2 = rememberNativeAdViewModel("details_native")
    val bannerVm = rememberBannerAdViewModel("home_banner")
    val native1State by nativeVm1.state.collectAsState()
    val native2State by nativeVm2.state.collectAsState()
    val bannerState by bannerVm.state.collectAsState()

    val inter = rememberIkComposeInterstitialAdPreLoad(activity, "home", enable = true)
    // Must NOT show anything on composition (used to auto-show a rewarded ad).
    val rewarded = rememberIkComposeRewardedInterstitialAdShowEveryClick(
        activity, "home", enable = true, preloadOnStart = true
    ) { type, amount -> QaLog.log("[compose rewarded] onUserEarnedReward($type, $amount)") }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 48.dp, start = 12.dp, end = 12.dp, bottom = 12.dp)
    ) {
        BasicText("Slots: native1=$native1State native2=$native2State banner=$bannerState")
        QaButton("C-1. Interstitial every click (compose)") {
            inter.showInterstitialAdEveryClick(
                enable = true,
                onAdClosed = { QaLog.log("[compose inter] onAdClosed") },
                onSplashAdViewGone = { QaLog.log("[compose inter] ad on screen") }
            )
        }
        QaButton("C-2. Rewarded every click (compose)") {
            rewarded.showRewardedInterstitialAdEveryClick(
                enable = true,
                onAdClosed = { QaLog.log("[compose rewarded] onAdClosed") },
                onAdRewardGranted = { QaLog.log("[compose rewarded] onAdRewardGranted($it)") },
                onAdFailed = { QaLog.log("[compose rewarded] onAdFailed") }
            )
        }
        QaButton("C-7. Open Navigation Compose QA") {
            activity.startActivity(Intent(activity, ComposeNavQaActivity::class.java))
        }
        QaButton("C-3. Toggle slots (leave / re-enter composition)") {
            showSlots = !showSlots
        }
        // Simple composables with screens switched by if / when: every entry to "feature" must
        // request a fresh native ad (IkAdSdk log), scroll / recomposition must not.
        QaButton("C-4. Simple: open feature (screen=$screen)") { screen = "feature" }
        QaButton("C-5. Simple: back to home") { screen = "home" }
        // Feature open -> interstitial -> onAdClosed opens another activity -> back: the feature
        // ad must refresh on return.
        QaButton("C-6. Inter then open XML activity") {
            inter.showInterstitialAdEveryClick(
                enable = true,
                onAdClosed = {
                    QaLog.log("[compose inter] onAdClosed -> XmlQaActivity")
                    activity.startActivity(Intent(activity, XmlQaActivity::class.java))
                },
                onSplashAdViewGone = { QaLog.log("[compose inter] ad on screen") }
            )
        }
        if (screen == "feature") {
            BasicText("FEATURE SCREEN")
            IkComposeNativeAd(activity, "details_native", enable = true, adViewType = 1)
            IkComposeBannerAd(activity, "home_banner", enable = true)
        }
        if (showSlots) {
            NativeAdSlot(activity, nativeVm1, enable = true, adViewType = 1)
            NativeAdSlot(activity, nativeVm2, enable = true, adViewType = 4)
            BannerAdSlot(activity, bannerVm, enable = true)
        }
        BasicText(log, style = TextStyle(fontSize = 11.sp))
    }
}
