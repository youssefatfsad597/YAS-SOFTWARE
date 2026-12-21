plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.24" apply false
}

// Canonical repos first -- same fix as settings.gradle.kts, same reason: the CI runner
// is Azure centralus, Aliyun buys nothing there and a flaky 502 from it aborts the whole
// classpath resolution instead of falling through. Aliyun stays as last-resort fallback.
buildscript {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven("https://maven.aliyun.com/repository/gradle-plugin")
        maven("https://maven.aliyun.com/repository/google")
        maven("https://maven.aliyun.com/repository/central")
    }
}
