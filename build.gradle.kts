// Root build file — plugin versions for the single :app module.
plugins {
    id("com.android.application") version "9.5.3" apply false
    // v1.9.23: AGP 9 compiles Kotlin itself (built-in Kotlin); this only pins the compiler version
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("com.google.devtools.ksp") version "2.3.15" apply false
}
