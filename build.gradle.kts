plugins {
    alias(libs.plugins.android.application) apply false
    // Not applied (AGP 9 has Kotlin built in): only puts this Kotlin Gradle plugin version on the classpath.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}
