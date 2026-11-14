package com.family.tvguard

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.family.tvguard.data.GuardPrefs
import com.family.tvguard.service.GuardService
import com.family.tvguard.service.KeepAliveScheduler
import com.family.tvguard.ui.LockActivity
import com.family.tvguard.util.UsageAccessHelper
import com.family.tvguard.util.UserUnlock

class TvGuardApp : Application() {
    lateinit var prefs: GuardPrefs
        private set

    private var runtimeReceiver: BroadcastReceiver? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        registerRuntimeReceivers()
        if (!UserUnlock.isUnlocked(this)) {
            // LOCKED_BOOT_COMPLETED starts this process before CE storage exists.
            // Touching SharedPreferences here crashes the process and Hisense may not retry.
            Log.i(TAG, "Direct boot: defer GuardService until user unlock")
            KeepAliveScheduler.scheduleFastRetry(this)
            return
        }
        ensurePrefs()
        GuardService.start(this)
    }

    /**
     * @return true when credential-encrypted prefs are safe to use.
     */
    fun ensurePrefs(): Boolean {
        if (::prefs.isInitialized) return true
        if (!UserUnlock.isUnlocked(this)) return false
        return try {
            prefs = GuardPrefs(this)
            val token = prefs.ensureParentToken()
            Log.i(
                TAG,
                "TvGuard ${GuardService.VERSION_NAME} (${GuardService.VERSION_CODE}) started; " +
                    "parentToken=$token port=${GuardPrefs.HTTP_PORT} " +
                    "usageAccess=${UsageAccessHelper.hasUsageAccess(this)}"
            )
            if (!UsageAccessHelper.hasUsageAccess(this)) {
                Log.w(TAG, "使用情况访问未开启：守护仍会启动，前台检测回退启发式。建议在特殊应用权限中打开。")
            }
            writeTokenFile(token)
            true
        } catch (e: Exception) {
            Log.e(TAG, "ensurePrefs failed: ${e.message}", e)
            false
        }
    }

    private fun writeTokenFile(token: String) {
        try {
            val f = getExternalFilesDir(null)
            if (f != null) {
                val out = java.io.File(f, "parent_token.txt")
                out.writeText(
                    "parentToken=$token\n" +
                        "admin=http://<tv-ip>:${GuardPrefs.HTTP_PORT}/admin/\n" +
                        "Authorization: Bearer $token\n" +
                        "version=${GuardService.VERSION_NAME}\n"
                )
                Log.i(TAG, "Wrote token file: ${out.absolutePath}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "token file write failed: ${e.message}")
        }
    }

    /**
     * SCREEN_ON / dreaming cannot be received from the manifest. Once any start
     * path has created the process, these re-arm the guard when the panel wakes.
     */
    private fun registerRuntimeReceivers() {
        if (runtimeReceiver != null) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_USER_UNLOCKED)
            addAction(Intent.ACTION_DREAMING_STOPPED)
            addAction(Intent.ACTION_SHUTDOWN)
            addAction(ACTION_BOOT_IPO)
            addAction(ACTION_MTK_BOOT_IPO)
            addAction(ACTION_MTK_QUICKBOOT)
            addAction(ACTION_SHUTDOWN_IPO)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent?) {
                val action = intent?.action ?: return
                val appCtx = context.applicationContext
                Log.i(TAG, "runtime action=$action")
                if (action == ACTION_SHUTDOWN_IPO ||
                    action == Intent.ACTION_SHUTDOWN ||
                    action == Intent.ACTION_SCREEN_OFF
                ) {
                    // Every standby, including the second. Drop the stale "lock is showing"
                    // flag (IPO can freeze the process without onPause) and plant an RTC alarm.
                    LockActivity.clearResumed()
                    KeepAliveScheduler.armForStandby(appCtx)
                    GuardService.start(appCtx, showLock = false)
                    return
                }
                val showLock = action == Intent.ACTION_SCREEN_ON ||
                    action == Intent.ACTION_USER_PRESENT ||
                    action == Intent.ACTION_USER_UNLOCKED ||
                    action == Intent.ACTION_DREAMING_STOPPED ||
                    action == ACTION_BOOT_IPO ||
                    action == ACTION_MTK_BOOT_IPO ||
                    action == ACTION_MTK_QUICKBOOT
                GuardService.start(appCtx, showLock = showLock)
                // Hisense drops startActivity from the service. Do it here, while
                // this receiver still has the wake broadcast's start exemption.
                if (showLock) KeepAliveScheduler.bringLockToFront(appCtx, force = true)
            }
        }
        runtimeReceiver = receiver
        ContextCompat.registerReceiver(
            this,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    companion object {
        const val TAG = "TvGuard"
        private const val ACTION_BOOT_IPO = "android.intent.action.ACTION_BOOT_IPO"
        private const val ACTION_SHUTDOWN_IPO = "android.intent.action.ACTION_SHUTDOWN_IPO"
        private const val ACTION_MTK_BOOT_IPO = "com.mediatek.intent.action.BOOT_IPO"
        private const val ACTION_MTK_QUICKBOOT = "com.mediatek.intent.action.QUICKBOOT_POWERON"

        lateinit var instance: TvGuardApp
            private set
    }
}
