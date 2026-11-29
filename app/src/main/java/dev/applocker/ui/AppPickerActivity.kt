package dev.applocker.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import dev.applocker.data.AuthRepository
import dev.applocker.data.UnlockState
import java.util.concurrent.Executors

/**
 * Plain list of installed apps. Tap = set/change that app's credential.
 * Long-press a locked app = remove its lock (after unlocking it).
 * Only reachable while the locker itself is unlocked; leaving the app closes this screen and re-locks the locker.
 */
class AppPickerActivity : Activity() {
    private val repo by lazy { AuthRepository(applicationContext) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var list: ListView
    private var apps: List<Pair<String, String>> = emptyList() // package to label
    private var locked: Set<String> = emptySet()
    private var internalNav = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(32), dp(16), dp(8))
        val header = TextView(this)
        header.text = "Tap an app to lock it or change its credential. Long-press a locked app to remove its lock."
        header.textSize = 14f
        root.addView(header, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(12) })
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(MATCH, MATCH))
        setContentView(root)

        list.setOnItemClickListener { _, _, pos, _ ->
            val (pkg, label) = apps[pos]
            go(
                Intent(this, SetCredentialActivity::class.java)
                    .putExtra(SetCredentialActivity.EXTRA_KEY, pkg)
                    .putExtra(SetCredentialActivity.EXTRA_TITLE, "Lock $label")
            )
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val (pkg, label) = apps[pos]
            if (pkg !in locked) {
                toast("$label is not locked")
            } else if (!UnlockState.isUnlocked(pkg)) {
                toast("Unlock $label first, then long-press again")
                go(
                    Intent(this, LockActivity::class.java)
                        .putExtra(LockActivity.EXTRA_KEY, pkg)
                        .putExtra(LockActivity.EXTRA_LABEL, label)
                )
            } else {
                AlertDialog.Builder(this)
                    .setMessage("Remove the lock from $label?")
                    .setPositiveButton("Remove") { _, _ ->
                        io.execute {
                            repo.removeApp(pkg)
                            UnlockState.lock(pkg)
                            runOnUiThread { reload() }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            true
        }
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
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val found = packageManager.queryIntentActivities(launcher, 0)
                .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
                .filter { it.first != packageName }
                .distinctBy { it.first }
                .sortedBy { it.second.lowercase() }
            val lockedNow = repo.lockedPackages()
            runOnUiThread {
                apps = found
                locked = lockedNow
                val rows = found.map { (pkg, label) ->
                    (if (pkg in lockedNow) "[locked] " else "") + label + "\n" + pkg
                }
                list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
            }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }
}
