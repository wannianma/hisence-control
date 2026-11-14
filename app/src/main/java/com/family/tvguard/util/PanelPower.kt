package com.family.tvguard.util

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.view.Display

/**
 * Hisense often reports the panel as on via [Display.getState] a moment before
 * [PowerManager.isInteractive] flips, or the other way around. Either signal
 * means the child can see the screen, so the lock must come up.
 * Both false means standby: do not start [com.family.tvguard.ui.LockActivity],
 * because that activity turns the panel on.
 */
object PanelPower {
    fun isOn(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isInteractive) return true
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            dm.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_ON
        } catch (_: Exception) {
            false
        }
    }
}
