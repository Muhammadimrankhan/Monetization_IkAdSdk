package com.monetization.admob.qa

import com.monetization.ikadplugin.ads.FirebaseValue

/** Simulates the Firebase native preload values for QA: INSTANT -> MANUAL -> NEXT-GEN. */
object QaNativeMode {

    val label: String
        get() = when {
            FirebaseValue.NEXTGEN_NATIVE_PRE_LOAD_ENABLE -> "NEXT-GEN"
            FirebaseValue.NATIVE_PRE_LOAD_ENABLE -> "MANUAL"
            else -> "INSTANT"
        }

    /** Moves to the next mode. Banners follow the Next-Gen mode only. */
    fun cycle(): String {
        val next = when (label) {
            "INSTANT" -> "MANUAL"
            "MANUAL" -> "NEXT-GEN"
            else -> "INSTANT"
        }
        FirebaseValue.NATIVE_PRE_LOAD_ENABLE = next == "MANUAL"
        FirebaseValue.NEXTGEN_NATIVE_PRE_LOAD_ENABLE = next == "NEXT-GEN"
        FirebaseValue.BANNER_PRE_LOAD_ENABLE = next == "NEXT-GEN"
        QaLog.log("native mode=$next (banner preload=${next == "NEXT-GEN"})")
        return next
    }
}
