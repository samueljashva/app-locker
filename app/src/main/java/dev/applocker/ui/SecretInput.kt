package dev.applocker.ui

import android.content.Context
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import dev.applocker.crypto.CredentialType

/**
 * One entry widget for any credential type: PIN keypad, pattern grid or password field.
 * Hands the secret to [onSubmit] as a CharArray; the caller must wipe it after use.
 * [autoLength] (PIN only): submit automatically after this many digits, 0 = off.
 */
class SecretInput(
    private val context: Context,
    val type: CredentialType,
    private val autoLength: Int = 0,
    private val onSubmit: (CharArray) -> Unit
) {
    private var pin: PinPadView? = null
    private var pattern: PatternView? = null
    private var edit: EditText? = null
    private var ok: Button? = null

    val view: View = when (type) {
        CredentialType.PIN -> PinPadView(context, onSubmit, autoLength).also { pin = it }
        CredentialType.PATTERN -> PatternView(context, onSubmit).also { pattern = it }
        CredentialType.PASSWORD -> LinearLayout(context).also { col ->
            col.orientation = LinearLayout.VERTICAL
            val e = EditText(context)
            e.inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            e.imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            e.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            e.setOnEditorActionListener { _, _, _ ->
                submitPassword()
                true
            }
            val b = Button(context)
            b.text = "OK"
            b.setOnClickListener { submitPassword() }
            col.addView(e, LinearLayout.LayoutParams(MATCH, WRAP))
            col.addView(b, LinearLayout.LayoutParams(MATCH, WRAP))
            edit = e
            ok = b
        }
    }

    fun clear() {
        pin?.clear()
        edit?.text?.clear()
    }

    fun setInputEnabled(on: Boolean) {
        pin?.setInputEnabled(on)
        pattern?.inputEnabled = on
        edit?.isEnabled = on
        ok?.isEnabled = on
    }

    private fun submitPassword() {
        val e = edit ?: return
        val n = e.length()
        if (n == 0) return
        val c = CharArray(n)
        e.text.getChars(0, n, c, 0)
        e.text.clear()
        onSubmit(c)
    }
}
