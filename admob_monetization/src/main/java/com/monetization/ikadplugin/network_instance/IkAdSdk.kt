package com.monetization.ikadplugin.network_instance

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.monetization.ikadplugin.ads.AdGate
import com.monetization.ikadplugin.ads.NextGen
import com.google.android.libraries.ads.mobile.sdk.common.RequestConfiguration
import com.monetization.ikadplugin.BuildConfig
import com.monetization.ikadplugin.ads.banner.AdmobBannerAd
import com.monetization.ikadplugin.ads.collapse.AdmobCollapsibleBannerAd
import com.monetization.ikadplugin.ads.interstitial_ads.AdmobInterstitialAd
import com.monetization.ikadplugin.ads.native_ads.AdmobNativeAd
import com.monetization.ikadplugin.ads.open_ap_ads.AdmobOpenAppAd
import com.monetization.ikadplugin.ads.rewarded_interstitial.AdmobRewardedInterstitialAd
import com.monetization.ikadplugin.consent_sdk.GoogleMobileAdsConsentManager
import com.monetization.ikadplugin.consent_sdk.MediationPrivacy
import com.monetization.ikadplugin.internetController.InternetController
import com.monetization.ikadplugin.one_time_purchase.ProductsPurchaseHelper
import com.monetization.ikadplugin.pref.AdSharedPreference
import com.monetization.ikadplugin.subscription.SubscriptionConstant.isDebug
import com.monetization.ikadplugin.subscription.SubscriptionHelper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

object IkAdSdk {
    private var activityRef: WeakReference<Activity>? = null

    /** Application context, kept for API calls that take no context (e.g. preLoadNativeAd(key, enable)). */
    @Volatile
    internal var appContext: Context? = null
        private set

    fun setCurrentActivity(activity: Activity?) {
        if (activity != null) appContext = activity.applicationContext
        activityRef = if (activity != null) {
            WeakReference(activity)
        } else {
            null   // clear reference
        }
    }

    fun getCurrentActivity(): Activity? {
        return activityRef?.get()
    }

    val nativeController: AdmobNativeAd by lazy {
        AdmobNativeAd.getInstance()
    }

    val interstitialController by lazy {
        AdmobInterstitialAd.getInstance()
    }

    val rewardedInterstitialController by lazy {
        AdmobRewardedInterstitialAd.getInstance()
    }

    val bannerController by lazy {
        AdmobBannerAd.getInstance()
    }

    val collapseBannerController by lazy {
        AdmobCollapsibleBannerAd.getInstance()
    }

    val oneTimePurchaseController by lazy {
        ProductsPurchaseHelper.getInstance()
    }

    val subscriptionController by lazy {
        SubscriptionHelper.getInstance()
    }


    val openAppAdController by lazy {
        AdmobOpenAppAd.getInstance()
    }

    var isConsentCheck = false
    fun startSplash(
        context: Activity, consentVerifyID: String = "", consentCallback: (Any) -> Unit
    ) {

        appContext = context.applicationContext
        val consentManager = GoogleMobileAdsConsentManager.getInstance(context)
        startNetworkWatch(context)
        if (isConsentCheck) {
            consentCallback.invoke(consentManager.canRequestAds)
            return
        }
        // Test-device configuration must be in place before the SDK initializes or loads.
        if (isDebug && consentVerifyID.isNotEmpty()) {
            setRequestConfiguration(
                RequestConfiguration.Builder().setTestDeviceIds(listOf(consentVerifyID)).build()
            )
        }
        if (!AdSharedPreference.getInstance(context).isAppPurchased && InternetController.getInstance(context).isInternetConnected
        ) {
            consentManager.gatherConsent(context) { _ ->
                // The consent request failed (e.g. the network dropped): retry later.
                if (!consentManager.isConsentInfoUpdated) recoveryPending = true
                if (context.isFinishing || context.isDestroyed) return@gatherConsent
                initMobileSdk(context.applicationContext)
                if (consentManager.canRequestAds) {
                    isConsentCheck = true
                }
                consentCallback.invoke(consentManager.canRequestAds)
            }
        } else {
            // Offline start: consent could not be asked. When the internet comes back,
            // recoverAds() asks for it, starts the SDK and tells the ad formats to load.
            if (!AdSharedPreference.getInstance(context).isAppPurchased) recoveryPending = true
            initMobileSdk(context.applicationContext)
            consentCallback.invoke(consentManager.canRequestAds)
        }

    }

    private val sdkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isSdkInitStarted = AtomicBoolean(false)

    /** True once the Next-Gen SDK can load ads. Main thread only. */
    @Volatile
    var isSdkReady = false
        private set

    private class PendingWork(val block: () -> Unit, val onUnavailable: () -> Unit)

    /** Work waiting for [isSdkReady]; touched on the main thread only. */
    private val pendingUntilReady = ArrayList<PendingWork>()

    /**
     * How long to wait for mediation adapters after initialization starts. The SDK's own
     * adapter timeout is 30 s, far longer than a splash screen, so ads start after this cap.
     */
    private const val ADAPTER_WAIT_MS = 3_000L

    /** Re-check interval while the SDK itself is not initialized yet (slow devices). */
    private const val READY_POLL_MS = 250L

    /**
     * Queued loads fail after this long without a ready SDK, so no controller stays "loading"
     * forever and queued work stops holding on to screens.
     */
    private const val QUEUE_TIMEOUT_MS = 15_000L

    /** Bumped on every init attempt so stale timers of a failed attempt do nothing. Main thread. */
    private var initAttempt = 0

    /** The request configuration that went into the init config (see [setRequestConfiguration]). */
    @Volatile
    private var configuredAtInit: RequestConfiguration? = null

    /**
     * Initializes the Google Mobile Ads Next-Gen SDK once, off the main thread. Mediation
     * adapters (Meta, Mintegral, ...) are initialized by the SDK itself. The app ID is read from
     * the `com.google.android.gms.ads.APPLICATION_ID` manifest meta-data the host app already
     * declares for UMP. Call on the main thread.
     *
     * @return true when initialization is running or done, false when it cannot start.
     */
    fun initMobileSdk(context: Context): Boolean {
        if (isSdkReady || isSdkInitStarted.get()) return true
        if (!GoogleMobileAdsConsentManager.getInstance(context).canRequestAds) return false
        val appContext = context.applicationContext
        val appId = readAppId(appContext)
        this.appContext = appContext
        if (appId.isNullOrBlank()) {
            Log.e(TAG, "Missing com.google.android.gms.ads.APPLICATION_ID meta-data; ads disabled.")
            return false
        }
        if (!isSdkInitStarted.compareAndSet(false, true)) return true
        // Pangle needs its US privacy signal before the Google SDK initializes.
        MediationPrivacy.apply(appContext)
        val attempt = ++initAttempt
        NextGen.postDelayed(QUEUE_TIMEOUT_MS, Runnable { onInitTimeout(attempt) })
        sdkScope.launch {
            try {
                val requestConfiguration = pendingRequestConfiguration
                val config = InitializationConfig.Builder(appId).apply {
                    requestConfiguration?.let { setRequestConfiguration(it) }
                }.build()
                configuredAtInit = requestConfiguration
                MobileAds.initialize(appContext, config) { status ->
                    Log.d(TAG, "Adapters initialized in ${status.totalLatency} ms")
                    status.adapterStatusMap.forEach { (name, adapter) ->
                        Log.d(
                            TAG,
                            "  adapter ${name.substringAfterLast('.')}: ${adapter.initializationState} " +
                                "(${adapter.latency} ms) ${adapter.description}"
                        )
                    }
                    NextGen.onMain { tryMarkReady(appContext, attempt) }
                }
                // Do not hold ads hostage to a slow adapter.
                NextGen.postDelayed(ADAPTER_WAIT_MS, Runnable { tryMarkReady(appContext, attempt) })
            } catch (e: Exception) {
                Log.e(TAG, "MobileAds.initialize failed", e)
                NextGen.onMain { initFailed(attempt) }
            } catch (e: LinkageError) {
                // Missing / incompatible ads classes (e.g. stripped by R8): never crash the app.
                Log.e(TAG, "MobileAds classes unavailable", e)
                NextGen.onMain { initFailed(attempt) }
            }
        }
        return true
    }

    private fun sdkInitialized(): Boolean = try {
        MobileAds.isInitialized
    } catch (e: Exception) {
        false
    } catch (e: LinkageError) {
        false
    }

    /** Becomes ready only once the SDK reports itself initialized; polls until then. */
    private fun tryMarkReady(context: Context, attempt: Int) {
        if (isSdkReady || attempt != initAttempt || !isSdkInitStarted.get()) return
        if (!sdkInitialized()) {
            NextGen.postDelayed(READY_POLL_MS, Runnable { tryMarkReady(context, attempt) })
            return
        }
        isSdkReady = true
        // Test devices set while initialization was running were not in the init config.
        val latest = pendingRequestConfiguration
        if (latest != null && latest !== configuredAtInit) {
            try {
                MobileAds.setRequestConfiguration(latest)
            } catch (e: Exception) {
                Log.w(TAG, "setRequestConfiguration after init failed", e)
            }
        }
        // Mintegral wants its signal after the Google SDK is up; harmless for the others.
        MediationPrivacy.apply(context)
        val work = ArrayList(pendingUntilReady)
        pendingUntilReady.clear()
        work.forEach { item ->
            try {
                item.block()
            } catch (e: Exception) {
                Log.e(TAG, "Deferred ad load failed", e)
                failSafely(item)
            }
        }
    }

    private fun onInitTimeout(attempt: Int) {
        if (isSdkReady || attempt != initAttempt) return
        Log.w(TAG, "Ads SDK not ready after $QUEUE_TIMEOUT_MS ms; failing queued loads.")
        initFailed(attempt)
    }

    /** Fails every queued load and lets the next request retry initialization. */
    private fun initFailed(attempt: Int) {
        if (isSdkReady || attempt != initAttempt) return
        initAttempt++ // stale timers of this attempt become no-ops
        isSdkInitStarted.set(false)
        val work = ArrayList(pendingUntilReady)
        pendingUntilReady.clear()
        work.forEach { failSafely(it) }
    }

    private fun failSafely(item: PendingWork) {
        try {
            item.onUnavailable()
        } catch (e: Exception) {
            Log.e(TAG, "Ad failure callback failed", e)
        }
    }

    // region recovery after an offline start

    private val _adsAvailableEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /**
     * Fires (main thread) when ads became requestable again after the internet came back:
     * consent known, SDK ready. Compose slots that are empty retry on it.
     */
    internal val adsAvailableEvents: SharedFlow<Unit> = _adsAvailableEvents.asSharedFlow()

    @Volatile
    private var onAdsAvailableListener: (() -> Unit)? = null

    /**
     * Called on the main thread when ads can load again after the app started (or lost the
     * internet) offline. XML screens can re-populate their native / banner frames here; Compose
     * slots, the app open ad and preloaded interstitials retry on their own.
     */
    fun setOnAdsAvailableListener(listener: (() -> Unit)?) {
        onAdsAvailableListener = listener
    }

    private val networkWatchStarted = AtomicBoolean(false)

    /** Consent still has to be asked (offline start or failed request). Main thread. */
    private var recoveryPending = false
    private var consentRequestInFlight = false
    private var resumedActivityRef: WeakReference<Activity>? = null

    private val lifecycleCallbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) {
            if (isAdsSdkActivity(activity)) return
            resumedActivityRef = WeakReference(activity)
            // Back in the app with the internet on while consent is still missing.
            val internet = InternetController.getInstance(activity)
            if (recoveryPending && (internet.online.value || internet.isInternetConnected)) {
                recoverAds(activity.applicationContext)
            }
        }

        override fun onActivityPaused(activity: Activity) {
            if (resumedActivityRef?.get() === activity) resumedActivityRef = null
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    private fun isAdsSdkActivity(activity: Activity): Boolean {
        val name = activity.javaClass.name
        return name.startsWith("com.google.android.libraries.ads") ||
            name.startsWith("com.google.android.gms.ads") ||
            name.startsWith("com.google.android.ump") ||
            name.startsWith("com.facebook.ads")
    }

    /** An activity that can host the consent form right now. */
    private fun resumedActivity(): Activity? =
        resumedActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
            ?: getCurrentActivity()?.takeIf { !it.isFinishing && !it.isDestroyed && !isAdsSdkActivity(it) }

    /** Watches the network once per process and recovers ads when it comes back. */
    private fun startNetworkWatch(context: Context) {
        if (!networkWatchStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        (appContext as? Application)?.registerActivityLifecycleCallbacks(lifecycleCallbacks)
        if (context is Activity && !isAdsSdkActivity(context)) {
            resumedActivityRef = WeakReference(context)
        }
        val internet = InternetController.getInstance(appContext)
        internet.startWatching()
        sdkScope.launch(Dispatchers.Main) {
            var wasOnline = internet.online.value
            internet.online.collect { online ->
                if (online && !wasOnline) {
                    Log.d(TAG, "Internet is back")
                    recoverAds(appContext)
                }
                wasOnline = online
            }
        }
    }

    /**
     * Internet is back (or the user returned with it on): ask for consent if this process never
     * could, start the SDK, then tell every format to load. Main thread.
     */
    private fun recoverAds(context: Context) {
        if (AdSharedPreference.getInstance(context).isAppPurchased) {
            recoveryPending = false
            return
        }
        val internet = InternetController.getInstance(context)
        // The network callback can report the network validated a moment before activeNetwork
        // does: trust either, and keep the retry pending when neither says online.
        if (!internet.online.value && !internet.isInternetConnected) {
            recoveryPending = true
            return
        }
        val consentManager = GoogleMobileAdsConsentManager.getInstance(context)
        if (!consentManager.isConsentInfoUpdated) {
            if (consentRequestInFlight) return
            // The consent form needs a visible activity: in the background, ask on the next resume.
            val activity = if (AdGate.isAppInForeground()) resumedActivity() else null
            if (activity == null) {
                recoveryPending = true // asked on the next activity resume
                Log.d(TAG, "Consent is needed: waiting for the app to be on screen")
                return
            }
            recoveryPending = false
            consentRequestInFlight = true
            Log.d(TAG, "Internet is back: requesting consent")
            consentManager.gatherConsent(activity) { _ ->
                NextGen.onMain {
                    consentRequestInFlight = false
                    if (!consentManager.isConsentInfoUpdated) {
                        recoveryPending = true
                        return@onMain
                    }
                    if (consentManager.canRequestAds) isConsentCheck = true
                    announceWhenReady(context)
                }
            }
            return
        }
        recoveryPending = false
        announceWhenReady(context)
    }

    private fun announceWhenReady(context: Context) {
        if (!GoogleMobileAdsConsentManager.getInstance(context).canRequestAds) {
            Log.d(TAG, "Internet is back but consent does not allow ads")
            return
        }
        whenSdkReady(
            context,
            onUnavailable = { Log.w(TAG, "Internet is back but the ads SDK is not ready") }
        ) {
            Log.d(TAG, "Ads available again after the internet came back")
            _adsAvailableEvents.tryEmit(Unit)
            runCatching { AdmobOpenAppAd.getInstance().onAdsAvailable() }
                .onFailure { Log.w(TAG, "App open retry failed", it) }
            runCatching { AdmobInterstitialAd.getInstance().onAdsAvailable() }
                .onFailure { Log.w(TAG, "Interstitial retry failed", it) }
            runCatching { AdmobRewardedInterstitialAd.getInstance().onAdsAvailable() }
                .onFailure { Log.w(TAG, "Rewarded interstitial retry failed", it) }
            try {
                onAdsAvailableListener?.invoke()
            } catch (e: Exception) {
                Log.w(TAG, "onAdsAvailable listener failed", e)
            }
        }
    }

    // endregion

    /**
     * Runs [block] on the main thread once the SDK can load ads. Loading before initialization
     * throws in the Next-Gen SDK, so every load path goes through here. Starts initialization if
     * the host app has not (consent permitting). When the SDK cannot become ready (no consent,
     * no app ID, init failure, [QUEUE_TIMEOUT_MS]) [onUnavailable] runs instead, on the main
     * thread, so the caller can treat it as a failed load. [onUnavailable] also runs when
     * [block] throws.
     */
    internal fun whenSdkReady(context: Context, onUnavailable: () -> Unit, block: () -> Unit) {
        NextGen.onMain {
            val item = PendingWork(block, onUnavailable)
            if (isSdkReady) {
                try {
                    block()
                } catch (e: Exception) {
                    Log.e(TAG, "Ad load failed", e)
                    failSafely(item)
                }
                return@onMain
            }
            if (!initMobileSdk(context)) {
                failSafely(item)
                return@onMain
            }
            pendingUntilReady.add(item)
        }
    }

    /**
     * Records the user's US "Do not sell or share my personal information" choice and passes it
     * to the mediation networks that need it in code (Mintegral, Liftoff, Pangle, BIGO).
     * Pass null to fall back to the consent platform's GPP / US Privacy strings.
     */
    fun setUsPrivacyOptOut(context: Context, optedOut: Boolean?) {
        MediationPrivacy.setUsOptOut(context, optedOut)
        MediationPrivacy.apply(context)
    }

    /**
     * Test devices etc. Before initialization they go into the init config; while it runs they
     * are applied once it finishes; afterwards immediately.
     */
    @Volatile
    private var pendingRequestConfiguration: RequestConfiguration? = null

    internal fun setRequestConfiguration(configuration: RequestConfiguration) {
        pendingRequestConfiguration = configuration
        if (sdkInitialized()) {
            try {
                MobileAds.setRequestConfiguration(configuration)
            } catch (e: Exception) {
                Log.w(TAG, "setRequestConfiguration failed", e)
            }
        }
    }

    private fun readAppId(context: Context): String? = try {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getApplicationInfo(
                context.packageName, PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong())
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        }
        info.metaData?.getString("com.google.android.gms.ads.APPLICATION_ID")
    } catch (e: Exception) {
        Log.e(TAG, "Could not read the AdMob app ID", e)
        null
    }

    private const val TAG = "IkAdSdk"
}
