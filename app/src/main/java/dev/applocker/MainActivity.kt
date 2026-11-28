package dev.applocker

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.applocker.data.AuthRepository
import dev.applocker.data.Inspect
import dev.applocker.data.UnlockState
import dev.applocker.ui.LockActivity
import dev.applocker.ui.MATCH
import dev.applocker.ui.SetCredentialActivity
import dev.applocker.ui.WRAP
import dev.applocker.ui.dp
import java.util.concurrent.Executors

/**
 * The locker's own screen. Protected by the locker credential.
 * Step 2 shows test buttons only; the app list and real locking arrive in Steps 3 and 4.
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
                    text("App Locker", 22f)
                    text("Locker credential: " + ins.type.name.lowercase(), 16f)
                    button("Change locker credential") {
                        go(setIntent(AuthRepository.LOCKER_KEY, "Change locker credential"))
                    }
                    button("Set test credential") {
                        go(setIntent(AuthRepository.TEST_KEY, "Test credential"))
                    }
                    button("Open test lock screen") {
                        go(lockIntent(AuthRepository.TEST_KEY, "Test app"))
                    }
                    text("Step 2 test screens only. The app list and real locking come in Steps 3 and 4.", 14f)
                }
            }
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
}
