package dev.applocker.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import dev.applocker.data.AuthRepository
import dev.applocker.data.UnlockState
import java.util.concurrent.Executors

/**
 * Plain list of installed apps with their icons. Tap = set/change that app's credential.
 * Long-press a locked app = remove its lock (after unlocking it).
 * Only reachable while the locker itself is unlocked; leaving the app closes this screen and re-locks the locker.
 */
class AppPickerActivity : Activity() {
    private class AppItem(val pkg: String, val label: String, val icon: Drawable?)

    private val repo by lazy { AuthRepository(applicationContext) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var list: ListView
    private var apps: List<AppItem> = emptyList()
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
            val a = apps[pos]
            go(
                Intent(this, SetCredentialActivity::class.java)
                    .putExtra(SetCredentialActivity.EXTRA_KEY, a.pkg)
                    .putExtra(SetCredentialActivity.EXTRA_TITLE, "Lock " + a.label)
            )
        }
        list.setOnItemLongClickListener { _, _, pos, _ ->
            val a = apps[pos]
            if (a.pkg !in locked) {
                toast(a.label + " is not locked")
            } else if (!UnlockState.isUnlocked(a.pkg)) {
                toast("Unlock " + a.label + " first, then long-press again")
                go(
                    Intent(this, LockActivity::class.java)
                        .putExtra(LockActivity.EXTRA_KEY, a.pkg)
                        .putExtra(LockActivity.EXTRA_LABEL, a.label)
                )
            } else {
                AlertDialog.Builder(this)
                    .setMessage("Remove the lock from " + a.label + "?")
                    .setPositiveButton("Remove") { _, _ ->
                        io.execute {
                            repo.removeApp(a.pkg)
                            UnlockState.lock(a.pkg)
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
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .map {
                    AppItem(
                        it.activityInfo.packageName,
                        it.loadLabel(packageManager).toString(),
                        try { it.loadIcon(packageManager) } catch (e: Exception) { null }
                    )
                }
                .sortedBy { it.label.lowercase() }
            val lockedNow = repo.lockedPackages()
            runOnUiThread {
                apps = found
                locked = lockedNow
                list.adapter = Rows(found)
            }
        }
    }

    private fun buildRow(): LinearLayout {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(dp(8), dp(10), dp(8), dp(10))

        val icon = ImageView(this)
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        row.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(16) })

        val texts = LinearLayout(this)
        texts.orientation = LinearLayout.VERTICAL
        val name = TextView(this)
        name.textSize = 16f
        name.setTextColor(Color.BLACK)
        val pkg = TextView(this)
        pkg.textSize = 11f
        pkg.setTextColor(Color.GRAY)
        texts.addView(name, LinearLayout.LayoutParams(WRAP, WRAP))
        texts.addView(pkg, LinearLayout.LayoutParams(WRAP, WRAP))
        row.addView(texts, LinearLayout.LayoutParams(0, WRAP, 1f))

        val state = TextView(this)
        state.textSize = 12f
        state.setTypeface(null, Typeface.BOLD)
        state.setTextColor(Color.BLACK)
        row.addView(state, LinearLayout.LayoutParams(WRAP, WRAP))
        return row
    }

    private inner class Rows(items: List<AppItem>) :
        ArrayAdapter<AppItem>(this@AppPickerActivity, 0, items) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: buildRow()
            val item = getItem(position)!!
            (row.getChildAt(0) as ImageView).setImageDrawable(item.icon)
            val texts = row.getChildAt(1) as LinearLayout
            (texts.getChildAt(0) as TextView).text = item.label
            (texts.getChildAt(1) as TextView).text = item.pkg
            (row.getChildAt(2) as TextView).text = if (item.pkg in locked) "Locked" else ""
            return row
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }
}
