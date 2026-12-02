package com.monetization.ikadplugin.ads

import android.os.Handler
import android.os.Looper

/**
 * Glue for the GMA Next-Gen SDK.
 *
 * Next-Gen delivers load, event and paid callbacks on background threads, while every controller in
 * this library keeps its state on the main thread and touches views. Every SDK callback body is
 * therefore wrapped in [onMain].
 */
internal object NextGen {

    private val mainHandler = Handler(Looper.getMainLooper())

    val isMainThread: Boolean get() = Looper.myLooper() == Looper.getMainLooper()

    /** Runs [block] on the main thread: inline when already there, posted otherwise. */
    fun onMain(block: () -> Unit) {
        if (isMainThread) block() else mainHandler.post(block)
    }

    /** Always posts, even from the main thread (for callbacks that must not re-enter the SDK). */
    fun post(block: () -> Unit) {
        mainHandler.post(block)
    }

    fun postDelayed(delayMs: Long, block: Runnable) {
        mainHandler.postDelayed(block, delayMs)
    }

    fun cancel(block: Runnable) {
        mainHandler.removeCallbacks(block)
    }
}

/** Shorthand used inside SDK callbacks. */
internal fun onMain(block: () -> Unit) = NextGen.onMain(block)
