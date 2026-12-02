package com.monetization.ikadplugin.consent_sdk

import android.content.Context
import android.util.Log

/**
 * Privacy signals for the mediation networks that do not read them on their own.
 *
 * GDPR / EEA: every bundled network (Meta, Mintegral, Liftoff, Pangle, InMobi, BIGO) reads the
 * UMP / IAB TCF consent itself, so nothing is passed here. Each still has to be added to the
 * GDPR ad partners list in the AdMob UI.
 *
 * US states (CCPA and similar): Mintegral, Liftoff, Pangle and BIGO need the choice passed in
 * code, which [apply] does. The choice comes from the app ([setUsOptOut]) or, by default, from
 * the GPP string UMP writes for US state messages (decoded with the IAB Tech Lab encoder).
 * [apply] runs before initialization (Pangle needs that), again once the SDK is ready (Mintegral
 * wants it after init), and whenever the choice changes (privacy options form, app setter).
 *
 * Every call is guarded: an app that excludes one adapter must not crash.
 */
internal object MediationPrivacy {

    private const val TAG = "IkAdSdk"
    private const val PREFS = "MONETIZATION_PREF"
    private const val KEY_US_OPT_OUT = "us_privacy_opt_out"

    /** Standard IAB key; UMP / CMPs write it, e.g. "1YYN" (3rd char Y = opted out of sale). */
    private const val IAB_US_PRIVACY = "IABUSPrivacy_String"

    /** Stores the app's own "Do not sell or share my personal information" choice. */
    fun setUsOptOut(context: Context, optedOut: Boolean?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (optedOut == null) prefs.remove(KEY_US_OPT_OUT) else prefs.putBoolean(KEY_US_OPT_OUT, optedOut)
        prefs.apply()
    }

    /** GPP keys written by UMP / any IAB CMP (GPP CMP API, "In-App Key Names"). */
    private const val IAB_GPP_STRING = "IABGPP_HDR_GppString"
    private const val IAB_GPP_SID = "IABGPP_GppSID"

    /** GPP US sections: 7 = usnat, 8..27 = individual states. */
    private val US_SECTION_IDS = 7..27

    /** Opt-out getters shared by the GPP US sections (not every section has every field). */
    private val OPT_OUT_GETTERS = listOf("getSaleOptOut", "getSharingOptOut", "getTargetedAdvertisingOptOut")

    /**
     * The user's US opt-out, in order of precedence:
     * 1. the app's explicit choice ([setUsOptOut]);
     * 2. the GPP string (what UMP writes for US state messages);
     * 3. the legacy IAB US Privacy string;
     * 4. false (no opt-out recorded).
     */
    fun isUsOptedOut(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_US_OPT_OUT)) return prefs.getBoolean(KEY_US_OPT_OUT, false)
        // Default SharedPreferences file, where IAB keys live.
        val iab = context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)
        gppOptOut(iab)?.let { return it }
        val usp = try {
            iab.getString(IAB_US_PRIVACY, null)
        } catch (e: Exception) {
            null
        }
        return usp != null && usp.length >= 3 && usp[2].equals('Y', ignoreCase = true)
    }

    /**
     * Decodes the GPP string with the IAB Tech Lab encoder. Returns true when any applicable US
     * section records an opt-out of sale, sharing or targeted advertising (value 1), or a GPC
     * signal; false when US sections exist without an opt-out; null when there is no usable
     * US section.
     */
    private fun gppOptOut(iab: android.content.SharedPreferences): Boolean? {
        return try {
            val gpp = iab.getString(IAB_GPP_STRING, null)?.takeIf { it.isNotBlank() } ?: return null
            val inForce = iab.all[IAB_GPP_SID]?.toString()
                ?.split('_')?.mapNotNull { it.trim().toIntOrNull() }?.toSet()
            val model = com.iab.gpp.encoder.GppModel(gpp)
            var sawUsSection = false
            for (id in US_SECTION_IDS) {
                if (inForce != null && inForce.isNotEmpty() && id !in inForce) continue
                if (!model.hasSection(id)) continue
                val section = model.getSection(id) ?: continue
                sawUsSection = true
                if (sectionOptedOut(section)) return true
            }
            if (sawUsSection) false else null
        } catch (e: Exception) {
            Log.w(TAG, "GPP string could not be decoded", e)
            null
        } catch (e: LinkageError) {
            Log.w(TAG, "GPP encoder unavailable", e)
            null
        }
    }

    private fun sectionOptedOut(section: Any): Boolean {
        val type = section.javaClass
        for (name in OPT_OUT_GETTERS) {
            val value = try {
                type.getMethod(name).invoke(section) as? Int
            } catch (e: NoSuchMethodException) {
                null // this state has no such right
            }
            if (value == 1) return true // 1 = opted out, 2 = did not opt out, 0 = n/a
        }
        val gpc = try {
            type.getMethod("getGpc").invoke(section) as? Boolean
        } catch (e: NoSuchMethodException) {
            null
        }
        return gpc == true
    }

    /** Pushes the current US choice to Mintegral, Liftoff, Pangle and BIGO. */
    fun apply(context: Context) {
        val appContext = context.applicationContext
        val optedOut = isUsOptedOut(appContext)
        val consent = !optedOut

        guarded("Mintegral") {
            com.mbridge.msdk.out.MBridgeSDKFactory.getMBridgeSDK().setDoNotTrackStatus(optedOut)
        }
        guarded("Liftoff") {
            com.vungle.ads.VunglePrivacySettings.setCCPAStatus(consent)
        }
        guarded("Pangle") {
            com.google.ads.mediation.pangle.PangleMediationAdapter.setPAConsent(
                if (consent) com.bytedance.sdk.openadsdk.api.PAGConstant.PAGPAConsentType.PAG_PA_CONSENT_TYPE_CONSENT
                else com.bytedance.sdk.openadsdk.api.PAGConstant.PAGPAConsentType.PAG_PA_CONSENT_TYPE_NO_CONSENT
            )
        }
        guarded("BIGO") {
            sg.bigo.ads.BigoAdSdk.setUserConsent(appContext, sg.bigo.ads.ConsentOptions.CCPA, consent)
        }
        Log.d(TAG, "Mediation US privacy applied: optedOut=$optedOut")
    }

    private inline fun guarded(network: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "$network privacy signal failed", e)
        } catch (e: LinkageError) {
            // Adapter excluded by the host app.
            Log.w(TAG, "$network adapter not present", e)
        }
    }
}
