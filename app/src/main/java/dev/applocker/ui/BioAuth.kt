package dev.applocker.ui

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import javax.crypto.Cipher

/**
 * Thin wrapper over the platform BiometricPrompt (Android 9+), strong biometrics only,
 * always bound to a Keystore cipher (CryptoObject). No device-PIN fallback here:
 * the fallback is this app's own credential.
 */
object BioAuth {
    @Suppress("DEPRECATION")
    fun available(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        if (!ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) return false
        return try {
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                    val bm = ctx.getSystemService(BiometricManager::class.java)
                    bm.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                        BiometricManager.BIOMETRIC_SUCCESS
                }
                Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
                    val bm = ctx.getSystemService(BiometricManager::class.java)
                    bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
                }
                else -> true // Android 9: the prompt itself reports "none enrolled"
            }
        } catch (e: Exception) {
            false
        }
    }

    fun prompt(
        activity: Activity,
        cipher: Cipher,
        title: String,
        negative: String,
        onSuccess: (Cipher) -> Unit,
        onError: (Int, CharSequence?) -> Unit
    ): CancellationSignal {
        val exec = activity.mainExecutor
        val builder = BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setNegativeButton(negative, exec) { _, _ -> onError(-2, "cancelled") }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        }
        val prompt = builder.build()
        val cancel = CancellationSignal()
        prompt.authenticate(
            BiometricPrompt.CryptoObject(cipher), cancel, exec,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val c = result.cryptoObject?.cipher
                    if (c != null) onSuccess(c) else onError(-1, "No crypto result")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    onError(errorCode, errString)
                }
            }
        )
        return cancel
    }
}
