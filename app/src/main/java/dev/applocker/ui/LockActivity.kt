package dev.applocker.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.applocker.crypto.BiometricKeys
import dev.applocker.crypto.CredentialType
import dev.applocker.data.AuthRepository
import dev.applocker.data.AuthResult
import dev.applocker.data.Inspect
import dev.applocker.data.UnlockState
import java.util.concurrent.Executors

/**
 * Full-screen credential prompt for one key (an app package, or the locker itself).
 * Back goes to the Home screen, never back into the protected app.
 * Corrupt/unreadable data fails CLOSED: reset is only offered behind the phone's own screen lock.
 * An active lockout is shown immediately when the screen opens.
 * Fingerprint (locked apps only, never the locker itself) is tried automatically unless a lockout runs.
 * Leaving this screen without unlocking also re-locks the locker's own screens.
 */
class LockActivity : Activity() {
    companion object {
        const val EXTRA_KEY = "key"
        const val EXTRA_LABEL = "label"
        private const val REQ_RESET = 7
    }

    private val repo by lazy { AuthRepository(applicationContext) }
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private lateinit var key: String
    private lateinit var titleView: TextView
    private lateinit var message: TextView
    private lateinit var holder: FrameLayout
    private lateinit var bioHolder: FrameLayout
    private var input: SecretInput? = null
    private var tick: Runnable? = null
    private var bioCancel: CancellationSignal? = null
    private var busy = false
    private var finishedOk = false
    private var awaitingKeyguard = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.gravity = Gravity.CENTER_HORIZONTAL
        root.setPadding(dp(24), dp(48), dp(24), dp(24))

        titleView = TextView(this)
        titleView.textSize = 20f
        titleView.gravity = Gravity.CENTER
        message = TextView(this)
        message.textSize = 16f
        message.gravity = Gravity.CENTER
        message.minHeight = dp(56)
        holder = FrameLayout(this)
        bioHolder = FrameLayout(this)

        root.addView(titleView, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(message, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(holder, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(bioHolder, LinearLayout.LayoutParams(MATCH, WRAP))
        setContentView(root)
        bind()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        bind()
    }

    private fun bind() {
        val k = intent.getStringExtra(EXTRA_KEY)
        if (k == null) {
            finish()
            return
        }
        key = k
        finishedOk = false
        busy = false
        tick?.let { ui.removeCallbacks(it) }
        bioCancel?.cancel()
        titleView.text = intent.getStringExtra(EXTRA_LABEL)
            ?: if (k == AuthRepository.LOCKER_KEY) "App Locker" else k
        message.text = ""
        holder.removeAllViews()
        bioHolder.removeAllViews()
        input = null
        io.execute {
            val ins = repo.inspect(k)
            val left = if (ins is Inspect.Ready) repo.lockoutRemainingMs(k) else 0L
            runOnUiThread { onInspect(ins, left) }
        }
    }

    private fun onInspect(ins: Inspect, lockoutLeftMs: Long) {
        when (ins) {
            is Inspect.NotConfigured -> {
                // Nothing to protect for this key.
                UnlockState.markUnlocked(key)
                finishedOk = true
                finish()
            }
            is Inspect.Corrupt -> showCorrupt()
            is Inspect.Ready -> {
                showInput(ins.type, ins.pinLength)
                setupFingerprint(ins, lockoutLeftMs)
                if (lockoutLeftMs > 0) startCountdown(lockoutLeftMs)
            }
        }
    }

    private fun showInput(type: CredentialType, pinLength: Int) {
        holder.removeAllViews()
        val si = SecretInput(this, type, pinLength) { submit(it) }
        input = si
        holder.addView(si.view, FrameLayout.LayoutParams(MATCH, WRAP))
        message.text = when (type) {
            CredentialType.PIN -> "Enter PIN"
            CredentialType.PASSWORD -> "Enter password"
            CredentialType.PATTERN -> "Draw pattern"
        }
    }

    // ---- fingerprint (locked apps only) ----

    private fun setupFingerprint(ins: Inspect.Ready, lockoutLeftMs: Long) {
        if (key == AuthRepository.LOCKER_KEY) return
        if (ins.bioIv == null || ins.bioBlob == null) return
        if (!BioAuth.available(this)) return
        val b = Button(this)
        b.text = "Use fingerprint"
        b.setOnClickListener { startFingerprint(ins) }
        bioHolder.addView(b, FrameLayout.LayoutParams(MATCH, WRAP))
        if (lockoutLeftMs <= 0) startFingerprint(ins)
    }

    private fun startFingerprint(ins: Inspect.Ready) {
        val iv = ins.bioIv ?: return
        val blob = ins.bioBlob ?: return
        val cipher = try {
            BiometricKeys.decryptCipher(key, iv)
        } catch (e: Exception) {
            bioHolder.removeAllViews()
            if (e is KeyPermanentlyInvalidatedException) {
                val k = key
                io.execute { repo.disableBio(k) }
                message.text = "Fingerprints changed. Use your credential, then enable fingerprint again."
            } else {
                message.text = "Fingerprint unavailable. Use your credential."
            }
            return
        }
        bioCancel?.cancel()
        bioCancel = BioAuth.prompt(
            this, cipher, "Unlock", "Use credential",
            onSuccess = { c ->
                try {
                    c.doFinal(blob) // succeeds only if the hardware accepted a real fingerprint
                    UnlockState.markUnlocked(key)
                    finishedOk = true
                    finish()
                } catch (e: Exception) {
                    message.text = "Fingerprint failed. Use your credential."
                }
            },
            onError = { _, _ -> /* cancelled or too many tries: stay on credential entry */ }
        )
    }

    // ---- credential check ----

    private fun submit(secret: CharArray) {
        if (busy) {
            secret.fill('\u0000')
            return
        }
        busy = true
        input?.setInputEnabled(false)
        message.text = "Checking..."
        io.execute {
            val r = repo.verifyApp(key, secret)
            secret.fill('\u0000')
            runOnUiThread {
                busy = false
                onResult(r)
            }
        }
    }

    private fun onResult(r: AuthResult) {
        when (r) {
            is AuthResult.Success -> {
                UnlockState.markUnlocked(key)
                finishedOk = true
                finish()
            }
            is AuthResult.Wrong -> {
                message.text = "Wrong. Try again."
                input?.clear()
                input?.setInputEnabled(true)
            }
            is AuthResult.Locked -> startCountdown(r.remainingMs)
            is AuthResult.NotConfigured -> {
                finishedOk = true
                finish()
            }
            is AuthResult.StoreCorrupt -> showCorrupt()
        }
    }

    private fun startCountdown(ms: Long) {
        val end = SystemClock.elapsedRealtime() + ms
        input?.clear()
        input?.setInputEnabled(false)
        tick?.let { ui.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                val left = end - SystemClock.elapsedRealtime()
                if (left <= 0) {
                    message.text = "Try again"
                    input?.setInputEnabled(true)
                } else {
                    message.text = "Too many attempts. Try again in " + format(left)
                    ui.postDelayed(this, 500)
                }
            }
        }
        tick = r
        r.run()
    }

    private fun format(ms: Long): String {
        val s = (ms + 999) / 1000
        return if (s >= 60) "${s / 60} min ${s % 60} s" else "$s s"
    }

    // ---- corrupt data: fail closed ----

    private fun showCorrupt() {
        input = null
        holder.removeAllViews()
        bioHolder.removeAllViews()
        message.text = "Locker data is unreadable. Protected apps stay locked."
        val b = Button(this)
        b.text = "Reset locker"
        b.setOnClickListener { requestReset() }
        holder.addView(b, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    private fun requestReset() {
        val km = getSystemService(KEYGUARD_SERVICE) as KeyguardManager
        val intent = if (km.isDeviceSecure) {
            km.createConfirmDeviceCredentialIntent("Reset App Locker", "Confirm to erase all locks")
        } else null
        if (intent == null) {
            message.text = "Set a phone screen lock to reset, or clear this app's data in system settings."
            return
        }
        awaitingKeyguard = true
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQ_RESET)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        awaitingKeyguard = false
        if (requestCode == REQ_RESET && resultCode == RESULT_OK) {
            io.execute {
                repo.resetAll()
                runOnUiThread {
                    UnlockState.lockAll()
                    finishedOk = true
                    finish()
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        goHome()
    }

    private fun goHome() {
        // Leaving without unlocking: the locker's own screens lock again too.
        UnlockState.lock(AuthRepository.LOCKER_KEY)
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(home)
        finish()
    }

    override fun onStop() {
        super.onStop()
        if (!finishedOk && !awaitingKeyguard && !isChangingConfigurations && !isFinishing) {
            UnlockState.lock(AuthRepository.LOCKER_KEY)
            finish()
        }
    }

    override fun onDestroy() {
        bioCancel?.cancel()
        ui.removeCallbacksAndMessages(null)
        io.shutdown()
        super.onDestroy()
    }
}
