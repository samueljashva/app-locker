package dev.applocker.data

/** In-memory copy of one app's relock policy, so the accessibility service never touches disk per event. */
class LockRule(val relock: RelockPolicy, val minutes: Int)
