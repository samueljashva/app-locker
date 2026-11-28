package dev.applocker.data

/**
 * In-memory only. Process death (or lockAll) re-locks everything: the locker fails closed.
 */
object UnlockState {
    private val unlocked = HashSet<String>()

    @Synchronized fun markUnlocked(key: String) { unlocked.add(key) }
    @Synchronized fun isUnlocked(key: String): Boolean = key in unlocked
    @Synchronized fun lock(key: String) { unlocked.remove(key) }
    @Synchronized fun lockAll() { unlocked.clear() }
}
