package dev.applocker.ui

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.applocker.crypto.CredentialType
import dev.applocker.data.AuthRepository
import dev.applocker.data.AuthResult
import dev.applocker.data.Inspect
import dev.applocker.data.UnlockState
import java.util.concurrent.Executors

/**
 * The lock UI shown as an overlay by the accessibility service (no Activity launch needed,
 * so Android's background-launch limits do not apply).
 * Handles PIN and pattern directly. Password and fingerprint need the keyboard / system prompt,
 * so those hand over to the full LockActivity via [openFull] (launched from a tap, which Android allows).
 */
class LockPanel(
    private val context: Context,
    private val key: String,
    label: String,
    private val repo: AuthRepository,
    private val onUnlocked: () -> Unit,
    private val onHome: () -> Unit,
    private val openFull: () -> Unit
) {
    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val title = TextView(context)
    private val message = TextView(context)
    private val holder = FrameLayout(context)
    private val extra = LinearLayout(context)
    private var input: SecretInput? = null
    private var tick: Runnable? = null
    private var busy = false
    private var closed = false

    val view = ScrollView(context)

    init {
        val col = LinearLayout(context)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER_HORIZONTAL
        col.setPadding(context.dp(24), context.dp(64), context.dp(24), context.dp(24))

        title.text = label
        title.textSize = 20f
        title.gravity = Gravity.CENTER
        title.setTextColor(Color.BLACK)
        message.textSize = 16f
        message.gravity = Gravity.CENTER
        message.setTextColor(Color.BLACK)
        message.minHeight = context.dp(56)
        extra.orientation = LinearLayout.VERTICAL

        val home = Button(context)
        home.text = "Home"
        home.setOnClickListener { onHome() }

        col.addView(title, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(message, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(holder, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(extra, LinearLayout.LayoutParams(MATCH, WRAP))
        col.addView(home, LinearLayout.LayoutParams(MATCH, WRAP))

        view.setBackgroundColor(Color.WHITE) // fully opaque: hides the app underneath
        view.isFillViewport = true
        view.addView(col, FrameLayout.LayoutParams(MATCH, WRAP))
    }

    fun start() {
        io.execute {
            val ins = repo.inspect(key)
            val left = if (ins is Inspect.Ready) repo.lockoutRemainingMs(key) else 0L
            ui.post { show(ins, left) }
        }
    }

    fun close() {
        closed = true
        tick?.let { ui.removeCallbacks(it) }
        ui.removeCallbacksAndMessages(null)
        io.shutdown()
    }

    private fun addExtra(label: String, action: () -> Unit) {
        val b = Button(context)
        b.text = label
        b.setOnClickListener { action() }
        extra.addView(b, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun show(ins: Inspect, leftMs: Long) {
        if (closed) return
        when (ins) {
            is Inspect.NotConfigured -> {
                UnlockState.markUnlocked(key)
                onUnlocked()
            }
            is Inspect.Corrupt -> {
                message.text = "Locker data is unreadable. Open App Locker to reset."
                addExtra("Open App Locker") { openFull() }
            }
            is Inspect.Ready -> {
                if (ins.type == CredentialType.PASSWORD) {
                    message.text = "This app uses a password."
                    addExtra("Enter password") { openFull() }
                } else {
                    val si = SecretInput(context, ins.type, ins.pinLength) { submit(it) }
                    input = si
                    holder.addView(si.view, FrameLayout.LayoutParams(MATCH, WRAP))
                    message.text = if (ins.type == CredentialType.PIN) "Enter PIN" else "Draw pattern"
                }
                if (ins.bioIv != null && ins.bioBlob != null && BioAuth.available(context)) {
                    addExtra("Use fingerprint") { openFull() }
                }
                if (leftMs > 0) startCountdown(leftMs)
            }
        }
    }

    private fun submit(secret: CharArray) {
        if (busy || closed) {
            secret.fill('\u0000')
            return
        }
        busy = true
        input?.setInputEnabled(false)
        message.text = "Checking..."
        io.execute {
            val r = repo.verifyApp(key, secret)
            secret.fill('\u0000')
            ui.post {
                busy = false
                if (!closed) onResult(r)
            }
        }
    }

    private fun onResult(r: AuthResult) {
        when (r) {
            is AuthResult.Success -> {
                UnlockState.markUnlocked(key)
                onUnlocked()
            }
            is AuthResult.Wrong -> {
                message.text = "Wrong. Try again."
                input?.clear()
                input?.setInputEnabled(true)
            }
            is AuthResult.Locked -> startCountdown(r.remainingMs)
            is AuthResult.NotConfigured -> onUnlocked()
            is AuthResult.StoreCorrupt -> {
                message.text = "Locker data is unreadable. Open App Locker to reset."
                addExtra("Open App Locker") { openFull() }
            }
        }
    }

    private fun startCountdown(ms: Long) {
        val end = SystemClock.elapsedRealtime() + ms
        input?.clear()
        input?.setInputEnabled(false)
        tick?.let { ui.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (closed) return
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
}
