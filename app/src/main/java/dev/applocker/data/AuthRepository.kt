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
import java.io.File

sealed interface AuthResult {
    object Success : AuthResult
    object Wrong : AuthResult
    class Locked(val remainingMs: Long) : AuthResult
    object NotConfigured : AuthResult
    /** Config unreadable: callers fail CLOSED (keep locked, offer reset behind the phone's screen lock). */
    object StoreCorrupt : AuthResult
}

/** What the lock screen and settings need to know about a key. */
sealed interface Inspect {
    class Ready(
        val type: CredentialType,
        val pinLength: Int = 0,
        val bioIv: ByteArray? = null,
        val bioBlob: ByteArray? = null,
        val relock: RelockPolicy = RelockPolicy.IMMEDIATE,
        val relockMinutes: Int = 0
    ) : Inspect

    object NotConfigured : Inspect
    object Corrupt : Inspect
}

/**
 * Central place for enrolling and verifying credentials.
 * Keys: an app's package name, or a reserved '@' key (LOCKER_KEY, TEST_KEY).
 * All calls are blocking (PBKDF2 + disk): run them on a background thread.
 *
 * Verification order is security-critical:
 *   1. refuse if a lockout is active (per-app OR global)
 *   2. persist the incremented failure counter  <-- BEFORE checking the secret
 *   3. check the secret
 *   4. on success, persist the reset counters; on failure, add a line to the failed-attempt log
 * Killing the process between 2 and 3 therefore cannot reset or avoid the penalty.
 */
class AuthRepository(private val context: Context) {
    companion object {
        /** '@' cannot appear in a package name, so these never collide with a real app. */
        const val LOCKER_KEY = "@locker"
        const val TEST_KEY = "@test"
        private const val MAX_LOG = 50

        /** Which packages are locked, and how they relock. Read by the accessibility service on every event. */
        @Volatile
        var rules: Map<String, LockRule> = emptyMap()
    }

    private val store = SecureStore(context)
    private val lock = Any()
    private val listFile = File(context.filesDir, "locked.list")

    private fun bootId() =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    private fun load(): AppConfig? = when (val s = store.read()) {
        StoreState.Empty -> AppConfig()
        is StoreState.Ok -> try { ConfigCodec.decode(s.plain) } catch (_: Exception) { null }
        StoreState.Corrupt -> null
    }

    private fun save(c: AppConfig) {
        store.write(ConfigCodec.encode(c))
        updateRules(c)
    }

    private fun buildRules(c: AppConfig): Map<String, LockRule> =
        c.apps.filterKeys { !it.startsWith("@") }
            .mapValues { LockRule(it.value.relock, it.value.relockMinutes) }

    private fun updateRules(c: AppConfig) {
        val newRules = buildRules(c)
        if (newRules.keys != rules.keys) writeList(newRules.keys)
        rules = newRules
    }

    // Plain list of package names (not secret). If the encrypted config ever becomes unreadable,
    // these packages stay locked (fail closed) instead of silently opening.
    private fun writeList(names: Set<String>) {
        try { listFile.writeText(names.joinToString("\n")) } catch (_: Exception) { }
    }

    private fun readList(): Set<String> = try {
        if (listFile.exists()) listFile.readLines().filter { it.isNotBlank() }.toSet() else emptySet()
    } catch (_: Exception) { emptySet() }

    /** Load rules into memory (call when the accessibility service starts). */
    fun refreshRules() {
        synchronized(lock) {
            val cfg = load()
            rules = if (cfg != null) buildRules(cfg)
            else readList().associateWith { LockRule(RelockPolicy.IMMEDIATE, 0) }
        }
    }

    fun lockedPackages(): Set<String> = synchronized(lock) {
        val cfg = load() ?: return readList()
        buildRules(cfg).keys
    }

    fun inspect(key: String): Inspect = synchronized(lock) {
        val cfg = load() ?: return Inspect.Corrupt
        val entry = cfg.apps[key] ?: return Inspect.NotConfigured
        Inspect.Ready(
            entry.credential.type, entry.pinLength, entry.bioIv, entry.bioBlob,
            entry.relock, entry.relockMinutes
        )
    }

    /** Failed attempts, oldest first (at most the last 50). */
    fun intruderLog(): List<LogEntry> = synchronized(lock) { load()?.log ?: emptyList() }

    fun clearLog() {
        synchronized(lock) {
            val cfg = load() ?: return
            if (cfg.log.isNotEmpty()) save(cfg.copy(log = emptyList()))
        }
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
            try { listFile.delete() } catch (_: Exception) { }
            rules = emptyMap()
        }
    }

    /** Removes the lock from one app. Caller must already have proven that app's credential. */
    fun removeApp(key: String): Boolean = synchronized(lock) {
        val cfg = load() ?: return false
        if (key !in cfg.apps) return false
        BiometricKeys.delete(key)
        save(cfg.copy(apps = cfg.apps - key))
        true
    }

    /** Changes when an app relocks. Caller must already have proven that app's credential. */
    fun setRelock(key: String, policy: RelockPolicy, minutes: Int): Boolean = synchronized(lock) {
        val cfg = load() ?: return false
        val e = cfg.apps[key] ?: return false
        save(cfg.copy(apps = cfg.apps + (key to e.withRelock(policy, minutes))))
        true
    }

    /** Turns fingerprint unlock on for a key. Caller must already have proven the credential. */
    fun enableBio(key: String, iv: ByteArray, blob: ByteArray): Boolean = synchronized(lock) {
        val cfg = load() ?: return false
        val e = cfg.apps[key] ?: return false
        save(cfg.copy(apps = cfg.apps + (key to e.withBio(iv, blob))))
        true
    }

    fun disableBio(key: String) {
        synchronized(lock) {
            BiometricKeys.delete(key)
            val cfg = load()
            val e = cfg?.apps?.get(key)
            if (cfg != null && e != null && e.bioIv != null) {
                save(cfg.copy(apps = cfg.apps + (key to e.withBio(null, null))))
            }
        }
    }

    /**
     * Returns null on success, or a user-facing reason. Replaces any existing entry.
     * A new credential always switches fingerprint unlock OFF for that key,
     * but keeps the relock rule the user already chose.
     */
    fun enroll(
        pkg: String, type: CredentialType, secret: CharArray,
        relock: RelockPolicy = RelockPolicy.IMMEDIATE, relockMinutes: Int = 0
    ): String? = synchronized(lock) {
        CredentialPolicy.validate(type, secret)?.let { return it }
        val cfg = load() ?: return "Stored data is unreadable"
        BiometricKeys.delete(pkg)
        val old = cfg.apps[pkg]
        val entry = AppLockEntry(
            packageName = pkg,
            credential = CredentialHasher.create(type, secret),
            relock = old?.relock ?: relock,
            relockMinutes = old?.relockMinutes ?: relockMinutes,
            pinLength = if (type == CredentialType.PIN) secret.size else 0
        )
        save(cfg.copy(apps = cfg.apps + (pkg to entry)))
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
        val pre = cfg.copy(
            globalFailure = LockoutPolicy.registerAttempt(cfg.globalFailure, wall, elapsed, boot),
            apps = cfg.apps + (pkg to entry.copy(failure = LockoutPolicy.registerAttempt(entry.failure, wall, elapsed, boot)))
        )
        save(pre)

        if (CredentialHasher.verify(secret, entry.credential)) {
            save(
                pre.copy(
                    globalFailure = FailureState(),
                    apps = pre.apps + (pkg to entry.copy(failure = FailureState()))
                )
            )
            AuthResult.Success
        } else {
            save(pre.copy(log = (pre.log + LogEntry(wall, pkg)).takeLast(MAX_LOG)))
            val after = maxOf(
                LockoutPolicy.remainingMs(pre.apps.getValue(pkg).failure, wall, elapsed, boot),
                LockoutPolicy.remainingMs(pre.globalFailure, wall, elapsed, boot)
            )
            if (after > 0) AuthResult.Locked(after) else AuthResult.Wrong
        }
    }
}
