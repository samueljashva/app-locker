package dev.applocker.data

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.applocker.crypto.BiometricKeys
import dev.applocker.crypto.CredentialHasher
import dev.applocker.crypto.CredentialPolicy
import dev.applocker.crypto.CredentialType
import dev.applocker.crypto.FailureState
import dev.applocker.crypto.LockoutPolicy

sealed interface AuthResult {
    object Success : AuthResult
    object Wrong : AuthResult
    class Locked(val remainingMs: Long) : AuthResult
    object NotConfigured : AuthResult
    /** Config unreadable: callers fail CLOSED (keep locked, offer reset behind the phone's screen lock). */
    object StoreCorrupt : AuthResult
}

/** What the lock screen needs to know before showing an input. */
sealed interface Inspect {
    class Ready(
        val type: CredentialType,
        val pinLength: Int = 0,
        val bioIv: ByteArray? = null,
        val bioBlob: ByteArray? = null
    ) : Inspect

    object NotConfigured : Inspect
    object Corrupt : Inspect
}

/**
 * Central place for enrolling and verifying credentials.
 * Keys: an app's package name, or LOCKER_KEY for the locker's own credential.
 * All calls are blocking (PBKDF2 + disk): run them on a background thread.
 *
 * Verification order is security-critical:
 *   1. refuse if a lockout is active (per-app OR global)
 *   2. persist the incremented failure counter  <-- BEFORE checking the secret
 *   3. check the secret
 *   4. on success, persist the reset counters
 * Killing the process between 2 and 3 therefore cannot reset or avoid the penalty.
 */
class AuthRepository(private val context: Context) {
    companion object {
        /** '@' cannot appear in a package name, so this never collides with a real app. */
        const val LOCKER_KEY = "@locker"
        /** Test credential, removed when the app list arrives. */
        const val TEST_KEY = "@test"
    }

    private val store = SecureStore(context)
    private val lock = Any()

    private fun bootId() =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun load(): AppConfig? = when (val s = store.read()) {
        StoreState.Empty -> AppConfig()
        is StoreState.Ok -> try { ConfigCodec.decode(s.plain) } catch (_: Exception) { null }
        StoreState.Corrupt -> null
    }

    private fun save(c: AppConfig) = store.write(ConfigCodec.encode(c))

    fun inspect(key: String): Inspect = synchronized(lock) {
        val cfg = load() ?: return Inspect.Corrupt
        val entry = cfg.apps[key] ?: return Inspect.NotConfigured
        Inspect.Ready(entry.credential.type, entry.pinLength, entry.bioIv, entry.bioBlob)
    }

    /** Milliseconds of lockout still running for this key (per-app or global), 0 if none. */
    fun lockoutRemainingMs(key: String): Long = synchronized(lock) {
        val cfg = load() ?: return 0L
        val entry = cfg.apps[key] ?: return 0L
        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val boot = bootId()
        maxOf(
            LockoutPolicy.remainingMs(entry.failure, wall, elapsed, boot),
            LockoutPolicy.remainingMs(cfg.globalFailure, wall, elapsed, boot)
        )
    }

    /** Erases everything, including fingerprint keys. Only after the phone's screen lock was confirmed. */
    fun resetAll() {
        synchronized(lock) {
            BiometricKeys.deleteAll()
            store.delete()
        }
    }

    /** Turns fingerprint unlock on for a key. Caller must already have proven the credential. */
    fun enableBio(key: String, iv: ByteArray, blob: ByteArray): Boolean = synchronized(lock) {
        val cfg = load() ?: return false
        val e = cfg.apps[key] ?: return false
        save(AppConfig(cfg.version, cfg.globalFailure, cfg.apps + (key to e.withBio(iv, blob))))
        true
    }

    fun disableBio(key: String) {
        synchronized(lock) {
            BiometricKeys.delete(key)
            val cfg = load()
            val e = cfg?.apps?.get(key)
            if (cfg != null && e != null && e.bioIv != null) {
                save(AppConfig(cfg.version, cfg.globalFailure, cfg.apps + (key to e.withBio(null, null))))
            }
        }
    }

    /**
     * Returns null on success, or a user-facing reason. Replaces any existing entry.
     * A new credential always switches fingerprint unlock OFF for that key.
     */
    fun enroll(
        pkg: String, type: CredentialType, secret: CharArray,
        relock: RelockPolicy = RelockPolicy.SCREEN_OFF, relockMinutes: Int = 0
    ): String? = synchronized(lock) {
        CredentialPolicy.validate(type, secret)?.let { return it }
        val cfg = load() ?: return "Stored data is unreadable"
        BiometricKeys.delete(pkg)
        val entry = AppLockEntry(
            packageName = pkg,
            credential = CredentialHasher.create(type, secret),
            relock = relock,
            relockMinutes = relockMinutes,
            pinLength = if (type == CredentialType.PIN) secret.size else 0
        )
        save(AppConfig(cfg.version, cfg.globalFailure, cfg.apps + (pkg to entry)))
        null
    }

    fun verifyApp(pkg: String, secret: CharArray): AuthResult = synchronized(lock) {
        val cfg = load() ?: return AuthResult.StoreCorrupt
        val entry = cfg.apps[pkg] ?: return AuthResult.NotConfigured

        val wall = System.currentTimeMillis()
        val elapsed = SystemClock.elapsedRealtime()
        val boot = bootId()

        val remaining = maxOf(
            LockoutPolicy.remainingMs(entry.failure, wall, elapsed, boot),
            LockoutPolicy.remainingMs(cfg.globalFailure, wall, elapsed, boot)
        )
        if (remaining > 0) return AuthResult.Locked(remaining)

        // Persist the attempt first.
        val pre = AppConfig(
            cfg.version,
            LockoutPolicy.registerAttempt(cfg.globalFailure, wall, elapsed, boot),
            cfg.apps + (pkg to entry.copy(failure = LockoutPolicy.registerAttempt(entry.failure, wall, elapsed, boot)))
        )
        save(pre)

        if (CredentialHasher.verify(secret, entry.credential)) {
            save(AppConfig(pre.version, FailureState(), pre.apps + (pkg to entry.copy(failure = FailureState()))))
            AuthResult.Success
        } else {
            val after = maxOf(
                LockoutPolicy.remainingMs(pre.apps.getValue(pkg).failure, wall, elapsed, boot),
                LockoutPolicy.remainingMs(pre.globalFailure, wall, elapsed, boot)
            )
            if (after > 0) AuthResult.Locked(after) else AuthResult.Wrong
        }
    }
}
