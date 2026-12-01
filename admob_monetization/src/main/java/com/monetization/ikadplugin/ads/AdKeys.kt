package com.monetization.ikadplugin.ads

object AdKeys {
    @Volatile
    var canShowOpenAd = true

    @Volatile
    var isPermissionCheck = false

    /**
     * Host-maintained "app is paused" flag. Since 0.1.33 the SDK also checks the real process
     * state (ProcessLifecycleOwner) right before showing a full-screen ad, so a wrong reset of
     * this flag (e.g. in onActivityDestroyed) can no longer let an ad show in the background.
     */
    @Volatile
    var IS_APP_PAUSE = false

    @Volatile
    var isShowingOpenAd = false

    @Volatile
    var iapScreenShow = false

    /**
     * Set when the user clicks any ad (or leaves for billing): the next app foreground then
     * skips the app open ad once, so returning from the Play Store never lands on another ad.
     * Host apps can set it before starting a share / billing / external intent.
     */
    @Volatile
    var skipNextOpenAd = false
}
