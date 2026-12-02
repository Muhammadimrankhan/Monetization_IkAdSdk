package com.monetization.ikadplugin.ads_duration_tracker

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import com.google.firebase.analytics.FirebaseAnalytics
import com.monetization.ikadplugin.ads.AdKeys
import com.monetization.ikadplugin.subscription.SubscriptionConstant.isDebug

object AdClickDurationTracker : Application.ActivityLifecycleCallbacks {

    private const val EVENT_AD_CLICK_RETURN_DURATION = "ad_click_return_duration"
    private const val EVENT_AD_CLICK = "ad_click"
    private const val EVENT_AD_REQUEST_FAIL = "ad_request_fail"
    private const val EVENT_AD_REQUEST_CALLING = "ad_request_calling"
    private const val EVENT_AD_REQUEST_DURATION = "ad_request_duration_end"
    private const val EVENT_AD_REQUEST_WARN = "ad_request_warning"
    private const val EVENT_AD_REQUEST_ERROR = "ad_request_error"
    private const val EVENT_AD_REQUEST_MATCH = "ad_request_Loaded"
    private const val EVENT_AD_USER_EARN_REWARDED = "user_earn_rewarded_value"
    private const val EVENT_AD_SHOW = "ad_show"
    private const val EVENT_AD_SHOW_FAIL = "ad_show_fail"
    private const val EVENT_AD_PAID_REVENUE = "ad_paid_revenue"

    private const val PARAM_AD_TYPE = "ad_type"
    private const val PARAM_AD_ID_REF = "ad_id_ref"
    private const val PARAM_DURATION_MILLIS = "duration_millis"
    private const val PARAM_DURATION_SECONDS = "duration_seconds"

    /**
     * Optional guard to avoid logging fake/instant resumes.
     * Example: banner/native click may not always leave the app.
     */
    private const val MIN_VALID_DURATION_MILLIS = 500L

    private var firebaseAnalytics: FirebaseAnalytics? = null
    private var isRegistered = false

    private var clickStartTimeMillis: Long = 0L
    private var waitingForAppResume = false

    private var clickedAdType: String = ""
    private var clickedAdIdReferenceName: String = ""


    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /**
     * Debug toast that is safe from any thread. Paid events (native ads especially) arrive on a
     * background thread, where Toast.makeText throws: that exception used to abort the paid-event
     * handler, so the host's revenue listener never ran in debug builds.
     */
    private fun debugToast(context: Context, text: String) {
        Log.d("IkAdSdk", text.replace('\n', ' '))
        val appContext = context.applicationContext
        mainHandler.post {
            try {
                Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Log.w("IkAdSdk", "Debug toast failed", e)
            }
        }
    }

    fun init(application: Application) {
        if (isRegistered) return
        firebaseAnalytics = FirebaseAnalytics.getInstance(application)
        application.registerActivityLifecycleCallbacks(this)

        isRegistered = true
    }

    fun startTracking(
        context: Context,
        adType: AdType,
        adIdReferenceName: String = ""
    ) {

        clickStartTimeMillis = SystemClock.elapsedRealtime()
        waitingForAppResume = true
        // The user is leaving the app because of an ad click: the next app foreground must
        // not trigger an app open ad (accidental-click / invalid-traffic risk).
        AdKeys.skipNextOpenAd = true

        clickedAdType = adType.firebaseName
        clickedAdIdReferenceName = adIdReferenceName

        if (isDebug) {
            debugToast(context, "$EVENT_AD_CLICK\nAd Type: ${adType.firebaseName}\nAd Ref: $adIdReferenceName")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_CLICK,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, clickedAdType)
                    putString(PARAM_AD_ID_REF, clickedAdIdReferenceName)
                }
            )
        }
    }

    private fun logDurationIfNeeded(context: Context) {
        if (!waitingForAppResume || clickStartTimeMillis <= 0L) return

        val durationMillis = SystemClock.elapsedRealtime() - clickStartTimeMillis

        if (durationMillis < MIN_VALID_DURATION_MILLIS) {
            reset()
            return
        }

        val durationSeconds = durationMillis / 1000
        if (isDebug) {
            debugToast(context, "$EVENT_AD_CLICK_RETURN_DURATION" +
                        "\nAd Type: ${clickedAdType}" +
                        "\nAd Ref: $clickedAdIdReferenceName" +
                        "\ndurationMillis: ${durationMillis}" +
                        "\ndurationSeconds: ${durationSeconds}")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_CLICK_RETURN_DURATION,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, clickedAdType)
                    putString(PARAM_AD_ID_REF, clickedAdIdReferenceName)
                    putLong(PARAM_DURATION_MILLIS, durationMillis)
                    putLong(PARAM_DURATION_SECONDS, durationSeconds)
                }
            )
        }
        reset()
    }

    fun reset() {
        clickStartTimeMillis = 0L
        waitingForAppResume = false
        clickedAdType = ""
        clickedAdIdReferenceName = ""
    }

    fun adRequestFail(
        context: Context,
        adType: AdType,
        adIdReferenceName: String = ""
    ) {
        // No reset() here: a background request failing must not erase an ad-click
        // duration that is still being measured.
        if (isDebug) {
            debugToast(context, "$EVENT_AD_REQUEST_FAIL\nAd Type: ${adType.firebaseName}\nAd Ref: $adIdReferenceName")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_REQUEST_FAIL,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, adType.firebaseName)
                    putString(PARAM_AD_ID_REF, adIdReferenceName)
                }
            )
        }
    }

    fun adRequestCalling(
        context: Context,
        adType: AdType,
        adIdReferenceName: String = ""
    ) {
        if (isDebug) {
            debugToast(context, "$EVENT_AD_REQUEST_CALLING\nAd Type: ${adType.firebaseName}\nAd Ref: $adIdReferenceName")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_REQUEST_CALLING,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, adType.firebaseName)
                    putString(PARAM_AD_ID_REF, adIdReferenceName)
                }
            )
        }
    }

   fun adRequestDurationEnd(
        context: Context,
        adType: AdType,
        adIdReferenceName: String = ""
    ) {

        if (isDebug) {
            debugToast(context, "$EVENT_AD_REQUEST_DURATION\nAd Type: ${adType.firebaseName}\nAd Ref: $adIdReferenceName")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_REQUEST_DURATION,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, adType.firebaseName)
                    putString(PARAM_AD_ID_REF, adIdReferenceName)
                }
            )
        }
    }

    fun adRequestMatch(
        context: Context,
        adType: AdType,
        adIdReferenceName: String = ""
    ) {
        if (isDebug) {
            debugToast(context, "$EVENT_AD_REQUEST_MATCH\nAd Type: ${adType.firebaseName}\nAd Ref: $adIdReferenceName")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_REQUEST_MATCH,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, adType.firebaseName)
                    putString(PARAM_AD_ID_REF, adIdReferenceName)
                }
            )
        }
    }

    fun adShow(
        context: Context,
        adType: AdType,
        adIdReferenceName: String = ""
    ) {

        if (isDebug) {
            debugToast(context, "$EVENT_AD_SHOW\nAd Type: ${adType.firebaseName}\nAd Ref: $adIdReferenceName")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_SHOW,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, adType.firebaseName)
                    putString(PARAM_AD_ID_REF, adIdReferenceName)
                }
            )
        }
    }

    /** Logged when a loaded full-screen ad fails to show (kept apart from request failures). */
    fun adShowFail(
        context: Context,
        adType: AdType,
        adIdReferenceName: String = "",
        errorMessage: String = ""
    ) {
        Log.w("IkAdSdk", "$EVENT_AD_SHOW_FAIL [${adType.firebaseName}][$adIdReferenceName] $errorMessage")
        if (isDebug) {
            debugToast(context, "$EVENT_AD_SHOW_FAIL\nAd Type: ${adType.firebaseName}\nAd Ref: $adIdReferenceName")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_SHOW_FAIL,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, adType.firebaseName)
                    putString(PARAM_AD_ID_REF, adIdReferenceName)
                    putString("message", errorMessage.take(100))
                }
            )
        }
    }

    fun warn(
        context: Context,
        adType: String,
        stage: String,
        placement: String,
        message: String
    ) {

        if (isDebug) {
            debugToast(context, "$EVENT_AD_REQUEST_WARN\n[$adType][$stage][$placement] $message")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_REQUEST_WARN,
                Bundle().apply {
                    putString("adType", adType)
                    putString("stage", stage)
                    putString("placement", placement)
                    putString("message", message)
                }
            )
        }
    }

    fun error(
        context: Context,
        adType: String,
        stage: String,
        placement: String,
        throwable: Throwable? = null,
        message: String
    ) {
        Log.e("IkAdSdk", "[$adType][$stage][$placement] $message", throwable)
        if (isDebug) {
            debugToast(context, "$EVENT_AD_REQUEST_ERROR\n[$adType][$stage][$placement] $message ${throwable?.message}")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_REQUEST_ERROR,
                Bundle().apply {
                    putString("adType", adType)
                    putString("stage", stage)
                    putString("placement", placement)
                    putString("message", message)
                    putString("throwable", throwable?.message)
                }
            )
        }
    }

    fun userEarnedRewardedValue(
        context: Context,
        rewardType: String,
        rewardAmount: Int
    ) {
        if (isDebug) {
            debugToast(context, "$EVENT_AD_USER_EARN_REWARDED\nrewardType: ${rewardType}\nrewardAmount: $rewardAmount")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_USER_EARN_REWARDED,
                Bundle().apply {
                    putString("rewardType", rewardType)
                    putInt("rewardAmount", rewardAmount)
                }
            )
        }
    }

    fun adRevenue(
        context: Context,
        event: AdRevenueEvent,
        logStandardAdImpression: Boolean
    ) {
        if (isDebug) {
            debugToast(context, "$EVENT_AD_PAID_REVENUE\nAd Type: ${event.adType.firebaseName}\nAd Ref: ${event.placement}" +
                        "\nValue: ${event.value} ${event.currencyCode}\nSource: ${event.adSourceName}")
        } else {
            firebaseAnalytics?.logEvent(
                EVENT_AD_PAID_REVENUE,
                Bundle().apply {
                    putString(PARAM_AD_TYPE, event.adType.firebaseName)
                    putString(PARAM_AD_ID_REF, event.placement)
                    putString(FirebaseAnalytics.Param.AD_UNIT_NAME, event.adUnitId)
                    putString(FirebaseAnalytics.Param.AD_SOURCE, event.adSourceName)
                    putDouble(FirebaseAnalytics.Param.VALUE, event.value)
                    putString(FirebaseAnalytics.Param.CURRENCY, event.currencyCode)
                    putLong("precision_type", event.precisionType.toLong())
                }
            )
            if (logStandardAdImpression) {
                firebaseAnalytics?.logEvent(
                    FirebaseAnalytics.Event.AD_IMPRESSION,
                    Bundle().apply {
                        putString(FirebaseAnalytics.Param.AD_PLATFORM, "admob")
                        putString(FirebaseAnalytics.Param.AD_SOURCE, event.adSourceName)
                        putString(FirebaseAnalytics.Param.AD_FORMAT, event.adType.firebaseName)
                        putString(FirebaseAnalytics.Param.AD_UNIT_NAME, event.adUnitId)
                        putDouble(FirebaseAnalytics.Param.VALUE, event.value)
                        putString(FirebaseAnalytics.Param.CURRENCY, event.currencyCode)
                    }
                )
            }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        logDurationIfNeeded(activity)
        // If the app really went to the background after an ad click, the app open ad's
        // onStart has already consumed this flag (process ON_START runs before resume). If the
        // click only opened an overlay (e.g. Play's inline install sheet) the app never left,
        // so clear the flag here instead of letting it skip a later, legitimate open ad.
        // The ads SDK's own activities (AdActivity, Audience Network screens) run in this
        // process right after a click: they are not the user coming back to the app.
        val name = activity.javaClass.name
        if (name.startsWith("com.google.android.libraries.ads") || name.startsWith("com.google.android.gms.ads") ||
            name.startsWith("com.facebook.ads")
        ) return
        AdKeys.skipNextOpenAd = false
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}
}

enum class AdType(val firebaseName: String) {
    INTERSTITIAL("interstitial"),
    APP_OPEN("app_open"),
    BANNER("banner"),
    NATIVE("native"),
    REWARDED("rewarded"),
    REWARDED_INTERSTITIAL("rewarded_interstitial")
}