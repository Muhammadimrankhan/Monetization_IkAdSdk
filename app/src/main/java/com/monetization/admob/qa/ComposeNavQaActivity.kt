package com.monetization.admob.qa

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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.monetization.ikadplugin.ads.FirebaseValue
import com.monetization.ikadplugin.compose.IkComposeBannerAd
import com.monetization.ikadplugin.compose.IkComposeNativeAd
import com.monetization.ikadplugin.compose.NativeAdSlot
import com.monetization.ikadplugin.compose.rememberNativeAdViewModel

/**
 * Debug-only QA for Compose inline ads under Navigation Compose: Home -> Feature (native + banner)
 * -> Detail. Each visit to Feature (from Home, or back from Detail) must request fresh ads
 * (preloaded: shown at once; instant: shimmer, then the ad); recomposition and rotation must not.
 * Every request is in the IkAdSdk log.
 */
class ComposeNavQaActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NavQaApp(this) }
    }
}

@Composable
private fun NavButton(text: String, onClick: () -> Unit) {
    BasicText(
        text = text,
        style = TextStyle(color = Color.White, fontSize = 15.sp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .background(Color(0xFF00796B))
            .clickable {
                QaLog.log("--- $text")
                onClick()
            }
            .padding(10.dp)
    )
}

@Composable
private fun NavQaApp(activity: ComponentActivity) {
    val nav = rememberNavController()
    NavHost(navController = nav, startDestination = "home") {
        composable("home") { HomeScreen(nav) }
        composable("feature") { FeatureScreen(activity, nav) }
        composable("detail") { DetailScreen(nav) }
    }
}

@Composable
private fun Screen(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 40.dp, start = 12.dp, end = 12.dp, bottom = 12.dp)
    ) { content() }
}

@Composable
private fun HomeScreen(nav: NavController) = Screen {
    var mode by rememberSaveable { mutableIntStateOf(0) } // only to refresh the label
    BasicText("NAV HOME mode=${if (FirebaseValue.NATIVE_PRE_LOAD_ENABLE) "PRELOAD" else "INSTANT"} $mode")
    NavButton("N-1. Open feature") { nav.navigate("feature") }
    NavButton("N-2. Toggle native+banner preload") {
        val on = !FirebaseValue.NATIVE_PRE_LOAD_ENABLE
        FirebaseValue.NATIVE_PRE_LOAD_ENABLE = on
        FirebaseValue.BANNER_PRE_LOAD_ENABLE = on
        QaLog.log("native/banner mode=${if (on) "PRELOAD" else "INSTANT"}")
        mode++
    }
    NavButton("N-7. Toggle native+banner buffer 1/2 (now ${FirebaseValue.NATIVE_PRELOAD_BUFFER_SIZE})") {
        val size = if (FirebaseValue.NATIVE_PRELOAD_BUFFER_SIZE == 1) 2 else 1
        FirebaseValue.NATIVE_PRELOAD_BUFFER_SIZE = size
        FirebaseValue.BANNER_PRELOAD_BUFFER_SIZE = size
        QaLog.log("native/banner buffer size=$size")
        mode++
    }
}

@Composable
private fun FeatureScreen(activity: ComponentActivity, nav: NavController) = Screen {
    var recompositions by rememberSaveable { mutableIntStateOf(0) }
    val slotVm = rememberNativeAdViewModel("home_native")
    val slotState by slotVm.state.collectAsState()
    BasicText("NAV FEATURE recompose=$recompositions slot=$slotState")
    NavButton("N-3. Recompose ($recompositions)") { recompositions++ }
    NavButton("N-4. Open detail") { nav.navigate("detail") }
    NavButton("N-5. Back to home") { nav.popBackStack() }
    IkComposeNativeAd(activity, "details_native", enable = true, adViewType = 1)
    NativeAdSlot(activity, slotVm, enable = true, adViewType = 4)
    IkComposeBannerAd(activity, "home_banner", enable = true)
}

@Composable
private fun DetailScreen(nav: NavController) = Screen {
    BasicText("NAV DETAIL")
    NavButton("N-6. Back to feature") { nav.popBackStack() }
}
