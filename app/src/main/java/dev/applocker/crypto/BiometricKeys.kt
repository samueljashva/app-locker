package dev.applocker.crypto

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * One fingerprint-gated Keystore key per locked app.
 * The key can only be USED right after a successful strong-biometric match (per use, no time window),
 * and it is permanently invalidated if a new fingerprint is enrolled on the phone.
 * Unlocking = decrypting a stored random token with this key: it only succeeds if the
 * hardware accepted a real fingerprint. The app never sees fingerprint data.
 */
object BiometricKeys {
    private const val PROVIDER = "AndroidKeyStore"
    private const val PREFIX = "applocker.bio."
    private const val TRANSFORM = "AES/GCM/NoPadding"

    private fun alias(key: String) = PREFIX + key
    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    /** Creates a NEW key (replacing any old one) and a cipher for one encryption, to be authorised by a prompt. */
    fun encryptCipher(key: String): Cipher {
        delete(key)
        val b = KeyGenParameterSpec.Builder(
            alias(key), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        gen.init(b.build())
        val secret = gen.generateKey()
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, secret)
        return c
    }

    /** Throws KeyPermanentlyInvalidatedException if fingerprints changed since enabling. */
    fun decryptCipher(key: String, iv: ByteArray): Cipher {
        val secret = keyStore().getKey(alias(key), null) as? SecretKey
            ?: throw IllegalStateException("No fingerprint key")
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, iv))
        return c
    }

    fun delete(key: String) {
        try {
            val ks = keyStore()
            if (ks.containsAlias(alias(key))) ks.deleteEntry(alias(key))
        } catch (_: Exception) {
        }
    }

    fun deleteAll() {
        try {
            val ks = keyStore()
            val names = ks.aliases().toList().filter { it.startsWith(PREFIX) }
            names.forEach { ks.deleteEntry(it) }
        } catch (_: Exception) {
        }
    }
}
