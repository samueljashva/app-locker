package dev.applocker.service

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.InputMethodManager
import dev.applocker.R
import dev.applocker.data.AuthRepository
import dev.applocker.data.UnlockState
import dev.applocker.ui.LockActivity
import dev.applocker.ui.LockPanel
import dev.applocker.ui.MATCH
import java.util.concurrent.Executors

/**
 * Watches WINDOW_STATE_CHANGED only (which app came to the front). It does NOT read screen
 * content (canRetrieveWindowContent=false) and the app has no internet permission.
 *
 * Flow: a locked app comes to the front -> if it is not currently unlocked (per its relock rule)
 * -> cover it with an opaque lock overlay (accessibility overlay window, no extra permission).
 * If the overlay cannot be added, fall back to opening the lock screen Activity.
 * Unlocking marks the app as in use; leaving it starts the relock clock.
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
    private val main = Handler(Looper.getMainLooper())
    private var current: String? = null
    private var lastLaunchKey: String? = null
    private var lastLaunchAt = 0L
    private var imePackages: Set<String> = emptySet()
    private var imeCheckedAt = 0L

    private var overlayView: View? = null
    private var overlayPanel: LockPanel? = null
    private var overlayKey: String? = null

    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            UnlockState.onScreenOff()
            main.post { hideOverlay() }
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
        UnlockState.listener = { k -> main.post { if (overlayKey == k) hideOverlay() } }
        val repo = AuthRepository(applicationContext)
        io.execute { repo.refreshRules() }
        refreshIme()
        ServiceDiag.lastAction = "service connected"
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

        ServiceDiag.events++
        ServiceDiag.lastPackage = pkg

        val prev = current
        if (prev != null && prev != pkg) UnlockState.markLeft(prev)
        current = pkg

        // Moved to a different app: the overlay for the previous one is no longer needed.
        if (overlayKey != null && overlayKey != pkg) hideOverlay()

        val rule = AuthRepository.rules[pkg]
        if (rule == null) {
            ServiceDiag.lastAction = "not a locked app"
            return
        }
        if (UnlockState.stillUnlocked(pkg, rule)) {
            ServiceDiag.lastAction = "locked app, currently unlocked"
            return
        }
        lockNow(pkg)
    }

    private fun labelOf(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun lockNow(pkg: String) {
        val label = labelOf(pkg)
        if (showOverlay(pkg, label)) {
            ServiceDiag.lastAction = "lock overlay shown"
        } else {
            ServiceDiag.lastAction = "overlay failed, tried lock screen"
            openFullLock(pkg, label)
        }
    }

    // ---- overlay ----

    private fun showOverlay(pkg: String, label: String): Boolean {
        if (overlayKey == pkg) return true
        hideOverlay()
        return try {
            val wm = getSystemService(WindowManager::class.java)
            val themed = ContextThemeWrapper(this, R.style.Theme_AppLocker)
            val panel = LockPanel(
                themed, pkg, label, AuthRepository(applicationContext),
                onUnlocked = { hideOverlay() },
                onHome = {
                    hideOverlay()
                    performGlobalAction(GLOBAL_ACTION_HOME)
                },
                openFull = { openFullLock(pkg, label) }
            )
            val v = panel.view
            v.isFocusableInTouchMode = true
            v.setOnKeyListener { _, code, ev ->
                if (code == KeyEvent.KEYCODE_BACK && ev.action == KeyEvent.ACTION_UP) {
                    hideOverlay()
                    performGlobalAction(GLOBAL_ACTION_HOME)
                    true
                } else false
            }
            val lp = WindowManager.LayoutParams(
                MATCH, MATCH,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_SECURE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.OPAQUE
            )
            wm.addView(v, lp)
            v.requestFocus()
            overlayView = v
            overlayPanel = panel
            overlayKey = pkg
            panel.start()
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun hideOverlay() {
        overlayPanel?.close()
        overlayView?.let {
            try {
                getSystemService(WindowManager::class.java).removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        overlayPanel = null
        overlayKey = null
    }

    /** Full lock screen Activity: used for password / fingerprint, and as a fallback. */
    private fun openFullLock(pkg: String, label: String) {
        val now = SystemClock.elapsedRealtime()
        if (pkg == lastLaunchKey && now - lastLaunchAt < 1500) return
        lastLaunchKey = pkg
        lastLaunchAt = now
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
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        UnlockState.listener = null
        hideOverlay()
        try { unregisterReceiver(screenOff) } catch (_: Exception) { }
        io.shutdown()
        super.onDestroy()
    }
}
