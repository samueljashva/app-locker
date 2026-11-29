package dev.applocker.ui

import android.content.Context
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import dev.applocker.crypto.CredentialPolicy

/**
 * Plain 0-9 keypad with Del and OK. Shows only the number of digits typed.
 * If [autoLength] > 0 the PIN is submitted automatically once that many digits are typed.
 */
class PinPadView(
    context: Context,
    private val onSubmit: (CharArray) -> Unit,
    private val autoLength: Int = 0
) : LinearLayout(context) {
    private val entry = StringBuilder()
    private val dots = TextView(context)
    private val keys = ArrayList<Button>()

    init {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        dots.textSize = 28f
        dots.gravity = Gravity.CENTER
        dots.text = " "
        addView(dots, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(16) })
        val labels = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "Del", "0", "OK")
        for (r in 0 until 4) {
            val row = LinearLayout(context)
            row.orientation = LinearLayout.HORIZONTAL
            for (c in 0 until 3) {
                val label = labels[r * 3 + c]
                val b = Button(context)
                b.text = label
                b.textSize = 22f
                b.setOnClickListener { press(label) }
                keys.add(b)
                row.addView(b, LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                    setMargins(dp(4), dp(4), dp(4), dp(4))
                })
            }
            addView(row, LinearLayout.LayoutParams(MATCH, WRAP))
        }
    }

    private fun press(label: String) {
        when (label) {
            "Del" -> if (entry.isNotEmpty()) entry.deleteCharAt(entry.length - 1)
            "OK" -> {
                submit()
                return
            }
            else -> {
                if (entry.length < CredentialPolicy.MAX_PIN) entry.append(label)
                if (autoLength > 0 && entry.length == autoLength) {
                    submit()
                    return
                }
            }
        }
        refresh()
    }

    private fun refresh() {
        dots.text = if (entry.isEmpty()) " " else (1..entry.length).joinToString(" ") { "\u2022" }
    }

    private fun submit() {
        if (entry.isEmpty()) return
        val c = CharArray(entry.length)
        entry.getChars(0, entry.length, c, 0)
        clear()
        onSubmit(c)
    }

    fun clear() {
        entry.setLength(0)
        refresh()
    }

    fun setInputEnabled(on: Boolean) {
        keys.forEach { it.isEnabled = on }
    }
}
