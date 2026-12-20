plugins {
    // AGP 9.0+ has built-in Kotlin support; org.jetbrains.kotlin.android is not applied.
    id("com.android.application") version "9.2.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
    // KSP 2.3.x — независимая нумерация (совместим с Kotlin 2.4), нужен для Room.
    id("com.google.devtools.ksp") version "2.3.16" apply false
}
