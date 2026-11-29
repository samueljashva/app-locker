package dev.applocker.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.applocker.crypto.CredentialPolicy
import dev.applocker.crypto.CredentialType
import dev.applocker.data.AuthRepository
import dev.applocker.data.Inspect
import dev.applocker.data.RelockPolicy
import dev.applocker.data.UnlockState
import java.util.concurrent.Executors

/**
 * Choose a type, enter the secret twice, save.
 * Replacing an existing credential requires unlocking it first (else we send you to the lock screen).
 * Setting an app's credential also requires the locker itself to be unlocked.
 * Leaving the app from this screen closes it and re-locks the locker.
 * A newly locked app starts LOCKED (it asks for the credential the first time you open it).
 */
class SetCredentialActivity : Activity() {
    companion object {
        const val EXTRA_KEY = "key"
        const val EXTRA_TITLE = "title"
    }

    private val repo by lazy { AuthRepository(applicationContext) }
    private val io = Executors.newSingleThreadExecutor()

    private lateinit var key: String
    private lateinit var root: LinearLayout
    private lateinit var message: TextView
    private var type: CredentialType? = null
    private var first: CharArray? = null
    private var input: SecretInput? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val k = intent.getStringExtra(EXTRA_KEY)
        if (k == null) {
            finish()
            return
        }
        if (k != AuthRepository.LOCKER_KEY && !UnlockState.isUnlocked(AuthRepository.LOCKER_KEY)) {
            finish() // locker is locked: the main screen will ask for its credential
            return
        }
        key = k
        root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(24), dp(48), dp(24), dp(24))
        setContentView(ScrollView(this).apply { addView(root) })

        io.execute {
            val ins = repo.inspect(k)
            runOnUiThread {
                when {
                    ins is Inspect.Corrupt -> finish()
                    ins is Inspect.Ready && !UnlockState.isUnlocked(k) -> {
                        startActivity(
                            Intent(this, LockActivity::class.java).putExtra(LockActivity.EXTRA_KEY, k)
                        )
                        finish()
                    }
                    else -> showTypeChoice()
                }
            }
        }
    }

    private fun addText(s: String, size: Float) {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        root.addView(t, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
    }

    private fun label(t: CredentialType) = when (t) {
        CredentialType.PIN -> "PIN"
        CredentialType.PASSWORD -> "password"
        CredentialType.PATTERN -> "pattern"
    }

    private fun showTypeChoice() {
        first = null
        type = null
        root.removeAllViews()
        addText(intent.getStringExtra(EXTRA_TITLE) ?: "Set credential", 20f)
        addText("Choose a type. Minimums: PIN 6 digits, password 8 characters, pattern 6 dots.", 14f)
        for (t in CredentialType.values()) {
            val b = Button(this)
            b.text = label(t)
            b.setOnClickListener { choose(t) }
            root.addView(b, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun choose(t: CredentialType) {
        type = t
        first = null
        showEntry("Enter new " + label(t))
    }

    private fun showEntry(prompt: String) {
        val t = type ?: return
        root.removeAllViews()
        addText(prompt, 18f)
        message = TextView(this)
        root.addView(message, LinearLayout.LayoutParams(MATCH, WRAP))
        val si = SecretInput(this, t) { onSecret(it) }
        input = si
        root.addView(si.view, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun onSecret(secret: CharArray) {
        val t = type ?: return
        if (busy) {
            secret.fill('\u0000')
            return
        }
        val f = first
        if (f == null) {
            val err = CredentialPolicy.validate(t, secret)
            if (err != null) {
                message.text = err
                secret.fill('\u0000')
                input?.clear()
                return
            }
            first = secret
            showEntry("Repeat to confirm")
            return
        }
        if (!f.contentEquals(secret)) {
            f.fill('\u0000')
            secret.fill('\u0000')
            first = null
            showEntry("Did not match. Enter new " + label(t))
            return
        }
        busy = true
        input?.setInputEnabled(false)
        message.text = "Saving..."
        io.execute {
            val err = repo.enroll(key, t, secret, RelockPolicy.IMMEDIATE)
            f.fill('\u0000')
            secret.fill('\u0000')
            runOnUiThread {
                busy = false
                first = null
                if (err == null) {
                    // Only the locker and the test credential count as "just unlocked".
                    // Real apps start locked: the first open asks for the credential.
                    if (key.startsWith("@")) UnlockState.markUnlocked(key)
                    finish()
                } else {
                    showEntry(err)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Leaving the app from here (Home, recents) re-locks the locker and closes this screen.
        if (!isFinishing && !isChangingConfigurations) {
            UnlockState.lock(AuthRepository.LOCKER_KEY)
            finish()
        }
    }

    override fun onDestroy() {
        first?.fill('\u0000')
        io.shutdown()
        super.onDestroy()
    }
}
