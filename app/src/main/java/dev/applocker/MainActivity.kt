package dev.applocker

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.applocker.data.AuthRepository
import dev.applocker.data.Inspect
import dev.applocker.data.UnlockState
import dev.applocker.service.AppLockService
import dev.applocker.service.ServiceDiag
import dev.applocker.ui.AppPickerActivity
import dev.applocker.ui.IntruderLogActivity
import dev.applocker.ui.LockActivity
import dev.applocker.ui.MATCH
import dev.applocker.ui.SetCredentialActivity
import dev.applocker.ui.WRAP
import dev.applocker.ui.dp
import java.util.concurrent.Executors

/**
 * The locker's own screen. Protected by the locker credential.
 * Leaving the app (Home, recents, another app) locks it again.
 */
class MainActivity : Activity() {
    private val repo by lazy { AuthRepository(applicationContext) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private var internalNav = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(24), dp(48), dp(24), dp(24))
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        internalNav = false
        root.removeAllViews()
        io.execute {
            val ins = repo.inspect(AuthRepository.LOCKER_KEY)
            val failed = if (ins is Inspect.Ready) repo.intruderLog().size else 0
            runOnUiThread { render(ins, failed) }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!internalNav) UnlockState.lock(AuthRepository.LOCKER_KEY)
    }

    private fun render(ins: Inspect, failedCount: Int) {
        when (ins) {
            is Inspect.Corrupt -> go(lockIntent(AuthRepository.LOCKER_KEY))
            is Inspect.NotConfigured -> {
                text("App Locker", 22f)
                text("No locker credential is set. Set one to protect this app.", 16f)
                button("Set locker credential") {
                    go(setIntent(AuthRepository.LOCKER_KEY, "Locker credential"))
                }
            }
            is Inspect.Ready -> {
                if (!UnlockState.isUnlocked(AuthRepository.LOCKER_KEY)) {
                    go(lockIntent(AuthRepository.LOCKER_KEY))
                } else {
                    renderMenu(ins, failedCount)
                }
            }
        }
    }

    private fun renderMenu(ins: Inspect.Ready, failedCount: Int) {
        text("App Locker", 22f)

        if (AppLockService.isEnabled(this)) {
            text("Locking service: ON", 16f)
            text(
                "Service events seen: " + ServiceDiag.events +
                    "\nLast app: " + ServiceDiag.lastPackage +
                    "\nLast action: " + ServiceDiag.lastAction,
                12f
            )
        } else {
            text("Locking service is OFF. Apps are NOT locked until you turn it on.", 16f)
            button("1. Open app info (Android 13+: menu, Allow restricted settings)") {
                go(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName")
                    )
                )
            }
            button("2. Open Accessibility settings (turn App Locker on)") {
                go(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        button("Choose apps to lock") { go(Intent(this, AppPickerActivity::class.java)) }
        button("Failed attempts: $failedCount") { go(Intent(this, IntruderLogActivity::class.java)) }

        text("Locker credential: " + ins.type.name.lowercase(), 14f)
        button("Change locker credential") {
            go(setIntent(AuthRepository.LOCKER_KEY, "Change locker credential"))
        }
    }

    private fun lockIntent(key: String, label: String? = null) =
        Intent(this, LockActivity::class.java)
            .putExtra(LockActivity.EXTRA_KEY, key)
            .putExtra(LockActivity.EXTRA_LABEL, label)

    private fun setIntent(key: String, title: String) =
        Intent(this, SetCredentialActivity::class.java)
            .putExtra(SetCredentialActivity.EXTRA_KEY, key)
            .putExtra(SetCredentialActivity.EXTRA_TITLE, title)

    private fun go(i: Intent) {
        internalNav = true
        startActivity(i)
    }

    private fun text(s: String, size: Float) {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        root.addView(t, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(16) })
    }

    private fun button(label: String, onClick: () -> Unit) {
        val b = Button(this)
        b.text = label
        b.setOnClickListener { onClick() }
        root.addView(b, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }
}
