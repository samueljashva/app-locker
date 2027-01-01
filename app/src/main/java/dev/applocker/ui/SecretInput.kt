package dev.applocker.ui

import android.content.Context
import android.view.View
import dev.applocker.crypto.CredentialType

/**
 * One entry widget for any credential type: PIN keypad, pattern grid or the built-in password keyboard.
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
    private var password: PasswordPadView? = null

    val view: View = when (type) {
        CredentialType.PIN -> PinPadView(context, onSubmit, autoLength).also { pin = it }
        CredentialType.PATTERN -> PatternView(context, onSubmit).also { pattern = it }
        CredentialType.PASSWORD -> PasswordPadView(context, onSubmit).also { password = it }
    }

    fun clear() {
        pin?.clear()
        password?.clear()
    }

    fun setInputEnabled(on: Boolean) {
        pin?.setInputEnabled(on)
        pattern?.inputEnabled = on
        password?.setInputEnabled(on)
    }
}
