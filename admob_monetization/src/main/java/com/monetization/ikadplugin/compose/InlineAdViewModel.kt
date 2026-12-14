package com.monetization.ikadplugin.compose

import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.monetization.ikadplugin.ads.AdGate
import com.monetization.ikadplugin.ads.NativeViewPopulate
import com.monetization.ikadplugin.network_instance.IkAdSdk
import com.monetization.ikadplugin.one_time_purchase.ProductsPurchaseHelper
import com.monetization.ikadplugin.subscription.SubscriptionHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference

/**
 * Shared machinery for [NativeAdViewModel] and [BannerAdViewModel].
 *
 * The ViewModel owns the ad frame, so a loaded ad survives navigation, LazyColumn scroll-out and
 * configuration changes without a new request:
 * - the frame (and every ad view in it) is built on a [MutableContextWrapper]; on rotation it is
 *   re-pointed to the new activity, and while the slot is off screen it points to the
 *   application context, so a back-stack ViewModel never keeps a destroyed activity alive;
 * - ads in the slot follow [slotLifecycleOwner]: resumed while the slot is composed on a resumed
 *   screen, paused otherwise (banners stop refreshing), destroyed in [onCleared];
 * - state comes from the ad classes' result callback (no polling), with a 20 s safety timeout.
 */
abstract class InlineAdViewModel internal constructor(
    protected val placementKey: String,
    private val adViewClass: Class<*>,
) : ViewModel() {

    private val _state = MutableStateFlow<AdSlotState>(AdSlotState.Idle)
    val state: StateFlow<AdSlotState> = _state.asStateFlow()

    private var adFrame: LinearLayout? = null
    private var frameContext: MutableContextWrapper? = null
    private var frameActivityRef: WeakReference<Activity>? = null
    private var appContext: Context? = null

    /** Inputs of the last accepted request, so recomposition alone can't trigger a reload. */
    private var lastRequest: Any? = null

    /** Increments on every new request / release, so late results of old requests are ignored. */
    private var requestId = 0
    private var timeoutJob: Job? = null

    private val slotLifecycle = SlotLifecycle()

    /** The lifecycle the ads of this slot are bound to (never the activity's). */
    internal val slotLifecycleOwner: LifecycleOwner get() = slotLifecycle

    init {
        viewModelScope.launch {
            merge(
                ProductsPurchaseHelper.getInstance().appPurchased,
                SubscriptionHelper.getInstance().appSubscribed
            ).collect { purchased ->
                if (purchased) hideAndRelease()
            }
        }
    }

    // region frame

    /**
     * The frame this placement loads into, ready to be attached by an `AndroidView` factory.
     * Detaching from a previous (discarded) AndroidView node happens only here.
     */
    internal fun frameToAttach(activity: Activity): LinearLayout =
        frameFor(activity).also { frame ->
            (frame.parent as? ViewGroup)?.removeView(frame)
        }

    private fun frameFor(activity: Activity): LinearLayout {
        appContext = activity.applicationContext
        val existing = adFrame
        if (existing != null) {
            pointFrameAt(activity)
            return existing
        }
        val wrapper = MutableContextWrapper(activity)
        val fresh = LinearLayout(wrapper).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        adFrame = fresh
        frameContext = wrapper
        frameActivityRef = WeakReference(activity)
        return fresh
    }

    /** Re-points the frame and the banner inside it at [context] (an activity or the app). */
    private fun pointFrameAt(context: Context) {
        frameContext?.baseContext = context
        (findAdView(adFrame, AdView::class.java)?.context as? MutableContextWrapper)?.baseContext = context
        if (context is Activity) {
            if (frameActivityRef?.get() !== context && _state.value == AdSlotState.Loading) {
                // The activity changed while a request was in flight: let the next load() retry.
                lastRequest = null
            }
            frameActivityRef = WeakReference(context)
        }
    }

    /** Context the ad classes should inflate with: follows the activity across rotations. */
    protected fun frameContext(activity: Activity): Context = frameFor(activity).context

    // endregion

    // region slot lifecycle (driven by the composable)

    internal fun onScreenState(state: Lifecycle.State) {
        val target = when {
            state.isAtLeast(Lifecycle.State.RESUMED) -> Lifecycle.State.RESUMED
            state.isAtLeast(Lifecycle.State.STARTED) -> Lifecycle.State.STARTED
            else -> Lifecycle.State.CREATED
        }
        slotLifecycle.moveTo(target)
        if (retryWhenVisible && target.isAtLeast(Lifecycle.State.STARTED)) {
            retryWhenVisible = false
            if (_state.value == AdSlotState.Hidden) _refreshTick.value++
        }
    }

    /** The slot left composition (navigation, scroll-out): pause ads and drop the activity. */
    internal fun onSlotDetached() {
        slotLifecycle.moveTo(Lifecycle.State.CREATED)
        appContext?.let { pointFrameAt(it) }
        frameActivityRef = null
    }

    // endregion

    // region refresh on return

    /**
     * Set by the slot on every composition. When true, coming back to the screen after leaving
     * it requests a fresh ad; recomposition, scrolling the slot out and back, rotation, a
     * full-screen ad shown over the screen and the app going to background keep the current ad.
     */
    internal var refreshOnReturn = false

    private val _refreshTick = MutableStateFlow(0)

    /** Changes when the screen came back while the slot stayed composed: the slot reloads. */
    internal val refreshTick: StateFlow<Int> = _refreshTick.asStateFlow()

    init {
        // Started offline (or lost the internet): an empty slot loads as soon as ads are
        // available again, without waiting for the user to leave and re-enter the screen.
        // A slot showing an ad is left alone.
        // A slot whose screen is not visible (back stack, background) waits until it is, so no
        // ad is loaded where nobody can see it.
        viewModelScope.launch {
            IkAdSdk.adsAvailableEvents.collect {
                if (_state.value != AdSlotState.Hidden) return@collect
                if (slotLifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    _refreshTick.value++
                } else {
                    retryWhenVisible = true
                }
            }
        }
    }

    /** Ads became available while this slot's screen was not visible: retry once it is. */
    private var retryWhenVisible = false

    private var refreshPending = false
    private var watchedLifecycle: Lifecycle? = null
    private var watchedActivityRef: WeakReference<Activity>? = null

    /** When the screen last stopped (0 = not stopped, or the stop was already handled). */
    private var stoppedAt = 0L
    private var stopCause = StopCause.NONE
    private var stopCheckJob: Job? = null

    private enum class StopCause { NONE, PENDING, LEFT_SCREEN, FULL_SCREEN_AD, BACKGROUND }

    /**
     * Home slots: keep a shown ad forever (no refresh on return), but when the slot is empty
     * (failed, no fill, timed out) coming back to the screen requests again, even if the slot
     * stayed composed the whole time (e.g. the other screens are separate activities).
     */
    internal var retryWhenEmpty = false

    private fun retryIfEmpty() {
        if (retryWhenEmpty && _state.value == AdSlotState.Hidden) _refreshTick.value++
    }

    private val screenObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_STOP -> onScreenStopped()
            Lifecycle.Event.ON_START -> {
                onScreenReturned()
                retryIfEmpty()
            }
            Lifecycle.Event.ON_DESTROY -> unwatchScreen()
            else -> Unit
        }
    }

    /**
     * Follows the screen's lifecycle ([owner] is the NavBackStackEntry with Navigation Compose,
     * the activity otherwise). Unlike the slot lifecycle this observer stays registered while the
     * slot is off screen, so a return is noticed even if the slot left composition first.
     */
    internal fun watchScreen(owner: LifecycleOwner, activity: Activity) {
        watchedActivityRef = WeakReference(activity)
        val lifecycle = owner.lifecycle
        if (lifecycle === watchedLifecycle) return
        watchedLifecycle?.removeObserver(screenObserver)
        watchedLifecycle = lifecycle
        lifecycle.addObserver(screenObserver)
    }

    private fun unwatchScreen() {
        watchedLifecycle?.removeObserver(screenObserver)
        watchedLifecycle = null
    }

    private fun onScreenStopped() {
        if (!refreshOnReturn) return
        if (watchedActivityRef?.get()?.isChangingConfigurations == true) return // rotation
        stoppedAt = AdGate.now()
        stopCause = if (coveredByFullScreenAd()) StopCause.FULL_SCREEN_AD else StopCause.PENDING
        stopCheckJob?.cancel()
        if (stopCause == StopCause.PENDING) {
            // The app's "went to background" state arrives ~700 ms after its last activity stops.
            stopCheckJob = viewModelScope.launch {
                delay(STOP_CHECK_DELAY_MS)
                if (stoppedAt != 0L && stopCause == StopCause.PENDING) stopCause = classifyStop()
            }
        }
    }

    /**
     * A full-screen ad is showing, or is about to (show() was called and nothing has closed
     * since). An ad that has just closed does not count: a stop right after it is the app
     * navigating on from onAdClosed, which is a real departure from the screen.
     */
    private fun coveredByFullScreenAd(): Boolean {
        if (AdGate.isFullScreenAdShowing()) return true
        val shownAt = AdGate.lastFullScreenAdShowAt
        return shownAt > AdGate.lastFullScreenAdClosedAt &&
            AdGate.now() - shownAt < FULL_SCREEN_WINDOW_MS
    }

    private fun classifyStop(): StopCause = when {
        coveredByFullScreenAd() -> StopCause.FULL_SCREEN_AD
        !AdGate.isAppInForeground() -> StopCause.BACKGROUND
        else -> StopCause.LEFT_SCREEN
    }

    /**
     * The screen is coming back (it started again, or the slot is composed again before that).
     * Decides once per stop whether the user had really left it.
     */
    private fun onScreenReturned() {
        if (stoppedAt == 0L) return
        val since = stoppedAt
        val cause = if (stopCause == StopCause.PENDING) classifyStop() else stopCause
        stoppedAt = 0L
        stopCause = StopCause.NONE
        stopCheckJob?.cancel()
        val refresh = when (cause) {
            StopCause.LEFT_SCREEN -> true
            // Covered by an ad: refresh only if the user went on to another screen after the ad
            // closed (e.g. navigate() in onAdClosed before the screen started again), not when
            // the ad closes back onto this one.
            StopCause.FULL_SCREEN_AD -> {
                val closedAt = AdGate.lastFullScreenAdClosedAt
                closedAt > since && AdGate.now() - closedAt > FULL_SCREEN_WINDOW_MS
            }
            else -> false
        }
        if (refresh) {
            refreshPending = true
            _refreshTick.value++
        }
    }

    /** Token of the slot instance that last entered composition (see [onSlotEntered]). */
    private var entryToken: String? = null

    /**
     * Called during composition by the simple composables with a token kept in
     * `rememberSaveable`. The token survives what should keep the ad (LazyColumn scroll out / in,
     * rotation, a back-stack entry coming back) and is new when the composable enters the screen
     * afresh, e.g. screens switched with `if` / `when` in one activity, where the screen lifecycle
     * never stops. A new token drops the shown ad, so the next load requests a fresh one.
     */
    internal fun onSlotEntered(token: String) {
        val previous = entryToken
        entryToken = token
        if (previous != null && previous != token) refreshPending = true
    }

    // endregion

    // region loading

    /**
     * Called on every entry to the screen. Does nothing when an ad is already showing in the
     * cached frame; requests one otherwise, including after a previous failure.
     *
     * [load] must call into the ad class with the frame and pass `onResult` through.
     */
    protected fun requestLoad(
        requestKey: Any,
        activity: Activity,
        allowed: Boolean,
        load: (frame: LinearLayout, onResult: (Boolean) -> Unit) -> Unit
    ) {
        val frame = frameFor(activity)

        if (refreshOnReturn && stoppedAt != 0L) onScreenReturned()
        if (refreshPending) {
            refreshPending = false
            // A request already in flight is fresh enough; otherwise drop the shown ad.
            if (_state.value != AdSlotState.Loading) lastRequest = null
        }

        if (_state.value == AdSlotState.Loading && lastRequest != null) return
        if (_state.value == AdSlotState.Loaded &&
            requestKey == lastRequest &&
            containsAdView(frame, adViewClass)
        ) {
            return // already filled and intact: reuse it, no new request
        }

        lastRequest = requestKey
        val id = ++requestId
        timeoutJob?.cancel()

        if (!allowed) {
            NativeViewPopulate.clearAdFrame(frame)
            _state.value = AdSlotState.Hidden
            return
        }

        NativeViewPopulate.clearAdFrame(frame)
        frame.visibility = View.VISIBLE
        _state.value = AdSlotState.Loading
        timeoutJob = viewModelScope.launch {
            delay(LOAD_TIMEOUT_MS)
            if (id == requestId && _state.value == AdSlotState.Loading) {
                _state.value = AdSlotState.Hidden
            }
        }
        load(frame) { shown ->
            if (id != requestId) return@load // result of a request that was replaced
            timeoutJob?.cancel()
            _state.value = if (shown) AdSlotState.Loaded else AdSlotState.Hidden
        }
    }

    /** Drops the cached ad so the next entry to the screen requests a fresh one. */
    fun reset() {
        refreshPending = false
        requestId++
        timeoutJob?.cancel()
        releaseFrame()
        lastRequest = null
        _state.value = AdSlotState.Idle
    }

    private fun hideAndRelease() {
        requestId++
        timeoutJob?.cancel()
        adFrame?.let { NativeViewPopulate.clearAdFrame(it) }
        _state.value = AdSlotState.Hidden
    }

    private fun releaseFrame() {
        adFrame?.let { frame ->
            NativeViewPopulate.clearAdFrame(frame)
            (frame.parent as? ViewGroup)?.removeView(frame)
        }
        adFrame = null
        frameContext = null
        frameActivityRef = null
    }

    override fun onCleared() {
        unwatchScreen()
        requestId++
        timeoutJob?.cancel()
        releaseFrame()
        slotLifecycle.moveTo(Lifecycle.State.DESTROYED)
        super.onCleared()
    }

    // endregion

    /** Lifecycle owned by the ViewModel; never follows the activity into DESTROYED on rotation. */
    private class SlotLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.CREATED
        }
        override val lifecycle: Lifecycle get() = registry

        fun moveTo(state: Lifecycle.State) {
            if (registry.currentState == Lifecycle.State.DESTROYED) return
            registry.currentState = state
        }
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 20_000L

        /** Wait after a stop before asking whether the app went to background. */
        const val STOP_CHECK_DELAY_MS = 1_500L

        /** A full-screen ad event this close to a stop / return means the ad caused it. */
        const val FULL_SCREEN_WINDOW_MS = 2_000L
    }
}
