package dev.applocker.ui

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.applocker.data.AuthRepository
import dev.applocker.data.UnlockState
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.Executors

/**
 * Local-only list of failed credential attempts (time + app), newest first. Nothing leaves the phone.
 * Only reachable while the locker is unlocked; leaving the app closes this screen and re-locks the locker.
 */
class IntruderLogActivity : Activity() {
    private val repo by lazy { AuthRepository(applicationContext) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var root: LinearLayout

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
        if (!UnlockState.isUnlocked(AuthRepository.LOCKER_KEY)) {
            finish() // the main screen will ask for the locker credential again
            return
        }
        reload()
    }

    override fun onStop() {
        super.onStop()
        UnlockState.lock(AuthRepository.LOCKER_KEY)
        if (!isFinishing) finish()
    }

    private fun nameOf(key: String): String = when (key) {
        AuthRepository.LOCKER_KEY -> "App Locker"
        AuthRepository.TEST_KEY -> "Test app"
        else -> try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(key, 0)).toString()
        } catch (e: Exception) {
            key
        }
    }

    private fun reload() {
        io.execute {
            val entries = repo.intruderLog().reversed()
            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            val lines = entries.map { fmt.format(Date(it.at)) + "   " + nameOf(it.key) }
            runOnUiThread { render(lines) }
        }
    }

    private fun render(lines: List<String>) {
        root.removeAllViews()
        text("Failed attempts", 22f)
        if (lines.isEmpty()) {
            text("None recorded.", 16f)
            return
        }
        text("Newest first. Stored encrypted on this phone only (last 50).", 13f)
        for (l in lines) text(l, 15f)
        val b = Button(this)
        b.text = "Clear log"
        b.setOnClickListener {
            io.execute {
                repo.clearLog()
                runOnUiThread { reload() }
            }
        }
        root.addView(b, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(16) })
    }

    private fun text(s: String, size: Float) {
        val t = TextView(this)
        t.text = s
        t.textSize = size
        root.addView(t, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(10) })
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }
}
