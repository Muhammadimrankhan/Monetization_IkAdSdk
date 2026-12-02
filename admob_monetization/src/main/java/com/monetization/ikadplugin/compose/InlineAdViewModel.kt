package com.monetization.ikadplugin.compose

import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.monetization.ikadplugin.ads.NativeViewPopulate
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
    }

    /** The slot left composition (navigation, scroll-out): pause ads and drop the activity. */
    internal fun onSlotDetached() {
        slotLifecycle.moveTo(Lifecycle.State.CREATED)
        appContext?.let { pointFrameAt(it) }
        frameActivityRef = null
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
    }
}
