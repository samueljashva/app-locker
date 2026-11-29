package dev.applocker.service

/** What the accessibility service last did. Shown on the main screen to help find problems. */
object ServiceDiag {
    @Volatile var events = 0
    @Volatile var lastPackage = "-"
    @Volatile var lastAction = "-"
}
