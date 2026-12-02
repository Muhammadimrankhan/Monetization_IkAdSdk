package com.monetization.admob.qa

import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** QA event log shown on the QA screens and printed to logcat with tag "IkQA". */
object QaLog {
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val lines = ArrayDeque<String>()
    private val listeners = mutableListOf<(String) -> Unit>()

    fun log(message: String) {
        val line = "${time.format(Date())}  $message"
        Log.i("IkQA", message)
        lines.addFirst(line)
        while (lines.size > 40) lines.removeLast()
        val text = text()
        listeners.toList().forEach { it(text) }
    }

    fun text(): String = lines.joinToString("\n")

    fun addListener(listener: (String) -> Unit) {
        listeners += listener
        listener(text())
    }

    fun removeListener(listener: (String) -> Unit) {
        listeners -= listener
    }
}

/** Google's public test ad units (never real ads, safe to click on a test device). */
object QaTestIds {
    const val INTERSTITIAL = "ca-app-pub-3940256099942544/1033173712"
    const val REWARDED_INTERSTITIAL = "ca-app-pub-3940256099942544/5354046379"
    const val NATIVE = "ca-app-pub-3940256099942544/2247696110"
    const val BANNER = "ca-app-pub-3940256099942544/9214589741"
    const val COLLAPSIBLE_BANNER = "ca-app-pub-3940256099942544/2014213617"
    const val APP_OPEN = "ca-app-pub-3940256099942544/9257395921"
}
