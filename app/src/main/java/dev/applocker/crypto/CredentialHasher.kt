package dev.applocker.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** What is persisted per credential. Never contains the secret itself. */
class StoredCredential(
    val type: CredentialType,
    val salt: ByteArray,
    val iterations: Int,
    val tag: ByteArray
)

/**
 * tag = HMAC-SHA256( keystoreKey, PBKDF2-HMAC-SHA256(secret, salt, iterations) )
 *
 * - PBKDF2 makes each guess expensive if someone has the file.
 * - The Keystore HMAC makes the file worthless off this device (key cannot be exported).
 * - Verification uses a constant-time comparison.
 * - The iteration count is measured once on THIS phone (target ~300 ms) and stored with the
 *   credential, so slow phones are not punished and fast phones get more rounds.
 * Call off the main thread.
 */
object CredentialHasher {
    const val MIN_ITERATIONS = 50_000
    const val MAX_ITERATIONS = 600_000
    private const val TARGET_MS = 300L
    private const val SALT_BYTES = 16
    private const val KEY_BITS = 256
    private val random = SecureRandom()

    @Volatile
    private var calibrated = 0

    fun create(type: CredentialType, secret: CharArray): StoredCredential {
        val salt = ByteArray(SALT_BYTES).also { random.nextBytes(it) }
        val iters = iterationsForThisDevice()
        return StoredCredential(type, salt, iters, derive(secret, salt, iters))
    }

    fun verify(secret: CharArray, stored: StoredCredential): Boolean {
        val candidate = derive(secret, stored.salt, stored.iterations)
        return try {
            MessageDigest.isEqual(candidate, stored.tag)
        } finally {
            candidate.fill(0)
        }
    }

    private fun iterationsForThisDevice(): Int {
        if (calibrated > 0) return calibrated
        val probe = 20_000
        val salt = ByteArray(SALT_BYTES)
        pbkdf2(charArrayOf('0'), salt, 2_000) // warm-up
        val t0 = System.nanoTime()
        pbkdf2(charArrayOf('0'), salt, probe)
        val ms = maxOf((System.nanoTime() - t0) / 1_000_000L, 1L)
        val n = (probe * TARGET_MS / ms)
            .coerceIn(MIN_ITERATIONS.toLong(), MAX_ITERATIONS.toLong())
            .toInt()
        calibrated = n
        return n
    }

    private fun pbkdf2(secret: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(secret, salt, iterations, KEY_BITS)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun derive(secret: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val raw = pbkdf2(secret, salt, iterations)
        try {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(KeystoreManager.hmacKey())
            return mac.doFinal(raw)
        } finally {
            raw.fill(0)
        }
    }
}
