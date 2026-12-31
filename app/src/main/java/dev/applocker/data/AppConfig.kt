package dev.applocker.data

import dev.applocker.crypto.FailureState
import dev.applocker.crypto.StoredCredential

enum class RelockPolicy { IMMEDIATE, AFTER_MINUTES, SCREEN_OFF }

class AppLockEntry(
    val packageName: String,
    val credential: StoredCredential,
    val relock: RelockPolicy = RelockPolicy.SCREEN_OFF,
    val relockMinutes: Int = 0,
    val failure: FailureState = FailureState(),
    /** PIN length (0 if unknown or not a PIN). Lets the lock screen auto-submit like Android's own. */
    val pinLength: Int = 0,
    /** Fingerprint unlock: IV + encrypted random token, sealed by a fingerprint-gated Keystore key. */
    val bioIv: ByteArray? = null,
    val bioBlob: ByteArray? = null
) {
    fun copy(failure: FailureState = this.failure) =
        AppLockEntry(packageName, credential, relock, relockMinutes, failure, pinLength, bioIv, bioBlob)

    fun withBio(iv: ByteArray?, blob: ByteArray?) =
        AppLockEntry(packageName, credential, relock, relockMinutes, failure, pinLength, iv, blob)

    fun withRelock(policy: RelockPolicy, minutes: Int) =
        AppLockEntry(packageName, credential, policy, minutes, failure, pinLength, bioIv, bioBlob)
}

class AppConfig(
    val version: Int = 1,
    val globalFailure: FailureState = FailureState(),
    val apps: Map<String, AppLockEntry> = emptyMap()
)
