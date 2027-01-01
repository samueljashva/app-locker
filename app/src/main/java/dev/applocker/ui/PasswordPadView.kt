package dev.applocker.ui

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.applocker.crypto.CredentialPolicy

/**
 * Built-in keyboard for passwords (printable ASCII: letters, digits, symbols).
 * No system keyboard is involved: nothing can learn, suggest or log what is typed,
 * and it works inside the lock overlay, where Android will not show a normal keyboard.
 */
class PasswordPadView(
    context: Context,
    private val onSubmit: (CharArray) -> Unit
) : LinearLayout(context) {
    /** An empty label is a blank spacer. */
    private class K(val label: String, val weight: Float, val action: () -> Unit)

    private val entry = StringBuilder()
    private val display = TextView(context)
    private val toggle = Button(context)
    private val rows = LinearLayout(context)
    private var page = 0 // 0 lowercase, 1 uppercase (one letter), 2 symbols A, 3 symbols B
    private var reveal = false
    private var on = true

    init {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL

        val top = LinearLayout(context)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        display.textSize = 22f
        display.text = " "
        display.gravity = Gravity.CENTER
        display.maxLines = 1
        display.ellipsize = TextUtils.TruncateAt.START
        toggle.text = "Show"
        toggle.isAllCaps = false
        toggle.setOnClickListener {
            reveal = !reveal
            toggle.text = if (reveal) "Hide" else "Show"
            refresh()
        }
        top.addView(display, LinearLayout.LayoutParams(0, WRAP, 1f))
        top.addView(toggle, LinearLayout.LayoutParams(WRAP, WRAP))
        addView(top, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8) })

        rows.orientation = LinearLayout.VERTICAL
        addView(rows, LinearLayout.LayoutParams(MATCH, WRAP))
        build()
    }

    private fun spacer(w: Float) = K("", w) {}

    private fun chars(s: String, upper: Boolean = false): List<K> = s.map { c ->
        val ch = if (upper) c.uppercaseChar() else c
        K(ch.toString(), 1f) { type(ch) }
    }

    private fun build() {
        rows.removeAllViews()
        val del = K("Del", 1.5f) { delete() }
        val space = K("space", 5f) { type(' ') }
        val ok = K("OK", 1.5f) { submit() }
        when (page) {
            0, 1 -> {
                val up = page == 1
                addRow(chars("qwertyuiop", up))
                addRow(listOf(spacer(0.5f)) + chars("asdfghjkl", up) + listOf(spacer(0.5f)))
                addRow(
                    listOf(K(if (up) "AA" else "Aa", 1.5f) { page = if (up) 0 else 1; build() }) +
                        chars("zxcvbnm", up) + listOf(del)
                )
                addRow(listOf(K("?123", 1.5f) { page = 2; build() }, space, ok))
            }
            2 -> {
                addRow(chars("1234567890"))
                addRow(chars("@#\$%&*-+()"))
                addRow(
                    listOf(K("more", 1.5f) { page = 3; build() }) +
                        chars("!\"':;/?") + listOf(del)
                )
                addRow(listOf(K("abc", 1.5f) { page = 0; build() }, space, ok))
            }
            else -> {
                addRow(chars("~`|^_={}[]"))
                addRow(listOf(spacer(2.5f)) + chars("\\<>,.") + listOf(spacer(2.5f)))
                addRow(listOf(K("123", 1.5f) { page = 2; build() }, spacer(7f), del))
                addRow(listOf(K("abc", 1.5f) { page = 0; build() }, space, ok))
            }
        }
    }

    private fun addRow(keys: List<K>) {
        val row = LinearLayout(context)
        row.orientation = LinearLayout.HORIZONTAL
        for (k in keys) {
            if (k.label.isEmpty()) {
                row.addView(View(context), LinearLayout.LayoutParams(0, dp(48), k.weight))
                continue
            }
            val b = Button(context)
            b.text = k.label
            b.isAllCaps = false
            b.textSize = 16f
            b.minWidth = 0
            b.minimumWidth = 0
            b.setPadding(0, 0, 0, 0)
            b.isEnabled = on
            b.setOnClickListener { k.action() }
            row.addView(b, LinearLayout.LayoutParams(0, dp(48), k.weight).apply {
                setMargins(dp(2), dp(2), dp(2), dp(2))
            })
        }
        rows.addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun type(c: Char) {
        if (entry.length < CredentialPolicy.MAX_PASSWORD) entry.append(c)
        if (page == 1) {
            page = 0
            build()
        }
        refresh()
    }

    private fun delete() {
        if (entry.isNotEmpty()) entry.deleteCharAt(entry.length - 1)
        refresh()
    }

    private fun refresh() {
        display.text = when {
            entry.isEmpty() -> " "
            reveal -> entry.toString()
            else -> "\u2022".repeat(entry.length)
        }
    }

    private fun submit() {
        if (entry.isEmpty()) return
        val c = CharArray(entry.length)
        entry.getChars(0, entry.length, c, 0)
        clear()
        onSubmit(c)
    }

    fun clear() {
        for (i in 0 until entry.length) entry.setCharAt(i, '\u0000')
        entry.setLength(0)
        reveal = false
        toggle.text = "Show"
        page = 0
        build()
        refresh()
    }

    fun setInputEnabled(value: Boolean) {
        on = value
        toggle.isEnabled = value
        build()
    }
}
