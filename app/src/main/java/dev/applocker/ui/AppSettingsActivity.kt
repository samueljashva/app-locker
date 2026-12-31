package dev.applocker.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.applocker.crypto.BiometricKeys
import dev.applocker.data.AuthRepository
import dev.applocker.data.Inspect
import dev.applocker.data.RelockPolicy
import dev.applocker.data.UnlockState
import java.security.SecureRandom
import java.util.concurrent.Executors

/**
 * Settings for ONE locked app: when it relocks, fingerprint, change credential, remove lock.
 * You must unlock that app's own credential first. Only reachable while the locker is unlocked;
 * leaving the app closes this screen and re-locks the locker.
 */
class AppSettingsActivity : Activity() {
    companion object {
        const val EXTRA_KEY = "key"
        const val EXTRA_LABEL = "label"
    }

    private val repo by lazy { AuthRepository(applicationContext) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout
    private lateinit var key: String
    private lateinit var label: String
    private var internalNav = false

    private val choices = listOf(
        Triple("Lock as soon as I leave the app", RelockPolicy.IMMEDIATE, 0),
        Triple("Lock 1 minute after I leave", RelockPolicy.AFTER_MINUTES, 1),
        Triple("Lock 5 minutes after I leave", RelockPolicy.AFTER_MINUTES, 5),
        Triple("Lock 15 minutes after I leave", RelockPolicy.AFTER_MINUTES, 15),
        Triple("Lock when the screen turns off", RelockPolicy.SCREEN_OFF, 0)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val k = intent.getStringExtra(EXTRA_KEY)
        if (k == null) {
            finish()
            return
        }
        key = k
        label = intent.getStringExtra(EXTRA_LABEL) ?: k
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(24), dp(48), dp(24), dp(24))
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        internalNav = false
        if (!UnlockState.isUnlocked(AuthRepository.LOCKER_KEY)) {
            finish() // the main screen will ask for the locker credential again
            return
        }
        reload()
    }

    override fun onStop() {
        super.onStop()
        if (!internalNav) {
            UnlockState.lock(AuthRepository.LOCKER_KEY)
            if (!isFinishing) finish()
        }
    }

    private fun go(i: Intent) {
        internalNav = true
        startActivity(i)
    }

    private fun reload() {
        io.execute {
            val ins = repo.inspect(key)
            runOnUiThread { render(ins) }
        }
    }

    private fun render(ins: Inspect) {
        root.removeAllViews()
        if (ins !is Inspect.Ready) {
            finish()
            return
        }
        if (!UnlockState.isUnlocked(key)) {
            // Prove this app's own credential before showing its settings.
            go(
                Intent(this, LockActivity::class.java)
                    .putExtra(LockActivity.EXTRA_KEY, key)
                    .putExtra(LockActivity.EXTRA_LABEL, label)
            )
            return
        }

        text(label, 22f)
        text("When should this app lock again?", 16f)
        for ((name, policy, mins) in choices) {
            val current = ins.relock == policy &&
                (policy != RelockPolicy.AFTER_MINUTES || ins.relockMinutes == mins)
            button((if (current) "\u2713 " else "") + name) {
                io.execute {
                    repo.setRelock(key, policy, mins)
                    runOnUiThread { reload() }
                }
            }
        }

        if (BioAuth.available(this)) {
            text("Fingerprint", 16f)
            if (ins.bioIv != null) {
                button("Turn fingerprint off") {
                    io.execute {
                        repo.disableBio(key)
                        runOnUiThread { toast("Fingerprint off"); reload() }
                    }
                }
            } else {
                button("Turn fingerprint on") { startEnableFingerprint() }
            }
        }

        text("Credential", 16f)
        button("Change credential") {
            go(
                Intent(this, SetCredentialActivity::class.java)
                    .putExtra(SetCredentialActivity.EXTRA_KEY, key)
                    .putExtra(SetCredentialActivity.EXTRA_TITLE, "Change credential for $label")
            )
        }
        button("Remove lock from this app") {
            AlertDialog.Builder(this)
                .setMessage("Remove the lock from $label?")
                .setPositiveButton("Remove") { _, _ ->
                    io.execute {
                        repo.removeApp(key)
                        UnlockState.lock(key)
                        runOnUiThread { finish() }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun startEnableFingerprint() {
        val cipher = try {
            BiometricKeys.encryptCipher(key)
        } catch (e: Exception) {
            toast("Fingerprint unavailable")
            return
        }
        BioAuth.prompt(
            this, cipher, "Turn on fingerprint", "Cancel",
            onSuccess = { c ->
                try {
                    val iv = c.iv
                    val token = ByteArray(32).also { SecureRandom().nextBytes(it) }
                    val blob = c.doFinal(token)
                    token.fill(0)
                    io.execute {
                        val ok = repo.enableBio(key, iv, blob)
                        runOnUiThread {
                            toast(if (ok) "Fingerprint on" else "Could not save")
                            reload()
                        }
                    }
                } catch (e: Exception) {
                    toast("Fingerprint not turned on")
                }
            },
            onError = { _, _ -> toast("Fingerprint not turned on") }
        )
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun text(s: String, size: Float) {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        root.addView(t, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8); bottomMargin = dp(8) })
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
