package com.monetization.ikadplugin.ads

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.view.LayoutInflater
import android.view.WindowManager
import androidx.core.graphics.drawable.toDrawable
import com.monetization.ikadplugin.R

class AdLoadingDialog(private val activity: Activity?) {
    private var alertDialog1: AlertDialog? = null

    fun showAlertDialog() {
        try {
            if (!AdGate.isAlive(activity)) return
            val dialog = alertDialog1 ?: return
            if (!dialog.isShowing) {
                dialog.show()
            }
        } catch (e: Exception) {
            AdGate.logWarn("Ad loading dialog show failed", e)
        }
    }

    /**
     * Dismisses the dialog even when the activity is already finishing: skipping the dismiss
     * in that state is what produced "Activity has leaked window" errors.
     */
    fun dismissAlertDialog() {
        try {
            val dialog = alertDialog1 ?: return
            if (dialog.isShowing && activity?.isDestroyed != true) {
                dialog.dismiss()
            }
        } catch (e: Exception) {
            AdGate.logWarn("Ad loading dialog dismiss failed", e)
        }
    }

    fun setBlackColor() {
        try {
            alertDialog1?.window?.setBackgroundDrawable(Color.BLACK.toDrawable())
        } catch (e: Exception) {
            AdGate.logWarn("Ad loading dialog colour change failed", e)
        }
    }

    init {
        try {
            if (activity != null) {
                val builder = AlertDialog.Builder(activity, R.style.AdLoadingDialog)
                val v1 = LayoutInflater.from(activity).inflate(R.layout.ad_loading_dialog, null)
                builder.setView(v1)
                alertDialog1 = builder.create().apply {
                    setCanceledOnTouchOutside(false)
                    setCancelable(false)
                    window?.setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.MATCH_PARENT
                    )
                }
            }
        } catch (e: Exception) {
            AdGate.logWarn("Ad loading dialog create failed", e)
        }
    }
}
