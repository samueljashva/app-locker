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
import android.widget.Toast
import dev.applocker.crypto.BiometricKeys
import dev.applocker.data.AuthRepository
import dev.applocker.data.Inspect
import dev.applocker.data.UnlockState
import dev.applocker.service.AppLockService
import dev.applocker.service.ServiceDiag
import dev.applocker.ui.AppPickerActivity
import dev.applocker.ui.BioAuth
import dev.applocker.ui.LockActivity
import dev.applocker.ui.MATCH
import dev.applocker.ui.SetCredentialActivity
import dev.applocker.ui.WRAP
import dev.applocker.ui.dp
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * The locker's own screen. Protected by the locker credential.
 * Plain temporary layout; the proper settings screen comes in Step 4.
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
            runOnUiThread { render(ins) }
        }
    }

    override fun onStop() {
        super.onStop()
        // Leaving the app (Home, recents, another app) re-locks the locker.
        if (!internalNav) UnlockState.lock(AuthRepository.LOCKER_KEY)
    }

    private fun render(ins: Inspect) {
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
                    renderMenu(ins)
                }
            }
        }
    }

    private fun renderMenu(ins: Inspect.Ready) {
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
        text("Locker credential: " + ins.type.name.lowercase(), 14f)
        button("Change locker credential") {
            go(setIntent(AuthRepository.LOCKER_KEY, "Change locker credential"))
        }

        text("Tests", 18f)
        button("Set test credential") { go(setIntent(AuthRepository.TEST_KEY, "Test credential")) }
        button("Open test lock screen") { go(lockIntent(AuthRepository.TEST_KEY, "Test app")) }
        if (BioAuth.available(this)) {
            button("Enable fingerprint for test app") { enableFingerprint(AuthRepository.TEST_KEY) }
            button("Disable fingerprint for test app") { disableFingerprint(AuthRepository.TEST_KEY) }
        } else {
            text("Fingerprint unavailable (needs Android 9+ and a strong fingerprint enrolled).", 14f)
        }
    }

    // ---- fingerprint setup (per locked app, never for the locker itself) ----

    private fun enableFingerprint(key: String) {
        io.execute {
            val ins = repo.inspect(key)
            runOnUiThread {
                if (ins !is Inspect.Ready) {
                    toast("Set the test credential first")
                    return@runOnUiThread
                }
                if (!UnlockState.isUnlocked(key)) {
                    toast("Unlock the test app first, then tap again")
                    go(lockIntent(key, "Test app"))
                    return@runOnUiThread
                }
                startEnable(key)
            }
        }
    }

    private fun startEnable(key: String) {
        val cipher = try {
            BiometricKeys.encryptCipher(key)
        } catch (e: Exception) {
            toast("Fingerprint unavailable")
            return
        }
        BioAuth.prompt(
            this, cipher, "Enable fingerprint", "Cancel",
            onSuccess = { c ->
                try {
                    val iv = c.iv
                    val token = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    val blob = c.doFinal(token)
                    token.fill(0)
                    io.execute {
                        val ok = repo.enableBio(key, iv, blob)
                        runOnUiThread { toast(if (ok) "Fingerprint enabled" else "Could not save") }
                    }
                } catch (e: Exception) {
                    toast("Fingerprint not enabled")
                }
            },
            onError = { _, _ -> toast("Fingerprint not enabled") }
        )
    }

    private fun disableFingerprint(key: String) {
        io.execute {
            repo.disableBio(key)
            runOnUiThread { toast("Fingerprint disabled") }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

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
}
