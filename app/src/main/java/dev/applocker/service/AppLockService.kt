package dev.applocker.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import dev.applocker.data.AuthRepository
import dev.applocker.data.UnlockState
import dev.applocker.ui.LockActivity
import java.util.concurrent.Executors

/**
 * Watches WINDOW_STATE_CHANGED only (which app came to the front). It does NOT read screen
 * content (canRetrieveWindowContent=false) and the app has no internet permission.
 *
 * Flow: a locked app comes to the front -> if it is not currently unlocked (per its relock rule)
 * -> open the lock screen on top. Unlocking marks it as in use; leaving it starts the relock clock.
 */
class AppLockService : AccessibilityService() {
    companion object {
        /** True if the user has switched this service on in Accessibility settings. */
        fun isEnabled(ctx: Context): Boolean {
            val enabled = Settings.Secure.getString(
                ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val me = ComponentName(ctx, AppLockService::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }

    private val io = Executors.newSingleThreadExecutor()
    private var current: String? = null
    private var lastLaunchKey: String? = null
    private var lastLaunchAt = 0L
    private var imePackages: Set<String> = emptySet()
    private var imeCheckedAt = 0L

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            UnlockState.onScreenOff()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenOff, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenOff, filter)
        }
        val repo = AuthRepository(applicationContext)
        io.execute { repo.refreshRules() }
        refreshIme()
    }

    private fun refreshIme() {
        try {
            val imm = getSystemService(InputMethodManager::class.java)
            imePackages = imm.enabledInputMethodList.map { it.packageName }.toSet()
        } catch (_: Exception) {
        }
        imeCheckedAt = SystemClock.elapsedRealtime()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return

        // Our own screens, the system UI (shade, status bar) and keyboards are not "apps" here.
        if (pkg == packageName || pkg == "com.android.systemui") return
        if (SystemClock.elapsedRealtime() - imeCheckedAt > 60_000) refreshIme()
        if (pkg in imePackages) return

        val prev = current
        if (prev != null && prev != pkg) UnlockState.markLeft(prev)
        current = pkg

        val rule = AuthRepository.rules[pkg] ?: return
        if (!UnlockState.stillUnlocked(pkg, rule)) launchLock(pkg)
    }

    private fun launchLock(pkg: String) {
        val now = SystemClock.elapsedRealtime()
        if (pkg == lastLaunchKey && now - lastLaunchAt < 1500) return
        lastLaunchKey = pkg
        lastLaunchAt = now
        val label = try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) {
            pkg
        }
        val i = Intent(this, LockActivity::class.java)
            .putExtra(LockActivity.EXTRA_KEY, pkg)
            .putExtra(LockActivity.EXTRA_LABEL, label)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        try {
            startActivity(i)
        } catch (_: Exception) {
            // Blocked by the OS: handled by the overlay fallback if testing shows it is needed.
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        try { unregisterReceiver(screenOff) } catch (_: Exception) { }
        io.shutdown()
        super.onDestroy()
    }
}
