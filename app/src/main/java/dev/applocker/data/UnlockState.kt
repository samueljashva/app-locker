package dev.applocker.data

import android.os.SystemClock

/**
 * In-memory only. Process death (or lockAll) re-locks everything: the locker fails closed.
 *
 * Per key: -1 = unlocked and currently in use ("in session");
 * otherwise the elapsed-realtime moment the user left that app, used by the relock rules.
 */
object UnlockState {
    private const val IN_SESSION = -1L
    private val unlocked = HashMap<String, Long>()

    /** Set by the accessibility service so it can close its lock overlay when a key is unlocked elsewhere. */
    @Volatile
    var listener: ((String) -> Unit)? = null

    fun markUnlocked(key: String) {
        synchronized(this) { unlocked[key] = IN_SESSION }
        listener?.invoke(key)
    }

    @Synchronized fun isUnlocked(key: String): Boolean = key in unlocked
    @Synchronized fun lock(key: String) { unlocked.remove(key) }
    @Synchronized fun lockAll() { unlocked.clear() }

    /** The user moved to another app/screen. */
    @Synchronized fun markLeft(key: String) {
        if (unlocked[key] == IN_SESSION) unlocked[key] = SystemClock.elapsedRealtime()
    }

    /** The user came back to a locked app: may it stay open, or must it be locked again? */
    @Synchronized fun stillUnlocked(key: String, rule: LockRule): Boolean {
        val left = unlocked[key] ?: return false
        if (left == IN_SESSION) return true
        val ok = when (rule.relock) {
            RelockPolicy.IMMEDIATE -> false
            RelockPolicy.AFTER_MINUTES ->
                SystemClock.elapsedRealtime() - left <= rule.minutes * 60_000L
            RelockPolicy.SCREEN_OFF -> true
        }
        if (ok) unlocked[key] = IN_SESSION else unlocked.remove(key)
        return ok
    }

    /** Screen turned off: everything locks again. */
    fun onScreenOff() = lockAll()
}
